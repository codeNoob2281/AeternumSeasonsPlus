package kinkin.aeternum.farming.adapter;

import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 适配上游 {@code compatibility.LandAccess} 的领地访问判定。
 *
 * <p><b>P1 放行桩</b>：所有判定一律返回 {@code true}（允许），至多记录一次警告日志。
 * 决策 3：允许先以桩合入 dev 内测，<b>上线前必须补齐 WorldGuard / GPFlags / GriefPrevention
 * 的真实判定</b>（P5.3 发布门禁）。TODO 见 {@link #allows(Block, Player, Change)}。</p>
 */
public final class LandAccessAdapter {
    private static final LandAccessAdapter INSTANCE = new LandAccessAdapter();
    // 一次性警告标记：首次调用即置位；若当次 plugin 为 null，后续调用也不会再输出警告。
    private static final AtomicBoolean WARNED = new AtomicBoolean();

    private LandAccessAdapter() {
    }

    /**
     * 获取当前插件的领地访问适配器（单例）。
     *
     * <p>首次调用会置位一次性警告标记；仅当本次 {@code plugin} 非空时输出放行桩警告。</p>
     */
    public static LandAccessAdapter of(Plugin plugin) {
        if (WARNED.compareAndSet(false, true) && plugin != null) {
            plugin.getLogger().warning(
                    "[farming] LandAccessAdapter 仍为全部放行桩，上线前必须补齐 WorldGuard/GPFlags/GriefPrevention 真实判定（TODO）。");
        }
        return INSTANCE;
    }

    // TODO(决策 3 / P5 发布门禁): 接入 WorldGuard / GPFlags / GriefPrevention 的真实领地判定。
    /**
     * 判断玩家能否对指定方块执行变更；当前为放行桩，始终返回 {@code true}。
     *
     * @param block  目标方块
     * @param actor  触发变更的玩家；无玩家上下文时为 {@code null}
     * @param change 变更类型
     * @return 始终为 {@code true}
     */
    public boolean allows(Block block, Player actor, Change change) {
        return true;
    }

    /**
     * 无玩家上下文的变更判定，等价于 {@link #allows(Block, Player, Change)} 传入
     * {@code actor = null}。
     */
    public boolean allows(Block block, Change change) {
        return this.allows(block, null, change);
    }

    /**
     * 领地判定所针对的方块变更类型。
     */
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
