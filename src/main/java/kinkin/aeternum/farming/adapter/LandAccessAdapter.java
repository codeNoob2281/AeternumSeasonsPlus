package kinkin.aeternum.farming.adapter;

import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 适配上游 {@code compatibility.LandAccess} 的领地访问判定。
 *
 * <p><b>P1 放行桩</b>：所有判定一律返回 {@code true}（允许），仅首次调用时记录一条警告日志。
 * 决策 3：允许先以桩合入 dev 内测，<b>上线前必须补齐 WorldGuard / GPFlags / GriefPrevention
 * 的真实判定</b>（P5.3 发布门禁）。TODO 见 {@link #allows(Block, Player, Change)}。</p>
 */
public final class LandAccessAdapter {
    private static final LandAccessAdapter INSTANCE = new LandAccessAdapter();
    private static final AtomicBoolean WARNED = new AtomicBoolean();

    private LandAccessAdapter() {
    }

    /**
     * 获取当前插件的领地访问适配器（单例）。
     */
    public static LandAccessAdapter of(Plugin plugin) {
        if (WARNED.compareAndSet(false, true) && plugin != null) {
            plugin.getLogger().warning("[farming] LandAccessAdapter 仍为全部放行桩，上线前必须补齐 WorldGuard/GPFlags/GriefPrevention 真实判定（TODO）。");
        }
        return INSTANCE;
    }

    // TODO(决策 3 / P5 发布门禁): 接入 WorldGuard / GPFlags / GriefPrevention 的真实领地判定。
    public boolean allows(Block block, Player actor, Change change) {
        return true;
    }

    public boolean allows(Block block, Change change) {
        return this.allows(block, null, change);
    }

    public enum Change {
        BREAK,
        PLACE,
        GROW,
        SNOW,
        MELT,
        FREEZE,
        THAW,
        STORM
    }
}
