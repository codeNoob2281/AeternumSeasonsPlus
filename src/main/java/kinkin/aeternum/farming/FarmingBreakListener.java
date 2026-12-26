package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import kinkin.aeternum.farming.adapter.LangAdapter;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * 农业方块的破坏、爆炸与树叶凋落监听器。
 *
 * <p>玩家破坏时在 HIGHEST 阶段校验作物配置与阶段：非法时取消事件，合法时关闭原版掉落，
 * 再在 MONITOR 阶段按 {@link FarmingHarvestPolicy} 统一结算掉落并写回区块数据。
 * 爆炸事件分两阶段处理：HIGHEST 阶段收集受影响作物及支撑关系，事件结束后再统一结算。</p>
 */
final class FarmingBreakListener implements Listener {
    private final FarmingYield yields;
    private final Plugin plugin;
    private final FarmingSettings settings;
    private final FarmingChunkStore store;
    private final FarmingItemRegistry items;
    private final LangAdapter lang;
    /** 事件 → 爆炸影响计划；以事件为弱键避免对象滞留，访问经同步包装。 */
    private final Map<Event, ExplosionPlan> explosions = Collections.synchronizedMap(new WeakHashMap<>());

    FarmingBreakListener(FarmingYield yields, Plugin plugin, FarmingSettings settings, FarmingChunkStore store, FarmingItemRegistry items, LangAdapter lang) {
        this.yields = yields;
        this.plugin = plugin;
        this.settings = settings;
        this.store = store;
        this.items = items;
        this.lang = lang;
    }

    /**
     * 破坏前校验：取消配置或阶段非法的作物破坏，并关闭合法作物的原版掉落。
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void prepareBreak(BlockBreakEvent event) {
        LangAdapter.withViewer(event.getPlayer(), () -> this.prepareBreak0(event));
    }

    private void prepareBreak0(BlockBreakEvent event) {
        if (event.isCancelled()) {
            return;
        }
        try {
            Block block = event.getBlock();
            FarmingChunkData data = this.store.find(block.getChunk());
            if (data == null) {
                return;
            }

            FarmingChunkData.Plant plant = data.get(this.position(block));
            Block aboveBlock = block.getRelative(BlockFace.UP);
            FarmingChunkData.Plant above = data.get(this.position(aboveBlock));
            if (this.isTree(plant) || this.staleCarrier(block, plant)) {
                plant = null;
            }
            if (this.isVine(above) || this.isTree(above) || this.staleCarrier(aboveBlock, above)) {
                above = null;
            }

            // 配置里不存在的物种无法校验阶段，视为不可破坏。
            if (plant != null && !this.settings.plants().containsKey(plant.species())
                    || above != null && !this.settings.plants().containsKey(above.species())) {
                event.setCancelled(true);
                return;
            }

            if (plant != null) {
                FarmingHarvestPolicy.checkStage(this.settings.plants().get(plant.species()).harvestPolicy(0), plant.stage());
            }
            if (above != null) {
                FarmingHarvestPolicy.checkStage(this.settings.plants().get(above.species()).harvestPolicy(0), above.stage());
            }

            FarmingChunkData.Plant vine = this.vineBelow(data, block);
            if (vine != null) {
                FarmingHarvestPolicy.checkStage(this.settings.plants().get(vine.species()).harvestPolicy(0), vine.stage());
            }

            if (plant != null) {
                event.setDropItems(false);
            }
        } catch (IllegalArgumentException | IOException error) {
            event.setCancelled(true);
            this.warn(error);
        }
    }

    /**
     * 方块实际破坏后结算：处理方块本身、上方（非藤蔓时）与下方藤蔓的植株掉落。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void commitBreak(BlockBreakEvent event) {
        LangAdapter.withViewer(event.getPlayer(), () -> this.commitBreak0(event));
    }

    private void commitBreak0(BlockBreakEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Block block = event.getBlock();
        try {
            FarmingChunkData data = this.store.find(block.getChunk());
            if (data == null) {
                return;
            }

            this.dropPlant(data, block, false);
            Block upper = block.getRelative(BlockFace.UP);
            if (!this.isVine(data.get(this.position(upper)))) {
                this.dropPlant(data, upper, true);
            }
            if (this.vineBelow(data, block) != null) {
                this.dropPlant(data, block.getRelative(BlockFace.DOWN), true);
            }
        } catch (IOException error) {
            this.warn(error);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void prepareEntityExplosion(EntityExplodeEvent event) {
        this.prepareExplosion(event, event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void finishEntityExplosion(EntityExplodeEvent event) {
        this.finishExplosion(event, event.blockList(), event.isCancelled());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void prepareBlockExplosion(BlockExplodeEvent event) {
        this.prepareExplosion(event, event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void finishBlockExplosion(BlockExplodeEvent event) {
        this.finishExplosion(event, event.blockList(), event.isCancelled());
    }

    /**
     * 爆炸前筛选方块列表：未拥有但可能存有数据的方块先移出；已拥有的方块解析直接作物、
     * 上方支撑作物与下方藤蔓，记录受影响作物及其支撑关系。校验失败的方块直接移出列表。
     */
    private void prepareExplosion(Event event, List<Block> blocks) {
        Map<Block, ExplosionCrop> crops = new LinkedHashMap<>();
        Iterator<Block> iterator = blocks.iterator();
        while (iterator.hasNext()) {
            Block block = iterator.next();
            if (!FarmingWorldMutationListener.owned(block)) {
                // 非当前区域拥有的区块不能在这里读取数据，只根据区块索引决定是否保护。
                if (this.store.mayHaveData(block.getWorld().getUID(), block.getX() >> 4, block.getZ() >> 4)) {
                    iterator.remove();
                }
                continue;
            }
            try {
                FarmingChunkData data = this.store.find(block.getChunk());
                if (data == null) {
                    continue;
                }
                FarmingChunkData.Plant direct = data.get(this.position(block));
                Block above = block.getRelative(BlockFace.UP);
                FarmingChunkData.Plant supported = data.get(this.position(above));
                if (this.isTree(direct)) {
                    direct = null;
                }
                if (this.isTree(supported) || this.isVine(supported)) {
                    supported = null;
                }

                FarmingChunkData.Plant vine = this.vineBelow(data, block);
                if (vine != null) {
                    Block lower = block.getRelative(BlockFace.DOWN);
                    if (!this.validExplosionPlant(lower, vine)) {
                        iterator.remove();
                        continue;
                    }
                    crops.computeIfAbsent(lower, ignored -> new ExplosionCrop()).supports.add(block);
                }

                if ((direct == null || this.validExplosionPlant(block, direct))
                        && (supported == null || this.validExplosionPlant(above, supported))) {
                    if (direct != null) {
                        crops.computeIfAbsent(block, ignored -> new ExplosionCrop()).directlyAffected = true;
                    }
                    if (supported != null) {
                        crops.computeIfAbsent(above, ignored -> new ExplosionCrop()).supports.add(block);
                    }
                } else {
                    iterator.remove();
                }
            } catch (RuntimeException | IOException error) {
                iterator.remove();
                this.warn(error);
            }
        }

        if (!crops.isEmpty()) {
            this.explosions.put(event, new ExplosionPlan(crops));
        }
    }

