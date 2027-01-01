package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import kinkin.aeternum.farming.adapter.BiomeAdapter;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.CalendarSnapshot;
import kinkin.aeternum.farming.adapter.LandAccessAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import kinkin.aeternum.util.PlatformScheduler.TaskHandle;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.plugin.Plugin;

/**
 * 自然植被生成服务。
 *
 * <p>按区块队列逐步尝试生成野生作物与藤蔓：{@link #enqueue} 将区块加入待处理队列，
 * {@link #tick} 在全局定时器中限流消费，并在区域调度内调用 {@link #populate}。
 * 每个区块的地面生成以 {@link #MARKER} 标记为一次性；生成前先委托
 * {@link FarmingTreeFruitService}，随机源由世界种子与区块坐标确定，保证结果可复现。
 * 放置前通过 {@link BlockSpreadEvent}、领地适配器与 {@link BiomeAdapter} 校验，
 * 写入失败时回滚区块数据。</p>
 */
final class FarmingNaturalService {
    /** 地面自然生成的一次性标记，写入区块数据后该区块不再重复生成。 */
    private static final String MARKER = "natural_ground_v1";
    /** 待处理区块队列的容量上限，避免大量区块加载时无限堆积。 */
    private static final int MAX_PENDING_CHUNKS = 8192;
    private final Plugin plugin;
    private final SchedulerAdapter scheduler;
    private final FarmingSettings settings;
    private final PluginSettingsAdapter worlds;
    private final CalendarAdapter calendar;
    private final FarmingChunkStore store;
    private final BiomeAdapter biomes;
    private final LangAdapter lang;
    private final Consumer<Block> track;
    private final Queue<Key> queue = new ConcurrentLinkedQueue<>();
    private final Set<Key> queued = ConcurrentHashMap.newKeySet();
    private volatile boolean running;
    private TaskHandle task;
    private FarmingTreeFruitService trees;

    FarmingNaturalService(Plugin plugin, SchedulerAdapter scheduler, FarmingSettings settings, PluginSettingsAdapter worlds, CalendarAdapter calendar, FarmingChunkStore store, BiomeAdapter biomes, LangAdapter lang, Consumer<Block> track) {
        this.plugin = plugin;
        this.scheduler = scheduler;
        this.settings = settings;
        this.worlds = worlds;
        this.calendar = calendar;
        this.store = store;
        this.biomes = biomes;
        this.lang = lang;
        this.track = track;
    }

    void start() {
        if (!this.settings.naturalEnabled()) {
            return;
        }

        this.running = true;
        this.task = this.scheduler.repeatGlobal(this::tick, this.settings.intervalTicks(), this.settings.intervalTicks());

        for (World world : this.plugin.getServer().getWorlds()) {
            for (Chunk chunk : world.getLoadedChunks()) {
                this.enqueue(chunk);
            }
        }
    }

    void trees(FarmingTreeFruitService trees) {
        this.trees = trees;
    }

    void stop() {
        this.running = false;
        if (this.task != null) {
            this.task.cancel();
        }

        this.queue.clear();
        this.queued.clear();
    }

    void enqueue(Chunk chunk) {
        if (!this.running || this.queued.size() >= MAX_PENDING_CHUNKS) {
            return;
        }

        Key key = new Key(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ());
        if (this.queued.add(key)) {
            this.queue.offer(key);
        }
    }

    private void tick() {
        for (int i = 0; i < this.settings.chunksPerInterval(); i++) {
            Key key = this.queue.poll();
            if (key == null) {
                return;
            }

            World world = this.plugin.getServer().getWorld(key.world());
            if (world == null) {
                this.queued.remove(key);
                continue;
            }

            try {
                this.scheduler.region(world, key.x(), key.z(), () -> {
                    boolean retry = false;

                    try {
                        if (this.running && world.isChunkLoaded(key.x(), key.z())) {
                            retry = this.populate(world.getChunkAt(key.x(), key.z()));
                        }
                    } finally {
                        if (retry && this.running) {
                            this.queue.offer(key);
                        } else {
                            this.queued.remove(key);
                        }
                    }
                });
            } catch (RuntimeException error) {
                this.queued.remove(key);
                this.warn(error);
            }
        }
    }

