package kinkin.aeternum.farming;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import kinkin.aeternum.farming.adapter.LangAdapter;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByBlockEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.plugin.Plugin;

/**
 * 世界变更保护监听器。
 *
 * <p>阻止活塞、流体、燃烧、方块淡化/成形、玩家放置与实体变更等事件破坏农业模块拥有的方块，
 * 也阻止自然甜浆果丛的接触伤害。在区域化多线程服务端（Folia）上，方块数据只能在拥有该区块的
 * 区域线程读取：{@link #owned(Block)} 通过反射调用 Bukkit 的区块归属判断，无法确认时按非当前
 * 区域保守处理，避免跨区域访问。</p>
 */
final class FarmingWorldMutationListener implements Listener {
    /** 服务端是否为区域化多线程实现（Folia），决定是否启用区块归属检查。 */
    private static final boolean REGION_THREADED = regionThreaded();
    /** Bukkit#isOwnedByCurrentRegion(World, int, int)；非区域化服务端或反射失败时为 null。 */
    private static final Method OWNERSHIP = ownershipMethod();
    private final FarmingChunkStore store;
    private final Plugin plugin;
    private final LangAdapter lang;
    private final FarmingSettings settings;

    FarmingWorldMutationListener(Plugin plugin, FarmingChunkStore store, LangAdapter lang) {
        this(plugin, store, lang, null);
    }

    FarmingWorldMutationListener(Plugin plugin, FarmingChunkStore store, LangAdapter lang, FarmingSettings settings) {
        this.plugin = plugin;
        this.store = store;
        this.lang = lang;
        this.settings = settings;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void pistonExtend(BlockPistonExtendEvent event) {
        if (this.affected(event.getBlock().getRelative(event.getDirection())) || this.moved(event.getBlocks(), event.getDirection())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void pistonRetract(BlockPistonRetractEvent event) {
        if (this.moved(event.getBlocks(), event.getDirection().getOppositeFace())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void fluid(BlockFromToEvent event) {
        if (this.affected(event.getToBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void burn(BlockBurnEvent event) {
        if (this.affected(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void fade(BlockFadeEvent event) {
        if (this.affected(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void form(BlockFormEvent event) {
        if (this.affected(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void place(BlockPlaceEvent event) {
        if (this.affected(event.getBlockPlaced())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void entityChange(EntityChangeBlockEvent event) {
        if (this.affected(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    /** 自然甜浆果丛属于插件作物，取消其对实体的接触伤害。 */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void contact(EntityDamageByBlockEvent event) {
        Block block = event.getDamager();
        if (block == null || event.getCause() != DamageCause.CONTACT || !owned(block) || block.getType() != Material.SWEET_BERRY_BUSH) {
            return;
        }
        try {
            FarmingChunkData data = this.store.find(block.getChunk());
            int y = block.getY();
            if (data == null || y < -2048 || y > 2047) {
                return;
            }

            FarmingChunkData.Plant plant = data.get(new FarmingChunkData.Position(block.getX() & 15, y, block.getZ() & 15));
            if (plant != null && plant.natural()) {
                event.setCancelled(true);
            }
        } catch (RuntimeException | IOException error) {
            this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
        }
    }

    /** 活塞移动路径上的任一方块（起点或目标位置）受影响时返回 true。 */
    private boolean moved(List<Block> blocks, BlockFace direction) {
        for (Block block : blocks) {
            if (this.affected(block) || this.affected(block.getRelative(direction))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断方块位置是否被农业数据“占用”。
     *
     * <p>非当前区域拥有的区块不能读数据，只按区块索引是否可能存在数据判断；已拥有的区块中，
     * 该位置或正上方存在植株即视为受影响，否则在配置可用且高度允许时再看正下方是否为
     * 果树/藤蔓（它们的叶片、果实或藤蔓依赖该支撑位置）。读取异常时保守返回 true。</p>
     */
    private boolean affected(Block block) {
        if (!owned(block)) {
            return this.store.mayHaveData(block.getWorld().getUID(), block.getX() >> 4, block.getZ() >> 4);
        }
        try {
            FarmingChunkData data = this.store.find(block.getChunk());
            if (data == null) {
                return false;
            }
            int y = block.getY();
            int x = block.getX() & 15;
            int z = block.getZ() & 15;
            // 先检查当前位置；存在植株时不再查询上方位置，保持短路求值。
            if (y >= -2048 && y <= 2047 && data.get(new FarmingChunkData.Position(x, y, z)) != null) {
                return true;
            }
            if (y >= -2049 && y < 2047 && data.get(new FarmingChunkData.Position(x, y + 1, z)) != null) {
                return true;
            }
            if (this.settings == null || y <= -2048 || y > 2048) {
                return false;
            }
            FarmingChunkData.Plant below = data.get(new FarmingChunkData.Position(x, y - 1, z));
            FarmingSettings.Plant species = below == null ? null : this.settings.plants().get(below.species());
            return species != null && (species.kind() == FarmingSettings.Kind.TREE_FRUIT || species.kind() == FarmingSettings.Kind.VINE);
        } catch (RuntimeException | IOException error) {
            this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
            return true;
        }
    }

    /** 检测服务端是否为区域化多线程实现（Folia）。 */
    private static boolean regionThreaded() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    /** 反射获取区域归属判断方法；非区域化服务端或方法缺失时返回 null。 */
    private static Method ownershipMethod() {
        if (!REGION_THREADED) {
            return null;
        }
        try {
            return Bukkit.class.getMethod("isOwnedByCurrentRegion", World.class, Integer.TYPE, Integer.TYPE);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    /** 当前线程是否拥有该方块所在区块；非区域化服务端始终返回 true。 */
    static boolean owned(Block block) {
        if (!REGION_THREADED) {
            return true;
        }
        if (OWNERSHIP == null) {
            return false;
        }
        try {
            return (Boolean) OWNERSHIP.invoke(null, block.getWorld(), block.getX() >> 4, block.getZ() >> 4);
        } catch (RuntimeException | ReflectiveOperationException ignored) {
            return false;
        }
    }
}
