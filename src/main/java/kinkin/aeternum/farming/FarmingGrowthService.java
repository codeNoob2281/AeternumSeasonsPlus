package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.CalendarSnapshot;
import kinkin.aeternum.farming.adapter.CompostAdapter;
import kinkin.aeternum.farming.adapter.LandAccessAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import kinkin.aeternum.util.PlatformScheduler.TaskHandle;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.plugin.Plugin;

/**
 * 作物生长调度服务。
 *
 * <p>维护已登记作物的优先队列，在全局定时器中按每 tick 的预算取出到期任务，按区块分组后
 * 通过 {@link SchedulerAdapter#region} 投递到对应区域执行生长推进，并把结果写回
 * {@link FarmingChunkStore}。队列按 {@code due}、{@code generation} 排序；同一位置的
 * {@code generation} 用于识别并丢弃过期任务，{@link #tracked} 与 {@link #regionPlants}
 * 分别保存位置到代次、区块到位置的映射。</p>
 *
 * <p>树果作物委托 {@link FarmingTreeFruitService} 生长，温室判定来自
 * {@link GreenhouseDetector}，季节条件来自 {@link CalendarAdapter} 的快照。</p>
 */
final class FarmingGrowthService {
    private final Plugin plugin;
    private final SchedulerAdapter scheduler;
    private final FarmingSettings settings;
    private final PluginSettingsAdapter worlds;
    private final CalendarAdapter calendar;
    private final FarmingChunkStore store;
    private final GreenhouseDetector greenhouse;
    private final LangAdapter lang;
    private final CompostAdapter compost;
    private volatile long clock;
    private final LongAdder nanos = new LongAdder();
    private final LongAdder batches = new LongAdder();
    private final Queue<Job> queue = new PriorityBlockingQueue<>(128, Comparator.comparingLong(Job::due).thenComparingLong(Job::generation));
    private final Map<CropPosition, Long> tracked = new ConcurrentHashMap<>();
    private final Map<Region, Set<CropPosition>> regionPlants = new ConcurrentHashMap<>();
    private final AtomicLong generations = new AtomicLong();
    private volatile boolean running;
    private TaskHandle task;
    private FarmingTreeFruitService trees;

    /**
     * 平均每批次的耗时（微秒），仅用于统计展示。
     */
    long meanMicros() {
        return this.nanos.sum() / Math.max(1L, this.batches.sum()) / 1000L;
    }

    FarmingGrowthService(Plugin plugin, SchedulerAdapter scheduler, FarmingSettings settings, PluginSettingsAdapter worlds, CalendarAdapter calendar, FarmingChunkStore store, CropSettings crops, LangAdapter lang, CompostAdapter compost) {
        this.plugin = plugin;
        this.scheduler = scheduler;
        this.settings = settings;
        this.worlds = worlds;
        this.calendar = calendar;
        this.store = store;
        this.lang = lang;
        this.compost = compost;
        this.greenhouse = new GreenhouseDetector(crops, scheduler);
    }

    void start() {
        this.running = true;
        this.task = this.scheduler.repeatGlobal(this::tick, 1L, 1L);

        for (World world : this.plugin.getServer().getWorlds()) {
            for (Chunk chunk : world.getLoadedChunks()) {
                this.scheduler.region(world, chunk.getX(), chunk.getZ(), () -> this.load(chunk));
            }
        }
    }

    GreenhouseDetector greenhouse() {
        return this.greenhouse;
    }

    void trees(FarmingTreeFruitService trees) {
        this.trees = trees;
    }

    void stop() {
        this.running = false;
        if (this.task != null) {
            this.task.cancel();
        }

        this.tracked.clear();
        this.regionPlants.clear();
        this.queue.clear();
    }

    void track(Block block) {
        this.track(CropPosition.of(block));
    }