    /**
     * 尝试填充区块：先委托树果服务（其返回值表示是否因季节原因需要重试），
     * 再执行地面生成。两者都会执行，地面生成的返回值优先。
     */
    boolean populate(Chunk chunk) {
        boolean treeRetry = this.trees != null && this.trees.populate(chunk);
        return this.populateGround(chunk) || treeRetry;
    }

    private boolean populateGround(Chunk chunk) {
        World world = chunk.getWorld();
        if (!this.settings.enabled() || !this.settings.naturalEnabled() || !this.worlds.allows(world.getName()) || !this.settings.allowsWorld(world.getName()) || chunk.getInhabitedTime() > this.settings.maxInhabitedTicks()) {
            return false;
        }

        try {
            FarmingChunkData existing = this.store.find(chunk);
            if (existing != null && existing.generatedSpecies().contains(MARKER)) {
                return false;
            }
        } catch (RuntimeException | IOException error) {
            this.warn(error);
            return false;
        }

        CalendarSnapshot date = this.calendar.snapshot(world).orElse(null);
        if (date == null) {
            return false;
        }

        List<FarmingSettings.Plant> available = this.settings.plants().values().stream()
                .filter(p -> p.enabled() && (FarmingWildCrop.supports(p) || p.kind() == FarmingSettings.Kind.VINE) && p.naturalChance() > 0.0 && p.maxPerChunk() > 0)
                .sorted(Comparator.comparing(FarmingSettings.Plant::id))
                .toList();
        if (available.isEmpty()) {
            return false;
        }

        List<FarmingSettings.Plant> species = available.stream().filter(p -> p.seasons().contains(date.season())).toList();
        if (species.isEmpty()) {
            // 有候选物种但均不在当前季节：返回 true 让区块在后续 tick 重试。
            return true;
        }

        try {
            FarmingChunkData data = this.store.load(chunk);
            if (data.generatedSpecies().contains(MARKER)) {
                return false;
            }

            data.markGenerated(MARKER);
            this.store.dirty(chunk);
            this.store.flush(chunk);
            Map<String, Long> counts = new HashMap<>();
            data.plants().values().forEach(p -> counts.merge(p.species(), 1L, Long::sum));
            // 以世界种子与区块坐标构造确定性随机源，使自然生成结果可复现。
            long seed = world.getSeed() ^ chunk.getX() * 341873128712L ^ chunk.getZ() * 132897987541L;
            Random random = new Random(seed);

            for (int attempt = 0; attempt < this.settings.attemptsPerChunk(); attempt++) {
                FarmingSettings.Plant plant = species.get(random.nextInt(species.size()));
                if (random.nextDouble() >= plant.naturalChance() || counts.getOrDefault(plant.id(), 0L) >= plant.maxPerChunk()) {
                    continue;
                }

                int x = (chunk.getX() << 4) + 2 + random.nextInt(12);
                int z = (chunk.getZ() << 4) + 2 + random.nextInt(12);
                if (plant.kind() == FarmingSettings.Kind.VINE) {
                    int top = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING);

                    for (int h = top; h >= Math.max(world.getMinHeight() + 2, top - 7); h--) {
                        Block leaf = world.getBlockAt(x, h, z);
                        BlockData blockData = leaf.getBlockData();
                        if (blockData instanceof Leaves leaves && !leaves.isPersistent()) {
                            Block vine = leaf.getRelative(BlockFace.DOWN);
                            if (vine.getType() == Material.AIR && vine.getRelative(BlockFace.DOWN).getType() == Material.AIR && plant.biomes().contains(this.biomes.originalBiomeKey(leaf))) {
                                int stage = random.nextInt(plant.stages() + (plant.fruitSeasons().contains(date.season()) ? 1 : 0));
                                if (this.place(chunk, data, leaf, vine, plant, stage)) {
                                    counts.merge(plant.id(), 1L, Long::sum);
                                }
                                break;
                            }
                        }
                    }
                } else {
                    int y = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
                    if (y < world.getMinHeight() || y + 1 >= world.getMaxHeight() || y + 1 > 2047) {
                        continue;
                    }

                    Block soil = world.getBlockAt(x, y, z);
                    Block target = world.getBlockAt(x, y + 1, z);
                    if (soil.getType() == Material.GRASS_BLOCK && target.getType() == Material.AIR && target.getLightFromSky() >= 12 && plant.biomes().contains(this.biomes.originalBiomeKey(target)) && this.naturalNeighborhood(world, x, y, z) && (plant.kind() != FarmingSettings.Kind.WET_FARMLAND || FarmingPlantListener.hasWaterInChunk(target))) {
                        int stage = random.nextInt(plant.stages() + (plant.fruitSeasons().contains(date.season()) ? 1 : 0));
                        if (this.place(chunk, data, soil, target, plant, stage)) {
                            counts.merge(plant.id(), 1L, Long::sum);
                        }
                    }
                }
            }
        } catch (RuntimeException | IOException error) {
            this.warn(error);
        }

