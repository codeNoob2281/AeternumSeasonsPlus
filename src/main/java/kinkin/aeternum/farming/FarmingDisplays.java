package kinkin.aeternum.farming;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Display.Billboard;
import org.bukkit.entity.ItemDisplay.ItemDisplayTransform;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * 树果展示实体管理。
 *
 * <p>为树果作物维护按区块分组的 {@link ItemDisplay} 展示实体，供
 * {@link FarmingTreeFruitService} 在区块加载或数据变化后调用 {@link #sync} 刷新。
 * {@link #used} 是展示配额计数，创建前递增、失败或移除时递减，受
 * {@link FarmingSettings.Visuals#perChunk()} 与 {@link FarmingSettings.Visuals#total()} 约束；
 * 展示实体使用非持久化实体并通过 PDC 标记，便于区块清理时识别并移除残留。</p>
 */
final class FarmingDisplays {
    private final Map<Key, Map<FarmingChunkData.Position, Visual>> chunks = new ConcurrentHashMap<>();
    private final AtomicInteger used = new AtomicInteger();
    private final Plugin plugin;
    private final SchedulerAdapter scheduler;
    private final FarmingSettings settings;
    private final FarmingItemRegistry items;
    private final LangAdapter lang;
    private final NamespacedKey marker;
    private volatile boolean stopped;

    FarmingDisplays(Plugin plugin, SchedulerAdapter scheduler, FarmingSettings settings, FarmingItemRegistry items, LangAdapter lang) {
        this.plugin = plugin;
        this.scheduler = scheduler;
        this.settings = settings;
        this.items = items;
        this.lang = lang;
        this.marker = new NamespacedKey(plugin, "farming_tree_fruit_v1");
    }

    boolean displayed(Block block) {
        Map<FarmingChunkData.Position, Visual> active = this.chunks.get(new Key(block.getChunk()));
        return active != null && active.containsKey(position(block));
    }

    int count() {
        return this.used.get();
    }

    /**
     * 移除区块内所有展示实体并归还配额；区块卸载时调用。
     */
    void unload(Chunk chunk) {
        Map<FarmingChunkData.Position, Visual> active = this.chunks.remove(new Key(chunk));
        if (active == null) {
            return;
        }

        this.used.addAndGet(-active.size());
        for (Visual visual : active.values()) {
            visual.entity().remove();
        }
    }

    /**
     * 停止展示服务：标记停止后，在对应区域调度中移除各区块的展示实体。
     *
     * <p>插件停用（onDisable）期间调度器已拒绝注册新任务（会抛
     * {@code IllegalPluginAccessException}），此时只丢弃本地跟踪状态：展示实体均为
     * 非持久化实体，停服时不会保存；若之后重新启用，区块加载时的 {@link #clean(Chunk)}
     * 会按 PDC 标记移除残留实体。</p>
     */
    void stop() {
        this.stopped = true;

        if (!this.plugin.isEnabled()) {
            this.chunks.clear();
            this.used.set(0);
            return;
        }

        for (Key key : this.chunks.keySet()) {
            World world = this.plugin.getServer().getWorld(key.world());
            if (world != null) {
                this.scheduler.region(world, key.x(), key.z(), () -> {
                    Map<FarmingChunkData.Position, Visual> active = this.chunks.remove(key);
                    if (active != null) {
                        this.used.addAndGet(-active.size());
                        for (Visual visual : active.values()) {
                            visual.entity().remove();
                        }
                    }
                });
            }
        }
    }

    /**
     * 清理区块内的展示：先卸载本服务跟踪的实体，再移除带本插件标记的残留展示实体。
     */
    void clean(Chunk chunk) {
        this.unload(chunk);

        for (Entity entity : chunk.getEntities()) {
            if (entity instanceof ItemDisplay display && display.getPersistentDataContainer().has(this.marker, PersistentDataType.BYTE)) {
                display.remove();
            }
        }
    }

    /**
     * 将区块的展示实体与作物数据同步：先移除失效或不再可见的实体，再在需要时补建。
     * 仅当模型开启且（非仅观察者模式或区块内有观察者）时才创建展示。
     */
    void sync(Chunk chunk, FarmingChunkData data) {
        if (this.stopped) {
            return;
        }

        try {
            Key key = new Key(chunk);
            Map<FarmingChunkData.Position, Visual> active = this.chunks.get(key);
            boolean watched = this.items.models() && (!this.settings.visuals().viewersOnly() || !chunk.getPlayersSeeingChunk().isEmpty());
            if (active != null) {
                active.entrySet().removeIf(entry -> {
                    FarmingChunkData.Plant plant = data.get(entry.getKey());
                    if (plant != null && this.visible(plant, watched) && entry.getValue().entity().isValid()) {
                        return false;
                    }

                    this.used.decrementAndGet();
                    entry.getValue().entity().remove();
                    return true;
                });
                if (active.isEmpty()) {
                    this.chunks.remove(key, active);
                }
            }

            if (!watched) {
                return;
            }

            for (Map.Entry<FarmingChunkData.Position, FarmingChunkData.Plant> entry : data.plants().entrySet()) {
                FarmingChunkData.Plant plant = entry.getValue();
                if (!this.visible(plant, true)) {
                    continue;
                }

                FarmingChunkData.Position p = entry.getKey();
                if (active == null || active.size() < this.settings.visuals().perChunk() || active.containsKey(p)) {
                    this.show(chunk.getBlock(p.x(), p.y(), p.z()), plant, this.settings.plants().get(plant.species()));
                }
            }
        } catch (RuntimeException error) {
            this.warn(error);
        }
    }

    /**
     * 判断作物是否应显示展示：物种存在且启用、不是树苗；非观察者模式下仅成熟树果仍显示。
     */
    private boolean visible(FarmingChunkData.Plant plant, boolean watched) {
        FarmingSettings.Plant species = this.settings.plants().get(plant.species());
        return species != null && species.enabled() && !plant.sapling()
                && (watched || (species.kind() == FarmingSettings.Kind.TREE_FRUIT && plant.stage() == species.stages()));
    }

    void remove(Block target) {
        Key key = new Key(target.getChunk());
        Map<FarmingChunkData.Position, Visual> active = this.chunks.get(key);
        if (active == null) {
            return;
        }

        Visual old = active.remove(position(target));
        if (old != null) {
            this.used.decrementAndGet();
            old.entity().remove();
        }

        if (active.isEmpty()) {
            this.chunks.remove(key, active);
        }
    }

    /**
     * 显示或刷新一个树果展示实体。
     *
     * <p>已有有效实体时只按需更新物品与记录；否则先清掉旧实体，再在配额允许时创建新实体。
     * 配额在创建前占用，失败时在 {@code finally} 中归还。</p>
     */
    void show(Block block, FarmingChunkData.Plant plant, FarmingSettings.Plant species) {
        if (this.stopped) {
            return;
        }

        Key key = new Key(block.getChunk());
        FarmingChunkData.Position pos = position(block);
        Map<FarmingChunkData.Position, Visual> active = this.chunks.get(key);
        Visual old = active == null ? null : active.get(pos);
        if (old != null && old.entity().isValid()) {
            if (old.stage() != plant.stage() || !old.species().equals(plant.species())) {
                old.entity().setItemStack(this.items.visual(species, plant.stage()));
                active.put(pos, new Visual(plant.species(), plant.stage(), old.entity()));
            }
            return;
        }

        if (old != null) {
            this.remove(block);
        }

        if (this.settings.visuals().perChunk() != 0 && (active == null || active.size() < this.settings.visuals().perChunk())) {
            if (this.used.incrementAndGet() > this.settings.visuals().total()) {
                this.used.decrementAndGet();
            } else {
                boolean retained = false;

                try {
                    boolean model = this.items.models();
                    ItemStack stack = model ? this.items.visual(species, plant.stage()) : this.items.create(species.produce(), 1);
                    ItemDisplay entity = block.getWorld().spawn(block.getLocation().add(0.5, model ? 0.5 : 0.68, 0.5), ItemDisplay.class, spawned -> {
                        spawned.setPersistent(false);
                        spawned.setGravity(false);
                        spawned.setViewRange(0.65F);
                        spawned.setBillboard(model ? Billboard.FIXED : Billboard.CENTER);
                        spawned.setItemDisplayTransform(ItemDisplayTransform.NONE);
                        spawned.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(model ? 1.0F : 0.5F), new AxisAngle4f()));
                        spawned.setItemStack(stack);
                        spawned.getPersistentDataContainer().set(this.marker, PersistentDataType.BYTE, (byte) 1);
                    });
                    if (entity.isValid()) {
                        this.chunks.computeIfAbsent(key, ignored -> new HashMap<>()).put(pos, new Visual(plant.species(), plant.stage(), entity));
                        retained = true;
                        // 模型展示时把小麦载体的可见年龄压到 2 以内，与 FarmingChunkStore#carrierAge 的规则一致。
                        if (model && block.getType() == Material.WHEAT) {
                            BlockData blockData = block.getBlockData();
                            if (blockData instanceof Ageable age && age.getAge() > 2) {
                                age.setAge(2);
                                block.setBlockData(age, false);
                            }
                        }
                    }
                } catch (RuntimeException error) {
                    this.warn(error);
                } finally {
                    if (!retained) {
                        this.used.decrementAndGet();
                    }
                }
            }
        }
    }

    private static FarmingChunkData.Position position(Block block) {
        return new FarmingChunkData.Position(block.getX() & 15, block.getY(), block.getZ() & 15);
    }

    private void warn(Exception error) {
        this.plugin.getLogger().warning(this.lang.text("farming.error.visual", Map.of("reason", String.valueOf(error.getMessage()))));
    }

    /**
     * 区块键：世界 UUID 与区块 X/Z，用于按区块索引展示实体。
     */
    private record Key(UUID world, int x, int z) {
        Key(Chunk chunk) {
            this(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ());
        }
    }

    /**
     * 展示实体记录：当前展示的物种、阶段及实体引用。
     */
    private record Visual(String species, int stage, ItemDisplay entity) {
    }
}