    private void track(CropPosition position) {
        if (!this.running) {
            return;
        }

        // generation 单调递增，用于区分同一位置的旧任务与重新登记后的任务。
        long generation = this.generations.incrementAndGet();
        if (this.tracked.put(position, generation) == null) {
            Region region = new Region(position.world(), position.chunkX(), position.chunkZ());
            this.regionPlants.computeIfAbsent(region, ignored -> ConcurrentHashMap.newKeySet()).add(position);
        }
        // 重复登记也覆盖为新代次并重新入队：旧代次任务会因 isCurrent() 失败被丢弃，不会遗漏生长。
        this.queue.add(new Job(position, generation, this.clock + this.settings.intervalTicks()));
    }

    void load(Chunk chunk) {
        if (!this.running || !chunk.isLoaded()) {
            return;
        }

        try {
            FarmingChunkData data = this.store.find(chunk);
            if (data == null) {
                return;
            }

            for (FarmingChunkData.Position pos : data.plants().keySet()) {
                this.track(new CropPosition(chunk.getWorld().getUID(), (chunk.getX() << 4) + pos.x(), pos.y(), (chunk.getZ() << 4) + pos.z()));
            }
        } catch (IOException error) {
            this.warn(error);
        }
    }

    void unload(Chunk chunk) {
        UUID id = chunk.getWorld().getUID();
        int x = chunk.getX();
        int z = chunk.getZ();
        Set<CropPosition> positions = this.regionPlants.remove(new Region(id, x, z));
        if (positions != null) {
            positions.forEach(this.tracked::remove);
        }
    }

    private void tick() {
        long now = ++this.clock;
        Job first = this.queue.peek();
        if (this.running && first != null && first.due() <= now) {
            Map<Region, List<Job>> groups = new LinkedHashMap<>();

            // 每次 tick 最多取出 plantsPerInterval 个到期任务，按区域分组后统一投递。
            for (int i = 0; i < this.settings.plantsPerInterval(); i++) {
                Job job = this.queue.peek();
                if (job == null || job.due() > now) {
                    break;
                }

                job = this.queue.poll();
                if (job != null && this.isCurrent(job)) {
                    CropPosition p = job.position();
                    Region region = new Region(p.world(), p.chunkX(), p.chunkZ());
                    groups.computeIfAbsent(region, ignored -> new ArrayList<>()).add(job);
                }
            }

            groups.forEach((region, jobs) -> {
                World world = this.plugin.getServer().getWorld(region.world());
                if (world == null) {
                    this.forget(jobs);
                } else {
                    try {
                        this.scheduler.region(world, region.x(), region.z(), () -> this.batch(world, region, jobs));
                    } catch (RuntimeException error) {
                        this.forget(jobs);
                        this.warn(error);
                    }
                }
            });
        }
    }

    int size() {
        return this.tracked.size();
    }

    private void forget(List<Job> jobs) {
        for (Job job : jobs) {
            this.untrack(job);
        }
    }

    private void untrack(Job job) {
        CropPosition pos = job.position();
        if (this.tracked.remove(pos, job.generation())) {
            Region region = new Region(pos.world(), pos.chunkX(), pos.chunkZ());
            this.regionPlants.computeIfPresent(region, (key, positions) -> {
                positions.remove(pos);
                return positions.isEmpty() ? null : positions;
            });
        }
    }

    private void batch(World world, Region region, List<Job> jobs) {
        if (!this.running || !world.isChunkLoaded(region.x(), region.z())) {
            this.forget(jobs);
            return;
        }

        long start = System.nanoTime();

        try {
            CropPosition first = jobs.getFirst().position();
            Chunk chunk = world.getBlockAt(first.x(), first.y(), first.z()).getChunk();
            FarmingChunkData data = this.store.find(chunk);
            if (data == null) {
                this.forget(jobs);
                return;
            }

            for (Job job : jobs) {
                this.process(world, job);
            }

            this.store.flush(chunk);
            if (this.trees != null) {
                this.trees.displays.sync(chunk, data);
            }
        } catch (RuntimeException | IOException error) {
            this.warn(error);
        } finally {
            this.nanos.add(System.nanoTime() - start);
            this.batches.increment();
            // 无论成功、跳过还是异常，仍有效且仍在运行的任务都按下一周期重新入队。
            for (Job job : jobs) {
                if (this.running && this.isCurrent(job)) {
                    this.queue.offer(new Job(job.position(), job.generation(), this.clock + this.settings.intervalTicks()));
                }
            }
        }
    }

