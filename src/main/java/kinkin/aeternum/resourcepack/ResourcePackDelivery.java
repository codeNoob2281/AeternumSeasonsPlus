package kinkin.aeternum.resourcepack;

import kinkin.aeternum.AeternumSeasonsPlugin;
import kinkin.aeternum.compat.BedrockPlayers;
import kinkin.aeternum.lang.LanguageManager;
import kinkin.aeternum.util.PlatformScheduler;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Java 玩家材质包请求的会话调度与客户端状态日志。
 *
 * <p>进服后按配置延迟在玩家所属执行上下文发送请求；每次连接有独立会话标识，
 * 退服、快速重连和重载都会使旧任务失效，且每次连接最多发送一次。发送前复查
 * 来源就绪、开关、在线状态、会话、{@code NPC} 元数据与基岩玩家识别。状态事件只处理
 * 本模块固定 UUID 的请求，仅用于日志，不重试、不踢人、不移除其他插件的资源包。</p>
 */
public final class ResourcePackDelivery implements Listener {
    /**
     * Plus 专用的稳定资源包 UUID，用于区分其他插件的请求与状态事件。
     */
    public static final UUID PACK_ID = UUID.fromString("a5d1c8e2-6f3b-4a79-8e54-0c2b7d9f1a63");

    /**
     * 某次配置生效后的不可变发送参数。
     */
    public record SendState(boolean enabled, boolean autoSend, boolean required, boolean notifyAdmins,
                            int delayTicks, String url, byte[] hashBytes, String sha1, boolean ready,
                            LanguageManager lang) {
        /**
         * 是否具备发送条件（开关、就绪状态与必要参数均满足）。
         */
        public boolean shouldSchedule() {
            return this.enabled && this.autoSend && this.ready && this.url != null
                    && this.hashBytes != null && this.lang != null;
        }

        /**
         * 禁用状态的空发送参数，仍保留语言与通知开关用于状态日志。
         */
        public static SendState disabled(LanguageManager lang) {
            return new SendState(false, false, false, true, 1, null, null, null, false, lang);
        }
    }

    private final AeternumSeasonsPlugin plugin;
    private final Map<UUID, Pending> pending = new HashMap<>();
    private long nextSession;
    private volatile SendState state = SendState.disabled(null);

