package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import kinkin.aeternum.farming.adapter.BiomeAdapter;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.CalendarSnapshot;
import kinkin.aeternum.farming.adapter.LandAccessAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.event.Event;
import org.bukkit.event.Event.Result;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * 果树果实服务：管理果树的自然生成、果实展示、右键采摘、生长推进，以及树叶被破坏、衰减或爆炸时的整树清理。
 *
 * <p>每棵果树在 {@link FarmingChunkStore} 中以"果实所在位置"（树叶下方一格空气）为键记录一个
 * {@link FarmingChunkData.Plant}；{@link #valid} 约定该位置必须是空气且上方为对应树种的树叶。
 * 展示实体由 {@link FarmingDisplays} 维护，自然生成标记使用 {@link #MARKER} 前缀。
 * 玩家种植的树苗在长成后由 {@link FarmingSaplings} 接管结果位置的轮换与回滚。</p>
 *
 * <p>爆炸事件分两阶段处理：HIGHEST 阶段在 {@link #prepareExplosion} 中筛出属于果树的树叶并记入
 * {@link #explosions}（以事件为弱键的同步映射），MONITOR 阶段在 {@link #finishExplosion} 中消费该记录，
 * 因此两个阶段必须使用同一个事件实例。</p>
 */
final class FarmingTreeFruitService implements Listener {
    /** 自然生成标记在区块数据中的前缀，后接植物 id。 */
    private static final String MARKER = "natural_tree_";
    private final FarmingYield yields;
    private final Plugin plugin;
    private final SchedulerAdapter scheduler;
    private final FarmingSettings settings;
    private final PluginSettingsAdapter worlds;
    private final CalendarAdapter calendar;
    private final FarmingChunkStore store;
    private final BiomeAdapter biomes;
    private final FarmingItemRegistry items;
    private final LangAdapter lang;
    private final Consumer<Block> track;
    final FarmingDisplays displays;
    /** 待收尾的爆炸事件 → 属于果树的树叶；弱键避免事件对象长期滞留，访问需经同步包装。 */
    private final Map<Event, List<Block>> explosions = Collections.synchronizedMap(new WeakHashMap<>());
    private volatile boolean running;
    private FarmingSaplings saplings;

    /** 注入树苗服务；两者互相引用，由 {@link FarmingModule} 在构造完成后回填，避免构造期循环依赖。 */
    void saplings(FarmingSaplings saplings) {
        this.saplings = saplings;
    }

    FarmingTreeFruitService(FarmingYield yields, Plugin plugin, SchedulerAdapter scheduler, FarmingSettings settings, PluginSettingsAdapter worlds, CalendarAdapter calendar, FarmingChunkStore store, BiomeAdapter biomes, FarmingItemRegistry items, LangAdapter lang, Consumer<Block> track) {
        this.yields = yields;
        this.plugin = plugin;
        this.scheduler = scheduler;
        this.settings = settings;
        this.worlds = worlds;
        this.calendar = calendar;
        this.store = store;
        this.biomes = biomes;
        this.items = items;
        this.lang = lang;
        this.track = track;
        this.displays = new FarmingDisplays(plugin, scheduler, settings, items, lang);
    }

    /** 启动服务并在各世界已加载区块的区域线程上回放已有果树数据。 */
    void start() {
        this.running = true;

        for (World world : this.plugin.getServer().getWorlds()) {
            for (Chunk chunk : world.getLoadedChunks()) {
                this.scheduler.region(world, chunk.getX(), chunk.getZ(), () -> this.load(chunk));
            }
        }
    }

    void stop() {
        this.running = false;
        this.displays.stop();
    }

    /** 区块加载后同步展示并刷新其中的果实；存储读写失败只记录告警，不影响区块加载。 */
    void load(Chunk chunk) {
        if (!this.running || !chunk.isLoaded()) {
            return;
        }

        try {
            FarmingChunkData data = this.store.find(chunk);
            if (data == null || data.plants().isEmpty()) {
                return;
            }

            this.displays.clean(chunk);
            this.displays.sync(chunk, data);

            for (Map.Entry<FarmingChunkData.Position, FarmingChunkData.Plant> entry : data.plants().entrySet()) {
                FarmingChunkData.Plant plant = entry.getValue();
                FarmingSettings.Plant species = this.settings.plants().get(plant.species());
                if (species != null && species.kind() == FarmingSettings.Kind.TREE_FRUIT) {
                    FarmingChunkData.Position pos = entry.getKey();
                    Block target = chunk.getBlock(pos.x(), pos.y(), pos.z());
                    this.refresh(target, plant, species);
                }
            }
        } catch (RuntimeException | IOException error) {
            this.warn(error);
        }
    }

    void unload(Chunk chunk) {
        this.displays.unload(chunk);
    }

    /** 苹果用橡树叶、香蕉用丛林木叶，其余树种没有果树。 */
    static Material leaves(FarmingSettings.Plant species) {
        return switch (species.id()) {
            case "apple" -> Material.OAK_LEAVES;
            case "banana" -> Material.JUNGLE_LEAVES;
            default -> null;
        };
    }

    /** 果实位置的约定：目标格为空气，且其上方一格是该树种的树叶。 */
    static boolean valid(Block target, FarmingSettings.Plant species) {
        Material leaves = leaves(species);
        return leaves != null && target.getType() == Material.AIR && target.getRelative(BlockFace.UP).getType() == leaves;
    }

    /**
     * 按当前状态刷新单个果实的展示：未运行、禁用、树苗或位置不再合法时移除展示；
     * 未成熟时，若未启用物品模型，或只对可见玩家展示且当前无人观看，也移除展示；其余情况显示。
     */
    void refresh(Block target, FarmingChunkData.Plant plant, FarmingSettings.Plant species) {
        if (!this.running || !species.enabled() || plant.sapling() || !valid(target, species)) {
            this.removeVisual(target);
            return;
        }

        if (plant.stage() != species.stages() && (!this.items.models() || this.settings.visuals().viewersOnly() && target.getChunk().getPlayersSeeingChunk().isEmpty())) {
            this.removeVisual(target);
        } else {
            this.displays.show(target, plant, species);
        }
    }

    private void removeVisual(Block target) {
        this.displays.remove(target);
    }

    /**
     * 为新生成区块按自然概率放置野生果树。
     *
     * <p>先为所有当季候选树种打上生成标记并落盘（保证同一区块同一树种只生成一次），
     * 再用由世界种子与区块坐标决定的随机源尝试 {@code attemptsPerChunk} 次：每次随机挑树种、
     * 判定自然概率与单区块上限，在区块内随机列坐标扫描树冠下方 6 格内的可结果位置。
     * 返回值 {@code retry} 表示仍有候选树种不属于当季，区块在其他季节还需再次尝试。</p>
     */
    boolean populate(Chunk chunk) {
        World world = chunk.getWorld();
        if (!this.running || !this.settings.naturalEnabled() || !this.worlds.allows(world.getName()) || !this.settings.allowsWorld(world.getName()) || chunk.getInhabitedTime() > this.settings.maxInhabitedTicks()) {
            return false;
        }

        try {
            FarmingChunkData existing = this.store.find(chunk);
            CalendarSnapshot date = this.calendar.snapshot(world).orElse(null);
            if (date == null) {
                return false;
            }

            List<FarmingSettings.Plant> candidates = this.settings.plants().values().stream().filter((p) -> p.enabled() && p.kind() == FarmingSettings.Kind.TREE_FRUIT && leaves(p) != null && p.naturalChance() > 0.0 && p.maxPerChunk() > 0).sorted(Comparator.comparing(FarmingSettings.Plant::id)).toList();
            List<FarmingSettings.Plant> pending = candidates.stream().filter((p) -> existing == null || !existing.generatedSpecies().contains(MARKER + p.id())).toList();
            if (pending.isEmpty()) {
                return false;
            }

            List<FarmingSettings.Plant> seasonal = pending.stream().filter((p) -> p.seasons().contains(date.season())).toList();
            boolean retry = seasonal.size() < pending.size();
            if (seasonal.isEmpty()) {
                return retry;
            }

            FarmingChunkData data = this.store.load(chunk);
            for (FarmingSettings.Plant species : seasonal) {
                data.markGenerated(MARKER + species.id());
            }

            this.store.dirty(chunk);
            this.store.flush(chunk);
            Map<String, Long> counts = new HashMap<>();
            data.plants().values().forEach((p) -> counts.merge(p.species(), 1L, Long::sum));
            Random random = new Random(world.getSeed() ^ chunk.getX() * 341873128712L ^ chunk.getZ() * 132897987541L ^ 77130992546892L);

            for (int n = 0; n < this.settings.attemptsPerChunk(); n++) {
                FarmingSettings.Plant species = seasonal.get(random.nextInt(seasonal.size()));
                if (random.nextDouble() >= species.naturalChance() || counts.getOrDefault(species.id(), 0L) >= species.maxPerChunk()) {
                    continue;
                }

                int x = (chunk.getX() << 4) + 2 + random.nextInt(12);
                int z = (chunk.getZ() << 4) + 2 + random.nextInt(12);
                int top = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING);
                Block leaf = null;
                Block target = null;

                // 从地表向下最多找 6 格，取第一片非人为放置（persistent=false）的树叶作为结果挂点。
                for (int y = top; y >= Math.max(world.getMinHeight() + 1, top - 6); y--) {
                    if (y - 1 < -2048 || y - 1 > 2047) {
                        continue;
                    }

                    Block candidate = world.getBlockAt(x, y, z);
                    Block below = candidate.getRelative(BlockFace.DOWN);
                    if (!valid(below, species)) {
                        continue;
                    }

                    BlockData blockData = candidate.getBlockData();
                    if (blockData instanceof Leaves leafData && !leafData.isPersistent()) {
                        leaf = candidate;
                        target = below;
                        break;
                    }
                }

                if (leaf == null || !species.biomes().contains(this.biomes.originalBiomeKey(leaf))) {
                    continue;
                }

                FarmingChunkData.Position pos = this.position(target);
                if (data.get(pos) != null) {
                    continue;
                }

                int stage = random.nextInt(species.stages() + (species.fruitSeasons().contains(date.season()) ? 1 : 0));
                FarmingChunkData.Plant plant = new FarmingChunkData.Plant(species.id(), stage, 0L, true);
                data.put(pos, plant);

                try {
                    this.store.dirty(chunk);
                    this.store.flush(chunk);
                } catch (RuntimeException | IOException error) {
                    data.remove(pos);
                    throw error;
                }

                this.track.accept(target);
                this.refresh(target, plant, species);
                counts.merge(species.id(), 1L, Long::sum);
            }

            return retry;
        } catch (RuntimeException | IOException error) {
            this.warn(error);
            return false;
        }
    }

    /**
     * 推进一棵果树的生长状态。
     *
     * <p>树苗交给 {@link FarmingSaplings#reconcile} 处理；位置失效时移除记录并在落盘失败时回滚；
     * 已成熟只刷新展示；未成熟则按 {@link FarmingGrowthClock} 推进，只有阶段变化时才刷新展示。</p>
     */
    void grow(Block target, FarmingChunkData data, FarmingChunkData.Position pos, FarmingChunkData.Plant plant, FarmingSettings.Plant species, CalendarSnapshot date, boolean inside) throws IOException {
        if (!this.running) {
            return;
        }

        if (plant.sapling()) {
            if (this.saplings != null) {
                this.saplings.reconcile(target, data, species);
            }
            return;
        }

        if (!valid(target, species)) {
            data.remove(pos);

            try {
                this.store.dirty(target.getChunk());
                this.store.flush(target.getChunk());
            } catch (RuntimeException | IOException error) {
                data.put(pos, plant);
                throw error;
            }

            this.removeVisual(target);
            return;
        }

        if (plant.stage() >= species.stages()) {
            this.refresh(target, plant, species);
            return;
        }

        FarmingGrowthClock.State next = FarmingGrowthClock.advance(plant, species, this.settings.intervalTicks(), date.season(), inside, target.getLightLevel() >= species.minimumLight());
        if (next.stage() == plant.stage() && next.progressTicks() == plant.progressTicks()) {
            return;
        }

        FarmingChunkData.Plant updated = new FarmingChunkData.Plant(plant.species(), next.stage(), next.progressTicks(), plant.natural());
        data.put(pos, updated);
        this.store.dirty(target.getChunk());
        if (next.stage() != plant.stage()) {
            this.refresh(target, updated, species);
        }
    }

    /**
     * 右键点击树叶（其下方一格为果实位置）时采摘果实（最高优先级、忽略已取消事件）。
     * 手持骨粉、未成熟且不在早收窗口、领地不允许或没有产出时直接返回；采摘成功后把果实
     * 记录移动到下一结果位置（玩家种植且可轮换时），落盘失败则恢复原记录并重新抛出。
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void harvest(PlayerInteractEvent event) {
        if (event.isCancelled() || event.useInteractedBlock() == Result.DENY || event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND || event.getClickedBlock() == null) {
            return;
        }

        if (event.getItem() != null && event.getItem().getType() == Material.BONE_MEAL) {
            return;
        }

        Block target = event.getClickedBlock().getRelative(BlockFace.DOWN);

        try {
            FarmingChunkData data = this.store.find(target.getChunk());
            if (data == null) {
                return;
            }

            FarmingChunkData.Position pos = this.position(target);
            FarmingChunkData.Plant plant = data.get(pos);
            FarmingSettings.Plant species = plant == null ? null : this.settings.plants().get(plant.species());
            if (species == null || !species.enabled() || species.kind() != FarmingSettings.Kind.TREE_FRUIT || !species.reusable() || !valid(target, species)) {
                return;
            }

            if (plant.stage() != species.stages() && (!species.early(plant.stage()) || event.getItem() != null && !event.getItem().getType().isAir())) {
                return;
            }

            if (!LandAccessAdapter.of(this.plugin).allows(target, event.getPlayer(), LandAccessAdapter.Change.BREAK)) {
                event.setCancelled(true);
                return;
            }

            FarmingHarvestPolicy.Result result = FarmingHarvestPolicy.harvest(this.yields.resolve(target, species, plant.stage()), plant.stage());
            List<ItemStack> stacks = this.stacks(result.drops());
            if (stacks.isEmpty()) {
                return;
            }

            Block next = !plant.natural() && this.saplings != null ? this.saplings.nextFruit(target, data, species) : target;
            FarmingChunkData.Position destination = this.position(next);
            if (!FarmingPlantLifecycle.commit(data, pos, plant, result)) {
                return;
            }

            try {
                if (!destination.equals(pos)) {
                    data.put(destination, data.remove(pos));
                }

                this.store.dirty(target.getChunk());
                this.store.flush(target.getChunk());
            } catch (RuntimeException | IOException error) {
                data.remove(destination);
                data.put(pos, plant);
                throw error;
            }

            if (!destination.equals(pos)) {
                this.removeVisual(target);
                this.track.accept(next);
            }

            this.refresh(next, data.get(destination), species);
            event.setCancelled(true);
            this.drop(target, stacks);
        } catch (RuntimeException | IOException error) {
            this.warn(error);
        }
    }

    /**
     * 破坏方块前检查其下方是否有果树：有则关闭原版掉落，由本服务的采摘/掉落逻辑接管。
     * 存储读取异常时取消事件并告警，避免在状态未知时破坏果树。
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void prepareBreak(BlockBreakEvent event) {
        try {
            if (this.treeBelow(event.getBlock()) != null) {
                event.setDropItems(false);
            }
        } catch (RuntimeException | IOException error) {
            event.setCancelled(true);
            this.warn(error);
        }
    }

    /** 方块被玩家破坏后（MONITOR）清理其下方的果树并按破坏规则掉落。 */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void breakLeaf(BlockBreakEvent event) {
        try {
            this.removeTree(event.getBlock(), true);
        } catch (RuntimeException | IOException error) {
            this.warn(error);
        }
    }

    /** 树叶自然衰减后（MONITOR）清理其下方的果树，不掉落物品。 */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void decay(LeavesDecayEvent event) {
        try {
            this.removeTree(event.getBlock(), false);
        } catch (RuntimeException | IOException error) {
            this.warn(error);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void prepareBlockExplosion(BlockExplodeEvent event) {
        this.prepareExplosion(event, event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void finishBlockExplosion(BlockExplodeEvent event) {
        this.finishExplosion(event, event.blockList(), event.isCancelled());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void prepareEntityExplosion(EntityExplodeEvent event) {
        this.prepareExplosion(event, event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void finishEntityExplosion(EntityExplodeEvent event) {
        this.finishExplosion(event, event.blockList(), event.isCancelled());
    }

    /**
     * 爆炸前筛选方块列表：不属于当前区域线程的方块若所在区块可能存有农业数据则移出列表；
     * 归属当前区域的方块若是果树树叶则记入待收尾集合，查询异常时移出列表并告警。
     */
    private void prepareExplosion(Event event, List<Block> blocks) {
        List<Block> leaves = new ArrayList<>();
        Iterator<Block> iterator = blocks.iterator();

        while (iterator.hasNext()) {
            Block block = iterator.next();
            if (!FarmingWorldMutationListener.owned(block)) {
                if (this.store.mayHaveData(block.getWorld().getUID(), block.getX() >> 4, block.getZ() >> 4)) {
                    iterator.remove();
                }
                continue;
            }

            try {
                if (this.treeBelow(block) != null) {
                    leaves.add(block);
                }
            } catch (RuntimeException | IOException error) {
                iterator.remove();
                this.warn(error);
            }
        }

        if (!leaves.isEmpty()) {
            this.explosions.put(event, leaves);
        }
    }

    /**
     * 爆炸结算（MONITOR）：仅对未取消且在前一阶段登记过的果树树叶处理。
     * 树已不在时只把树叶移出爆炸列表；仍在时先按破坏规则移除果树，再手动清空树叶并移出列表。
     * 处理失败同样移出列表并告警。
     */
    private void finishExplosion(Event event, List<Block> blocks, boolean cancelled) {
        List<Block> leaves = this.explosions.remove(event);
        if (cancelled || leaves == null) {
            return;
        }

        for (Block leaf : leaves) {
            if (!blocks.contains(leaf)) {
                continue;
            }

            try {
                if (this.treeBelow(leaf) == null) {
                    blocks.remove(leaf);
                } else {
                    this.removeTree(leaf, true);
                    blocks.remove(leaf);
                    leaf.setType(Material.AIR, false);
                }
            } catch (RuntimeException | IOException error) {
                blocks.remove(leaf);
                this.warn(error);
            }
        }
    }

    /** 返回树叶下方一格上的有效果树记录；位置无记录、非果树或位置失效时返回 null。 */
    private FarmingChunkData.Plant treeBelow(Block leaf) throws IOException {
        Block target = leaf.getRelative(BlockFace.DOWN);
        FarmingChunkData data = this.store.find(target.getChunk());
        if (data == null) {
            return null;
        }

        FarmingChunkData.Plant plant = data.get(this.position(target));
        FarmingSettings.Plant species = plant == null ? null : this.settings.plants().get(plant.species());
        return species != null && species.kind() == FarmingSettings.Kind.TREE_FRUIT && valid(target, species) ? plant : null;
    }

    /** 移除树叶下方有效的果树记录并刷新展示；{@code drops} 为 true 时按破坏规则掉落，落盘失败回滚记录。 */
    private void removeTree(Block leaf, boolean drops) throws IOException {
        Block target = leaf.getRelative(BlockFace.DOWN);
        FarmingChunkData data = this.store.find(target.getChunk());
        if (data == null) {
            return;
        }

        FarmingChunkData.Position pos = this.position(target);
        FarmingChunkData.Plant plant = data.get(pos);
        FarmingSettings.Plant species = plant == null ? null : this.settings.plants().get(plant.species());
        if (species == null || species.kind() != FarmingSettings.Kind.TREE_FRUIT || !valid(target, species)) {
            return;
        }

        FarmingHarvestPolicy.Result plan = drops ? FarmingHarvestPolicy.breakPlant(this.yields.resolve(target, species, plant.stage()), plant.stage()) : new FarmingHarvestPolicy.Result(Map.of(), true, 0);
        List<ItemStack> result = this.stacks(plan.drops());
        if (!FarmingPlantLifecycle.commit(data, pos, plant, plan)) {
            return;
        }

        try {
            this.store.dirty(target.getChunk());
            this.store.flush(target.getChunk());
        } catch (RuntimeException | IOException error) {
            data.put(pos, plant);
            throw error;
        }

        this.removeVisual(target);
        if (drops) {
            this.drop(target, result);
        }
    }

    /** 把掉落物 id → 数量拆成若干不超过该物品最大堆叠数的 {@link ItemStack}。 */
    private List<ItemStack> stacks(Map<String, Integer> drops) {
        List<ItemStack> result = new ArrayList<>();

        for (Map.Entry<String, Integer> entry : drops.entrySet()) {
            int remaining = entry.getValue();
            while (remaining > 0) {
                int count = Math.min(this.items.maximumStack(entry.getKey()), remaining);
                result.add(this.items.create(entry.getKey(), count));
                remaining -= count;
            }
        }

        return result;
    }

    private void drop(Block target, List<ItemStack> stacks) {
        Location location = target.getLocation().add(0.5, 0.25, 0.5);

        for (ItemStack stack : stacks) {
            target.getWorld().dropItemNaturally(location, stack);
        }
    }

    /** 方块在所属区块内的局部坐标（x/z 取低 4 位，y 保留世界坐标）。 */
    private FarmingChunkData.Position position(Block block) {
        return new FarmingChunkData.Position(block.getX() & 15, block.getY(), block.getZ() & 15);
    }

    private void warn(Exception error) {
        this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
    }
}