    private boolean isCurrent(Job job) {
        return Objects.equals(this.tracked.get(job.position()), job.generation());
    }

    private void process(World world, Job job) {
        CropPosition pos = job.position();
        if (!this.running || !this.isCurrent(job) || !world.isChunkLoaded(pos.chunkX(), pos.chunkZ())) {
            this.untrack(job);
            return;
        }

        try {
            Block block = world.getBlockAt(pos.x(), pos.y(), pos.z());
            FarmingChunkData data = this.store.find(block.getChunk());
            FarmingChunkData.Position local = new FarmingChunkData.Position(pos.x() & 15, pos.y(), pos.z() & 15);
            FarmingChunkData.Plant plant = data == null ? null : data.get(local);
            FarmingSettings.Plant species = plant == null ? null : this.settings.plants().get(plant.species());
            if (species == null || !species.enabled()) {
                this.untrack(job);
                return;
            }

            CalendarSnapshot snapshot = this.calendar.snapshot(world).orElse(null);
            // 树果走独立的生长服务；世界开关按 worlds、settings 的顺序判定。
            if (snapshot != null && species.kind() == FarmingSettings.Kind.TREE_FRUIT && this.trees != null && this.worlds.allows(world.getName()) && this.settings.allowsWorld(world.getName())) {
                this.trees.grow(block, data, local, plant, species, snapshot, this.greenhouse.isGreenhouse(block, species));
                return;
            }

            if (snapshot == null || !this.worlds.allows(world.getName()) || !this.settings.allowsWorld(world.getName()) || plant.stage() >= species.stages()) {
                return;
            }

            BlockData blockData = block.getBlockData();
            if (!(blockData instanceof Ageable age)) {
                return;
            }

            if (plant.natural()) {
                if (!FarmingWildCrop.valid(block, species)) {
                    return;
                }
            } else if (!FarmingPlantListener.supports(block, species)) {
                return;
            }

            boolean inside = this.greenhouse.isGreenhouse(block, species);
            boolean conditions = block.getLightLevel() >= species.minimumLight()
                    && LandAccessAdapter.of(this.plugin).allows(block, LandAccessAdapter.Change.GROW)
                    && (species.kind() != FarmingSettings.Kind.WET_FARMLAND || FarmingPlantListener.hasWaterInChunk(block));
            // 堆肥加速只作用于非野生、且由 FarmingWildCrop 认可的作物。
            double multiplier = conditions && !plant.natural() && FarmingWildCrop.supports(species) ? this.compost.growthMultiplier(block) : 1.0;
            FarmingGrowthClock.State next = FarmingGrowthClock.advance(plant, species, this.settings.intervalTicks(), snapshot.season(), inside, conditions, multiplier);
            if (next.stage() == plant.stage() && next.progressTicks() == plant.progressTicks()) {
                return;
            }

            data.put(local, new FarmingChunkData.Plant(plant.species(), next.stage(), next.progressTicks(), plant.natural()));
            this.store.dirty(block.getChunk());
            if (next.stage() != plant.stage()) {
                age.setAge(Math.min(age.getMaximumAge(), this.store.carrierAge(block, next.stage() * age.getMaximumAge() / species.stages())));
                block.setBlockData(age, false);
            }
        } catch (RuntimeException | IOException error) {
            this.warn(error);
        }
    }

    private void warn(Exception error) {
        this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
    }

    /**
     * 生长队列中的调度任务：到期时间 {@code due} 与登记代次 {@code generation}。
     */
    private record Job(CropPosition position, long generation, long due) {
    }

    /**
     * 区块坐标键：世界 UUID 与区块 X/Z，用于按区块聚合任务与位置。
     */
    private record Region(UUID world, int x, int z) {
    }
}