    public ResourcePackDelivery(AeternumSeasonsPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * 重载策略：先取消全部旧延迟任务，再替换发送参数与语言服务。
     */
    public void reload(SendState newState) {
        this.cancelPending();
        this.state = newState;
    }

    /**
     * 重载/停用前的暂停：取消全部待发送任务并立即停止新请求，直至新的配置就绪。
     */
    public void pause(LanguageManager lang) {
        this.cancelPending();
        this.state = SendState.disabled(lang);
    }

    /**
     * 停止分发并清理全部待发送任务。
     */
    public void shutdown() {
        this.cancelPending();
        this.state = SendState.disabled(this.state.lang());
    }

    /**
     * 玩家进服：使旧连接会话失效，并在延迟后于玩家所属上下文尝试发送。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID playerId = player.getUniqueId();
        Pending previous = this.takeAny(playerId);
        if (previous != null) {
            previous.cancel();
        }
        SendState current = this.state;
        if (!current.shouldSchedule()) {
            return;
        }
        long session = ++this.nextSession;
        Pending entry = new Pending(session);
        synchronized (this) {
            this.pending.put(playerId, entry);
        }
        PlatformScheduler.TaskHandle handle;
        try {
            handle = PlatformScheduler.runForEntityLater(this.plugin, player,
                    () -> this.trySend(player, session),
                    () -> this.retire(playerId, session),
                    current.delayTicks());
        } catch (Throwable failure) {
            this.retire(playerId, session);
            this.plugin.getLogger().log(Level.WARNING,
                    "[AeternumSeasons] Failed to schedule resource pack request for "
                            + player.getName() + ": " + failure.getMessage());
            return;
        }
        if (handle == null) {
            this.retire(playerId, session);
            return;
        }
        entry.setHandle(handle);
    }

    /**
     * 退服：取消该玩家尚未执行的延迟发送。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Pending previous = this.takeAny(event.getPlayer().getUniqueId());
        if (previous != null) {
            previous.cancel();
        }
    }

    /**
     * 延迟到期：在玩家所属执行上下文复查条件后追加资源包请求。
     */
    private void trySend(Player player, long session) {
        Pending entry = this.takePending(player.getUniqueId(), session);
        if (entry == null) {
            return;
        }
        entry.cancel();
        SendState current = this.state;
        if (!current.shouldSchedule()) {
            return;
        }
        if (!player.isOnline()) {
            return;
        }
        if (player.hasMetadata("NPC")) {
            return;
        }
        if (BedrockPlayers.isBedrock(player)) {
            return;
        }
        try {
            String prompt = current.lang().tr(player, "resourcepack.prompt");
            player.addResourcePack(PACK_ID, current.url(), current.hashBytes(), prompt, current.required());
        } catch (Throwable failure) {
            this.plugin.getLogger().log(Level.WARNING,
                    "[AeternumSeasons] Failed to send resource pack to " + player.getName()
                            + ": " + failure.getMessage());
        }
    }

    /**
     * 客户端回报本模块资源包的加载状态；仅用于管理员日志，不重试也不分离玩家。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onResourcePackStatus(PlayerResourcePackStatusEvent event) {
        if (!PACK_ID.equals(event.getID())) {
            return;
        }
        SendState current = this.state;
        if (!current.notifyAdmins() || current.lang() == null) {
            return;
        }
        Player player = event.getPlayer();
        PlayerResourcePackStatusEvent.Status status = event.getStatus();
        String key = statusKey(status);
        if (key == null) {
            this.plugin.getLogger().warning("[AeternumSeasons] Resource pack status " + status
                    + " for " + player.getName());
            return;
        }
        String message = ChatColor.stripColor(current.lang().trServer(key)
                .replace("{player}", player.getName()));
        if (isSuccessStatus(status)) {
            this.plugin.getLogger().info(message);
        } else {
            this.plugin.getLogger().warning(message);
        }
    }

    private static boolean isSuccessStatus(PlayerResourcePackStatusEvent.Status status) {
        return status == PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED
                || status == PlayerResourcePackStatusEvent.Status.ACCEPTED
                || status == PlayerResourcePackStatusEvent.Status.DOWNLOADED;
    }

    private static String statusKey(PlayerResourcePackStatusEvent.Status status) {
        return switch (status) {
            case SUCCESSFULLY_LOADED -> "resourcepack.status.successfully_loaded";
            case DECLINED -> "resourcepack.status.declined";
            case FAILED_DOWNLOAD -> "resourcepack.status.failed_download";
            case ACCEPTED -> "resourcepack.status.accepted";
            case DOWNLOADED -> "resourcepack.status.downloaded";
            case INVALID_URL -> "resourcepack.status.invalid_url";
            case FAILED_RELOAD -> "resourcepack.status.failed_reload";
            case DISCARDED -> "resourcepack.status.discarded";
        };
    }

    private Pending takePending(UUID playerId, long session) {
        synchronized (this) {
            Pending entry = this.pending.get(playerId);
            if (entry == null || entry.session != session) {
                return null;
            }
            this.pending.remove(playerId);
            return entry;
        }
    }

    private Pending takeAny(UUID playerId) {
        synchronized (this) {
            return this.pending.remove(playerId);
        }
    }

    private void retire(UUID playerId, long session) {
        Pending entry = this.takePending(playerId, session);
        if (entry != null) {
            entry.cancel();
        }
    }

    private void cancelPending() {
        List<Pending> entries;
        synchronized (this) {
            entries = new ArrayList<>(this.pending.values());
            this.pending.clear();
        }
        for (Pending entry : entries) {
            entry.cancel();
        }
    }

    /**
     * 一次连接对应的待发送任务句柄，支持在任务尚未返回句柄时先标记取消。
     */
    private static final class Pending {
        private final long session;
        private PlatformScheduler.TaskHandle handle;
        private boolean cancelled;

        private Pending(long session) {
            this.session = session;
        }

        private synchronized void setHandle(PlatformScheduler.TaskHandle newHandle) {
            if (this.cancelled) {
                this.cancelHandle(newHandle);
                return;
            }
            this.handle = newHandle;
        }

        private synchronized void cancel() {
            this.cancelled = true;
            this.cancelHandle(this.handle);
            this.handle = null;
        }

        private void cancelHandle(PlatformScheduler.TaskHandle target) {
            if (target == null) {
                return;
            }
            try {
                target.cancel();
            } catch (Throwable ignored) {
                // 任务已结束或调度器已关闭时取消失败不影响后续清理。
            }
        }
    }
}