        return false;
    }

    private boolean naturalNeighborhood(World world, int x, int y, int z) {
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                Material ground = world.getBlockAt(x + dx, y, z + dz).getType();
                if (ground == Material.WATER) {
                    continue;
                }

                if (!FarmingWildCrop.soil(ground)) {
                    return false;
                }

                Material above = world.getBlockAt(x + dx, y + 1, z + dz).getType();
                if (above != Material.AIR && above != Material.SHORT_GRASS && above != Material.TALL_GRASS && above != Material.FERN && above != Material.LARGE_FERN) {
                    return false;
                }
            }
        }

        return true;
    }

    /**
     * 尝试在目标位置放置一株自然作物。
     *
     * <p>先以 {@link BlockState} 预演载体、校验领地并触发 {@link BlockSpreadEvent}，
     * 事件未取消且状态未被改写时才写入区块数据，随后真正落块并登记调度。写库失败会
     * 撤销内存记录；落块失败会撤销内存记录、标记脏数据并尝试刷盘，原异常继续抛出。</p>
     */
    private boolean place(Chunk chunk, FarmingChunkData data, Block soil, Block target, FarmingSettings.Plant plant, int stage) throws IOException {
        FarmingChunkData.Position pos = new FarmingChunkData.Position(target.getX() & 15, target.getY(), target.getZ() & 15);
        if (data.get(pos) != null) {
            return false;
        }

        boolean vine = plant.kind() == FarmingSettings.Kind.VINE;
        Material carrier = vine ? Material.CAVE_VINES : Material.SWEET_BERRY_BUSH;
        BlockState proposed = target.getState();
        proposed.setType(carrier);
        BlockData blockData = proposed.getBlockData();
        if (!(blockData instanceof Ageable age)) {
            return false;
        }

        int ageValue = stage * age.getMaximumAge() / plant.stages();
        age.setAge(ageValue);
        proposed.setBlockData(age);
        if (!LandAccessAdapter.of(this.plugin).allows(target, LandAccessAdapter.Change.PLACE)) {
            return false;
        }

        BlockSpreadEvent event = new BlockSpreadEvent(target, soil, proposed);
        this.plugin.getServer().getPluginManager().callEvent(event);
        if (event.isCancelled() || proposed.getType() != carrier) {
            return false;
        }

        BlockData acceptedData = proposed.getBlockData();
        if (!(acceptedData instanceof Ageable accepted)) {
            return false;
        }

        if (accepted.getAge() != ageValue || target.getType() != Material.AIR) {
            return false;
        }

        if (vine) {
            if (!FarmingWildCrop.trellis(soil.getType())) {
                return false;
            }
        } else if (soil.getType() != Material.GRASS_BLOCK) {
            return false;
        }

        if (data.get(pos) != null) {
            return false;
        }

        data.put(pos, new FarmingChunkData.Plant(plant.id(), stage, 0L, true));

        try {
            this.store.dirty(chunk);
            this.store.flush(chunk);
        } catch (RuntimeException | IOException error) {
            data.remove(pos);
            throw error;
        }

        try {
            target.setBlockData(accepted, false);
        } catch (RuntimeException error) {
            data.remove(pos);
            this.store.dirty(chunk);

            try {
                this.store.flush(chunk);
            } catch (RuntimeException | IOException rollback) {
                error.addSuppressed(rollback);
            }

            throw error;
        }

        this.track.accept(target);
        return true;
    }

    private void warn(Exception error) {
        this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
    }

    /**
     * 待处理区块键：世界 UUID 与区块 X/Z。
     */
    private record Key(UUID world, int x, int z) {
    }
}
