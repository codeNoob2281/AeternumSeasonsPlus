package kinkin.aeternum.farming.adapter;

import kinkin.aeternum.util.PlatformScheduler;
import kinkin.aeternum.util.PlatformScheduler.TaskHandle;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * 适配上游 {@code platform.PlatformScheduler} 的实例化调度门面。
 *
 * <p>当前项目的 {@link PlatformScheduler} 是静态工具类；这里包装成上游需要的实例 API。
 * Folia 区域调度通过 {@link PlatformScheduler#executeAtLocation} 的反射路径完成；
 * {@code playerLater} 在 P1 阶段先用 {@code runGlobalLater} + 在线判断（Folia 就绪验收前
 * 需改为玩家所属区域/实体调度）。</p>
 */
public final class SchedulerAdapter {
    /**
     * 一个区块的边长（方块数）。
     */
    private static final int CHUNK_SIZE = 16;
    /**
     * 区块中心相对区块起点的偏移。
     */
    private static final int CHUNK_CENTER_OFFSET = 8;
    /**
     * 区域调度锚点的固定 Y 高度；位置只用于定位所属区域，不参与实际方块操作。
     */
    private static final int ANCHOR_Y = 64;

    private final Plugin plugin;

    /**
     * 创建调度适配器。
     *
     * @param plugin 调度任务所属插件
     */
    public SchedulerAdapter(Plugin plugin) {
        this.plugin = plugin;
    }

    /**
     * 当前服务端是否提供 Folia 的全局区域调度器。
     */
    public boolean isFolia() {
        return PlatformScheduler.hasGlobalRegionScheduler();
    }

    /**
     * 在全局线程执行一次任务。
     */
    public void global(Runnable action) {
        PlatformScheduler.executeGlobal(this.plugin, action);
    }

    /**
     * 在全局线程以固定周期执行任务，返回可取消的句柄。
     */
    public TaskHandle repeatGlobal(Runnable action, long delay, long period) {
        return PlatformScheduler.runGlobalTimer(this.plugin, action, delay, period);
    }

    /**
     * 在玩家当前所在位置所属区域执行一次任务。
     */
    public void player(Player player, Runnable action) {
        PlatformScheduler.executeAtLocation(this.plugin, player.getLocation(), action);
    }

    /**
     * 延迟后执行任务，且仅在玩家仍在线时运行动作。
     *
     * <p>P1 临时实现：先用全局延迟 + 在线判断；Folia 就绪验收前需改为玩家所属区域/实体调度。
     * 延迟小于 1 tick 时按 1 tick 处理。</p>
     */
    public void playerLater(Player player, Runnable action, long delay) {
        PlatformScheduler.runGlobalLater(this.plugin, () -> {
            if (player.isOnline()) {
                action.run();
            }
        }, Math.max(1L, delay));
    }

    /**
     * 在指定区块所属区域执行一次任务。
     */
    public void region(World world, int chunkX, int chunkZ, Runnable action) {
        PlatformScheduler.executeAtLocation(this.plugin, anchor(world, chunkX, chunkZ), action);
    }

    /**
     * 延迟后将任务转交指定区块所属区域执行；锚点位置在调用时计算。
     *
     * <p>延迟小于 1 tick 时按 1 tick 处理。</p>
     */
    public TaskHandle regionLater(World world, int chunkX, int chunkZ, Runnable action, long delay) {
        Location location = anchor(world, chunkX, chunkZ);
        return PlatformScheduler.runGlobalLater(this.plugin,
                () -> PlatformScheduler.executeAtLocation(this.plugin, location, action),
                Math.max(1L, delay));
    }

    /**
     * 在实体当前所属区域执行一次任务；若实体为空、已失效或在区域任务运行前失效，
     * 则调用 {@code retired}（非空时）。
     */
    public void entity(Entity entity, Runnable action, Runnable retired) {
        if (entity == null || !entity.isValid()) {
            if (retired != null) {
                retired.run();
            }
            return;
        }

        PlatformScheduler.executeAtLocation(this.plugin, entity.getLocation(), () -> {
            if (entity.isValid()) {
                action.run();
            } else if (retired != null) {
                retired.run();
            }
        });
    }

    /**
     * 延迟后若实体仍有效，则在其所属区域执行一次任务；实体为 {@code null} 时直接忽略。
     *
     * <p>延迟小于 1 tick 时按 1 tick 处理。</p>
     */
    public void entityLater(Entity entity, Runnable action, long delay) {
        if (entity == null) {
            return;
        }

        PlatformScheduler.runGlobalLater(this.plugin, () -> {
            if (entity.isValid()) {
                PlatformScheduler.executeAtLocation(this.plugin, entity.getLocation(), action);
            }
        }, Math.max(1L, delay));
    }

    /**
     * 计算区块中心附近的区域调度锚点。
     */
    private static Location anchor(World world, int chunkX, int chunkZ) {
        return new Location(world, chunkX * CHUNK_SIZE + CHUNK_CENTER_OFFSET, ANCHOR_Y,
                chunkZ * CHUNK_SIZE + CHUNK_CENTER_OFFSET);
    }
}
