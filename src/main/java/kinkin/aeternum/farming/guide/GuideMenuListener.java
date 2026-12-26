package kinkin.aeternum.farming.guide;

import kinkin.aeternum.util.PlatformScheduler;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.Plugin;

/**
 * {@link GuideMenu} 的点击/拖拽守卫与动作分发。
 *
 * <p>对应上游 {@code guide.SeasonGuide#click/#drag} 的 GuideMenu 部分：玩家点击 GuideMenu
 * 时取消原版拿取行为，并执行该槽位登记的 {@link Runnable}（例如打开作物合成表）。
 * 动作不会在事件线程内直接执行，而是调度到玩家位置所在区域，并在执行前再次确认玩家在线且
 * 仍打开同一个菜单；任何对 GuideMenu 的拖拽都会被取消。</p>
 */
public final class GuideMenuListener implements Listener {
    private final Plugin plugin;

    public GuideMenuListener(Plugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(
            priority = EventPriority.HIGHEST
    )
    public void onClick(InventoryClickEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (!(holder instanceof GuideMenu menu)) {
            return;
        }

        event.setCancelled(true);
        HumanEntity who = event.getWhoClicked();
        if (who instanceof Player player && (event.getClick() == ClickType.LEFT || event.getClick() == ClickType.RIGHT)) {
            Runnable action = menu.action(event.getRawSlot());
            if (action == null) {
                return;
            }

            PlatformScheduler.executeAtLocation(this.plugin, player.getLocation(), () -> {
                if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == menu) {
                    action.run();
                }
            });
        }
    }

    @EventHandler(
            priority = EventPriority.HIGHEST
    )
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof GuideMenu) {
            event.setCancelled(true);
        }
    }
}