    /**
     * 校验爆炸涉及的作物：物种必须仍存在于配置中、阶段合法，且方块仍是对应的野生作物或种子载体。
     * 阶段非法时 {@link FarmingHarvestPolicy#checkStage} 会抛出异常。
     */
    private boolean validExplosionPlant(Block block, FarmingChunkData.Plant plant) {
        FarmingSettings.Plant species = this.settings.plants().get(plant.species());
        if (species == null) {
            return false;
        }
        FarmingHarvestPolicy.checkStage(species.harvestPolicy(0), plant.stage());
        return plant.natural() ? FarmingWildCrop.valid(block, species) : FarmingPlantListener.isCarrier(block.getType(), species.seed());
    }

    /**
     * 爆炸事件结束后按计划结算：作物被直接波及但已不在爆炸列表中时只移除其支撑；
     * 否则重新读取最新数据，仍合法则掉落并移出列表，不合法则移除作物与支撑。
     */
    private void finishExplosion(Event event, List<Block> blocks, boolean cancelled) {
        ExplosionPlan plan = this.explosions.remove(event);
        if (cancelled || plan == null) {
            return;
        }
        for (Map.Entry<Block, ExplosionCrop> entry : plan.crops().entrySet()) {
            Block crop = entry.getKey();
            ExplosionCrop cause = entry.getValue();
            boolean cropAffected = cause.directlyAffected && blocks.contains(crop);
            boolean supportAffected = !Collections.disjoint(blocks, cause.supports);
            if (cause.directlyAffected && !cropAffected) {
                blocks.removeAll(cause.supports);
            } else if (cropAffected || supportAffected) {
                try {
                    FarmingChunkData data = this.store.find(crop.getChunk());
                    FarmingChunkData.Plant plant = data == null ? null : data.get(this.position(crop));
                    if (plant != null && this.validExplosionPlant(crop, plant)) {
                        this.dropPlant(data, crop, true);
                        blocks.remove(crop);
                    } else {
                        blocks.remove(crop);
                        blocks.removeAll(cause.supports);
                    }
                } catch (RuntimeException | IOException error) {
                    blocks.remove(crop);
                    blocks.removeAll(cause.supports);
                    this.warn(error);
                }
            }
        }
    }

