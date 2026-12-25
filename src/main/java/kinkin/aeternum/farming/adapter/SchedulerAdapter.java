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
    private final Plugin plugin;

    public SchedulerAdapter(Plugin plugin) {
        this.plugin = plugin;
    }

    public boolean isFolia() {
        return PlatformScheduler.hasGlobalRegionScheduler();
    }

    public void global(Runnable action) {
        PlatformScheduler.executeGlobal(this.plugin, action);
    }

    public TaskHandle repeatGlobal(Runnable action, long delay, long period) {
        return PlatformScheduler.runGlobalTimer(this.plugin, action, delay, period);
    }

    public void player(Player player, Runnable action) {
        PlatformScheduler.executeAtLocation(this.plugin, player.getLocation(), action);
    }

    // P1: 先用全局延迟 + 在线判断；Folia 就绪验收前需改为玩家所属区域/实体调度。
    public void playerLater(Player player, Runnable action, long delay) {
        PlatformScheduler.runGlobalLater(this.plugin, () -> {
            if (player.isOnline()) {
                action.run();
            }
        }, Math.max(1L, delay));
    }

    public void region(World world, int chunkX, int chunkZ, Runnable action) {
        PlatformScheduler.executeAtLocation(this.plugin, anchor(world, chunkX, chunkZ), action);
    }

    public TaskHandle regionLater(World world, int chunkX, int chunkZ, Runnable action, long delay) {
        Location location = anchor(world, chunkX, chunkZ);
        return PlatformScheduler.runGlobalLater(this.plugin, () -> PlatformScheduler.executeAtLocation(this.plugin, location, action), Math.max(1L, delay));
    }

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

    private static Location anchor(World world, int chunkX, int chunkZ) {
        return new Location(world, chunkX * 16 + 8, 64, chunkZ * 16 + 8);
    }
}
