package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.CalendarSnapshot;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.plugin.Plugin;

/**
 * 树苗与果树结果位置管理：监听树苗长成事件接管树冠，为玩家种植的果树分配结果位置，
 * 并在每次采摘后挑选下一个结果位置。
 *
 * <p>树苗与果实记录共用 {@link FarmingChunkStore}：树苗以种植位置为键（{@code sapling=true}），
 * 长成后移除树苗记录，改为在树冠周围 5×5 范围内分配若干个 {@code sapling=false} 的果实记录。
 * 只接受非人为放置（persistent=false）的树叶下方空气格；分配结果在同一区域调度任务中落盘，
 * 失败时撤销本次记录变更并恢复树苗，再把异常向上抛出。</p>
 *
 * <p>{@link #reconcile} 也由 {@link FarmingTreeFruitService#grow} 在树苗生长阶段调用；
 * 结果位置轮换 {@link #nextFruit} 由 {@link FarmingTreeFruitService#harvest} 调用。</p>
 */
final class FarmingSaplings implements Listener {
    private static final List<BlockFace> SIDES = List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.WEST, BlockFace.EAST, BlockFace.UP, BlockFace.DOWN);
    private final Plugin plugin;
    private final SchedulerAdapter scheduler;
    private final FarmingSettings settings;
    private final PluginSettingsAdapter worlds;
    private final CalendarAdapter calendar;
    private final FarmingChunkStore store;
    private final GreenhouseDetector greenhouse;
    private final Consumer<Block> track;
    private final LangAdapter lang;
    private volatile boolean running = true;

    FarmingSaplings(Plugin plugin, SchedulerAdapter scheduler, FarmingSettings settings, PluginSettingsAdapter worlds, CalendarAdapter calendar, FarmingChunkStore store, GreenhouseDetector greenhouse, Consumer<Block> track, LangAdapter lang) {
        this.plugin = plugin;
        this.scheduler = scheduler;
        this.settings = settings;
        this.worlds = worlds;
        this.calendar = calendar;
        this.store = store;
        this.greenhouse = greenhouse;
        this.track = track;
        this.lang = lang;
    }

    void stop() {
        this.running = false;
    }

    /**
     * 树苗长成时（最高优先级、忽略已取消事件）决定是否允许生成并接管树冠。
     *
     * <p>先逐个检查新方块：必须归属当前区域线程、所在区块已加载且目标位置没有其他农业记录，
     * 否则取消事件（避免覆盖已有作物或跨区域访问）。随后要求根位置是有效且处于当季（或温室）的树苗，
     * 记录根所在区块内属于该树种的树冠坐标，并延迟 1 tick 回到区域线程，
     * 确认记录未被其他流程改动后再调用 {@link #reconcile} 分配果实位置。</p>
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void grow(StructureGrowEvent event) {
        if (!this.running || event.isCancelled()) {
            return;
        }

        Block root = event.getLocation().getBlock();

        try {
            FarmingChunkData data = this.store.find(root.getChunk());
            FarmingChunkData.Plant plant = data == null ? null : data.get(position(root));

            for (BlockState state : event.getBlocks()) {
                Block block = state.getBlock();
                if (root.equals(block)) {
                    continue;
                }

                if (!FarmingWorldMutationListener.owned(block) || !block.getWorld().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)) {
                    event.setCancelled(true);
                    return;
                }

                FarmingChunkData other = this.store.find(block.getChunk());
                if (other != null && other.get(position(block)) != null) {
                    event.setCancelled(true);
                    return;
                }
            }

            if (plant == null) {
                return;
            }

            FarmingSettings.Plant species = this.settings.plants().get(plant.species());
            World world = root.getWorld();
            CalendarSnapshot date = this.calendar.snapshot(world).orElse(null);
            if (!plant.sapling() || species == null || !species.enabled() || date == null || !this.worlds.allows(world.getName()) || !this.settings.allowsWorld(world.getName()) || !species.seasons().contains(date.season()) && !this.greenhouse.isGreenhouse(root)) {
                event.setCancelled(true);
                return;
            }

            int cx = root.getX() >> 4;
            int cz = root.getZ() >> 4;
            Set<FarmingChunkData.Position> canopy = new HashSet<>();

            for (BlockState state : event.getBlocks()) {
                if (state.getType() == FarmingTreeFruitService.leaves(species) && state.getX() >> 4 == cx && state.getZ() >> 4 == cz) {
                    canopy.add(position(state.getBlock()));
                }
            }

            this.scheduler.regionLater(world, cx, cz, () -> {
                if (!this.running || event.isCancelled() || !world.isChunkLoaded(cx, cz)) {
                    return;
                }

                try {
                    FarmingChunkData current = this.store.find(root.getChunk());
                    if (current != null && plant.equals(current.get(position(root)))) {
                        this.reconcile(root, current, species, canopy);
                    }
                } catch (RuntimeException | IOException error) {
                    this.warn(error);
                }
            }, 1L);
        } catch (RuntimeException | IOException error) {
            event.setCancelled(true);
            this.warn(error);
        }
    }

    /** 树苗生长阶段的入口：不限制树冠范围（{@code canopy == null} 表示按坐标范围全量扫描）。 */
    void reconcile(Block root, FarmingChunkData data, FarmingSettings.Plant species) throws IOException {
        this.reconcile(root, data, species, null);
    }

    /**
     * 把仍在原地的树苗记录替换为若干果实记录。
     *
     * <p>仅当树干已是对应原木（苹果为橡木、香蕉为丛林木）时才扫描结果位置：在树苗水平 ±2 格、
     * 树干顶部上下一定范围内，从高到低为每一列寻找第一个可用位置（{@link #available}）。
     * 候选位置用 {@link ThreadLocalRandom} 洗牌后取 {@code fruitsPerTree} 个。
     * 无论是否找到位置都会移除树苗记录并落盘；落盘失败时撤销新增记录并恢复树苗。
     * 成功后才把新位置交给 {@code track} 回调登记。</p>
     */
    private void reconcile(Block root, FarmingChunkData data, FarmingSettings.Plant species, Set<FarmingChunkData.Position> canopy) throws IOException {
        FarmingChunkData.Position pos = position(root);
        FarmingChunkData.Plant plant = data.get(pos);
        if (!this.running || plant == null || !plant.sapling() || FarmingPlantListener.isCarrier(root.getType(), species.seed())) {
            return;
        }

        Material log = species.seed().equals("banana_sapling") ? Material.JUNGLE_LOG : Material.OAK_LOG;
        List<Block> targets = new ArrayList<>();
        if (root.getType() == log) {
            int top = root.getY();
            while (top + 1 < root.getWorld().getMaxHeight() && top < root.getY() + 32 && root.getRelative(0, top + 1 - root.getY(), 0).getType() == log) {
                top++;
            }

            ThreadLocalRandom random = ThreadLocalRandom.current();
            int count = this.settings.fruitsPerTree(species.id(), random);
            List<Block> candidates = new ArrayList<>();
            Chunk chunk = root.getChunk();
            int low = Math.max(root.getY() + 1, top - 5);
            int high = Math.min(top + 2, root.getWorld().getMaxHeight() - 1);

            for (int x = Math.max(0, pos.x() - 2); x <= Math.min(15, pos.x() + 2); x++) {
                for (int z = Math.max(0, pos.z() - 2); z <= Math.min(15, pos.z() + 2); z++) {
                    if (x != pos.x() || z != pos.z()) {
                        for (int y = low; y <= high; y++) {
                            if (canopy == null || canopy.contains(new FarmingChunkData.Position(x, y, z))) {
                                Block below = chunk.getBlock(x, y - 1, z);
                                if (available(below, data, species)) {
                                    candidates.add(below);
                                    break;
                                }
                            }
                        }
                    }
                }
            }

            Collections.shuffle(candidates, random);
            targets.addAll(candidates.subList(0, Math.min(count, candidates.size())));
        }

        data.remove(pos);

        try {
            for (Block target : targets) {
                data.put(position(target), new FarmingChunkData.Plant(species.id(), 0, 0L, false));
            }

            this.store.dirty(root.getChunk());
            this.store.flush(root.getChunk());
        } catch (RuntimeException | IOException error) {
            for (Block target : targets) {
                data.remove(position(target));
            }

            data.put(pos, plant);
            throw error;
        }

        targets.forEach(this.track);
    }

    /** 位置未被占用、符合果实位置约定，且上方树叶非人为放置（persistent=false）时才可作为结果位。 */
    private static boolean available(Block below, FarmingChunkData data, FarmingSettings.Plant species) {
        if (data.get(position(below)) != null || !FarmingTreeFruitService.valid(below, species)) {
            return false;
        }

        BlockData blockData = below.getRelative(BlockFace.UP).getBlockData();
        if (!(blockData instanceof Leaves leaves)) {
            return false;
        }
        return !leaves.isPersistent();
    }

    /**
     * 为刚被采摘的玩家果树选择下一个结果位置。
     *
     * <p>从旧位置出发在相邻树叶下方做广度优先搜索（水平限制在树干或旧位置 ±2 格、高度 ±1 层），
     * 收集空的空气格并按相对树干的方向分为"对侧"和"其余"两组；两组依次用 {@link ThreadLocalRandom}
     * 洗牌，优先返回与旧果实温室属性一致（同为温室或同为露天）的位置，找不到则退回原位置。</p>
     */
    Block nextFruit(Block old, FarmingChunkData data, FarmingSettings.Plant species) {
        FarmingChunkData.Position start = position(old);
        Chunk chunk = old.getChunk();
        FarmingChunkData.Position trunk = trunkNear(old, species);
        int cx = trunk == null ? start.x() : trunk.x();
        int cz = trunk == null ? start.z() : trunk.z();
        List<Block> opposite = new ArrayList<>();
        List<Block> other = new ArrayList<>();
        Set<FarmingChunkData.Position> seen = new HashSet<>();
        seen.add(start);
        ArrayDeque<FarmingChunkData.Position> queue = new ArrayDeque<>();
        queue.add(start);
        boolean protectedCrop = this.greenhouse.isGreenhouse(old, species);

        while (!queue.isEmpty()) {
            FarmingChunkData.Position current = queue.removeFirst();

            for (BlockFace face : SIDES) {
                int x = current.x() + face.getModX();
                int z = current.z() + face.getModZ();
                int y = current.y() + face.getModY();
                if (x < 0 || x > 15 || z < 0 || z > 15 || Math.abs(x - cx) > 2 || Math.abs(z - cz) > 2 || Math.abs(y - start.y()) > 1 || y < old.getWorld().getMinHeight() || y + 1 >= old.getWorld().getMaxHeight()) {
                    continue;
                }

                FarmingChunkData.Position pos = new FarmingChunkData.Position(x, y, z);
                if (!seen.add(pos)) {
                    continue;
                }

                Block leaf = chunk.getBlock(x, y + 1, z);
                if (leaf.getType() != FarmingTreeFruitService.leaves(species)) {
                    continue;
                }

                BlockData blockData = leaf.getBlockData();
                if (!(blockData instanceof Leaves leaves)) {
                    continue;
                }
                if (leaves.isPersistent()) {
                    continue;
                }

                queue.add(pos);
                Block target = chunk.getBlock(x, y, z);
                if (data.get(pos) == null && target.getType() == Material.AIR) {
                    if ((x - cx) * (start.x() - cx) + (z - cz) * (start.z() - cz) < 0) {
                        opposite.add(target);
                    } else {
                        other.add(target);
                    }
                }
            }
        }

        for (List<Block> candidates : List.of(opposite, other)) {
            Collections.shuffle(candidates, ThreadLocalRandom.current());

            for (Block target : candidates) {
                if (this.greenhouse.isGreenhouse(target, species) == protectedCrop) {
                    return target;
                }
            }
        }

        return old;
    }

    /** 查找旧位置同一高度、水平 ±2 格内最近的同树种原木，作为判断"对侧"的中心；没有则返回 null。 */
    private static FarmingChunkData.Position trunkNear(Block old, FarmingSettings.Plant species) {
        FarmingChunkData.Position start = position(old);
        Chunk chunk = old.getChunk();
        Material log = species.id().equals("banana") ? Material.JUNGLE_LOG : Material.OAK_LOG;
        FarmingChunkData.Position nearest = null;
        int best = Integer.MAX_VALUE;

        for (int x = Math.max(0, start.x() - 2); x <= Math.min(15, start.x() + 2); x++) {
            for (int z = Math.max(0, start.z() - 2); z <= Math.min(15, start.z() + 2); z++) {
                int dx = x - start.x();
                int dz = z - start.z();
                int distance = dx * dx + dz * dz;
                if (distance < best && chunk.getBlock(x, start.y(), z).getType() == log) {
                    best = distance;
                    nearest = new FarmingChunkData.Position(x, start.y(), z);
                }
            }
        }

        return nearest;
    }

    private static FarmingChunkData.Position position(Block b) {
        return new FarmingChunkData.Position(b.getX() & 15, b.getY(), b.getZ() & 15);
    }

    private void warn(Exception error) {
        this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
    }
}