    /**
     * 破坏一株作物：按收获策略计算掉落、提交数据变更并刷盘，刷盘失败时回滚内存数据。
     * {@code removeCarrier} 为 true 时同时移除承载植株的方块。
     */
    private void dropPlant(FarmingChunkData data, Block block, boolean removeCarrier) throws IOException {
        FarmingChunkData.Position pos = this.position(block);
        FarmingChunkData.Plant plant = data.get(pos);
        if (plant == null) {
            return;
        }
        FarmingSettings.Plant species = this.settings.plants().get(plant.species());
        if (species == null || this.isTree(plant) || this.staleCarrier(block, plant)) {
            return;
        }
        FarmingHarvestPolicy.Result result = FarmingHarvestPolicy.breakPlant(this.yields.resolve(block, species, plant.stage()), plant.stage());
        List<ItemStack> drops = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : result.drops().entrySet()) {
            int remaining = entry.getValue();
            while (remaining > 0) {
                int amount = Math.min(this.items.maximumStack(entry.getKey()), remaining);
                drops.add(this.items.create(entry.getKey(), amount));
                remaining -= amount;
            }
        }

        if (!FarmingPlantLifecycle.commit(data, pos, plant, result)) {
            return;
        }
        try {
            this.store.dirty(block.getChunk());
            this.store.flush(block.getChunk());
        } catch (RuntimeException | IOException failure) {
            data.put(pos, plant);
            if (failure instanceof IOException io) {
                throw io;
            }
            throw (RuntimeException) failure;
        }

        if (removeCarrier) {
            block.setType(Material.AIR, false);
        }
        Location location = block.getLocation().add(0.5, 0.25, 0.5);
        for (ItemStack drop : drops) {
            block.getWorld().dropItemNaturally(location, drop);
        }
    }

    /** 将方块坐标换算为区块内位置；超出世界高度范围时返回 null。 */
    private FarmingChunkData.Position position(Block block) {
        int y = block.getY();
        if (y < -2048 || y > 2047) {
            return null;
        }
        return new FarmingChunkData.Position(block.getX() & 15, y, block.getZ() & 15);
    }

    /** 树叶凋落时，若正下方是插件藤蔓则一并结算其掉落。 */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void decay(LeavesDecayEvent event) {
        Block leaf = event.getBlock();
        try {
            FarmingChunkData data = this.store.find(leaf.getChunk());
            if (data != null && this.vineBelow(data, leaf) != null) {
                this.dropPlant(data, leaf.getRelative(BlockFace.DOWN), true);
            }
        } catch (RuntimeException | IOException error) {
            this.warn(error);
        }
    }

    /** 取方块正下方的藤蔓植株；y 超出数据可表示范围时返回 null。 */
    private FarmingChunkData.Plant vineBelow(FarmingChunkData data, Block block) {
        int y = block.getY();
        if (y <= -2048 || y > 2048) {
            return null;
        }
        FarmingChunkData.Plant below = data.get(new FarmingChunkData.Position(block.getX() & 15, y - 1, block.getZ() & 15));
        return this.isVine(below) ? below : null;
    }

    /** 判断植株对应配置是否为藤蔓类。 */
    private boolean isVine(FarmingChunkData.Plant plant) {
        FarmingSettings.Plant species = plant == null ? null : this.settings.plants().get(plant.species());
        return species != null && species.kind() == FarmingSettings.Kind.VINE;
    }

    /** 记录存在但方块已不是对应种子载体（或野生作物位置已失效）时视为过期记录。 */
    private boolean staleCarrier(Block block, FarmingChunkData.Plant plant) {
        if (plant == null || this.isTree(plant)) {
            return false;
        }
        FarmingSettings.Plant species = this.settings.plants().get(plant.species());
        if (species == null) {
            return false;
        }
        return plant.natural() ? !FarmingWildCrop.valid(block, species) : !FarmingPlantListener.isCarrier(block.getType(), species.seed());
    }

    /** 判断植株是否为果树类（树苗阶段不算果树）。 */
    private boolean isTree(FarmingChunkData.Plant plant) {
        FarmingSettings.Plant species = plant == null ? null : this.settings.plants().get(plant.species());
        return species != null && !plant.sapling() && species.kind() == FarmingSettings.Kind.TREE_FRUIT;
    }

    private void warn(Exception error) {
        this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
    }

    /**
     * 一次爆炸中单个作物位置的影响汇总。
     * {@code directlyAffected} 表示作物本身被爆炸波及，{@code supports} 记录支撑该作物的方块。
     */
    private static final class ExplosionCrop {
        boolean directlyAffected;
        final Set<Block> supports = new HashSet<>();
    }

    /** 一次爆炸事件的作物影响计划，按事件保存至 MONITOR 阶段结算后移除。 */
    private record ExplosionPlan(Map<Block, ExplosionCrop> crops) {
    }
}
