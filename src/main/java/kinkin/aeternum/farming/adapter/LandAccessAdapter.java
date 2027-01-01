package kinkin.aeternum.farming.adapter;

import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.util.Location;
import com.sk89q.worldguard.LocalPlayer;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.bukkit.WorldGuardPlugin;
import com.sk89q.worldguard.domains.Association;
import com.sk89q.worldguard.protection.association.RegionAssociable;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.sk89q.worldguard.protection.flags.StateFlag.State;
import com.sk89q.worldguard.protection.regions.RegionQuery;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 适配上游 {@code compatibility.LandAccess} 的领地访问判定。
 *
 * <p>依次把服务器上已启用的 WorldGuard、GriefPrevention、GPFlags 包装为规则；任一规则拒绝即
 * 不允许该次变更。未安装对应插件时自动跳过。查询异常时保守地视为“不允许”（并只警告一次），
 * 与上游“blocking protected changes”的行为一致。</p>
 *
 * <p>规则按变更类型区分：{@code BREAK/STORM} 查 WorldGuard 的 BLOCK_BREAK、{@code PLACE} 查
 * BLOCK_PLACE，{@code GROW/SNOW/MELT/FREEZE/THAW} 分别查 CROP_GROWTH / SNOW_FALL / SNOW_MELT /
 * ICE_FORM / ICE_MELT（仅当结果不是 DENY 才放行）；GriefPrevention 只管破坏/放置类，
 * GPFlags 的 NoBlockForm / NoSnowForm / NoIceForm 只管积雪与结冰。</p>
 */
public final class LandAccessAdapter {
    private static final LandAccessAdapter INSTANCE = new LandAccessAdapter();

    private final List<Rule> rules = new ArrayList<>();
    private Plugin owner;

    private LandAccessAdapter() {
    }

    /**
     * 获取当前插件的领地访问适配器（单例），并在首次获取时绑定可用的领地插件。
     */
    public static synchronized LandAccessAdapter of(Plugin plugin) {
        if (plugin != null && INSTANCE.owner != plugin) {
            INSTANCE.bind(plugin);
        }
        return INSTANCE;
    }

    /**
     * 绑定当前插件并尝试挂载 WorldGuard / GriefPrevention / GPFlags 规则。
     *
     * <p>某插件已安装但挂载失败时添加一条恒拒绝的规则：宁可挡住变更，也不放过受保护区域。</p>
     */
    private void bind(Plugin plugin) {
        this.owner = plugin;
        this.rules.clear();
        Plugin worldGuard = plugin.getServer().getPluginManager().getPlugin("WorldGuard");
        if (worldGuard != null && worldGuard.isEnabled()) {
            try {
                this.addRule(plugin, "WorldGuard", worldGuard, new WorldGuardRule());
                plugin.getLogger().info("[farming] WorldGuard land access integration enabled.");
            } catch (RuntimeException | LinkageError error) {
                this.blockAfterFailure(plugin, "WorldGuard", error);
            }
        }
        Plugin griefPrevention = plugin.getServer().getPluginManager().getPlugin("GriefPrevention");
        if (griefPrevention != null && griefPrevention.isEnabled()) {
            try {
                this.addRule(plugin, "GriefPrevention", griefPrevention, new GriefPreventionRule(griefPrevention));
                plugin.getLogger().info("[farming] GriefPrevention land access integration enabled.");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                this.blockAfterFailure(plugin, "GriefPrevention", error);
            }
        }
        Plugin gpFlags = plugin.getServer().getPluginManager().getPlugin("GPFlags");
        if (gpFlags != null && gpFlags.isEnabled()) {
            try {
                this.addRule(plugin, "GPFlags", gpFlags, new GPFlagsRule(gpFlags));
                plugin.getLogger().info("[farming] GPFlags land access integration enabled.");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                this.blockAfterFailure(plugin, "GPFlags", error);
            }
        }
    }

    /**
     * 把一条规则包装为“插件停用即拒绝、异常只警告一次并拒绝”的最终规则。
     */
    private void addRule(Plugin plugin, String name, Plugin dependency, Rule rule) {
        AtomicBoolean warned = new AtomicBoolean();
        this.rules.add((block, actor, change) -> {
            if (!dependency.isEnabled()) {
                return false;
            }
            try {
                return rule.allows(block, actor, change);
            } catch (RuntimeException | LinkageError | ReflectiveOperationException error) {
                if (warned.compareAndSet(false, true)) {
                    plugin.getLogger().warning("[farming] " + name + " land access query failed: " + error);
                }
                return false;
            }
        });
    }

    private void blockAfterFailure(Plugin plugin, String name, Throwable error) {
        plugin.getLogger().warning("[farming] " + name + " land access unavailable, blocking protected changes: " + error);
        this.rules.add((block, actor, change) -> false);
    }

    /**
     * 判断玩家能否对指定方块执行变更。未安装任何领地插件时返回 {@code true}。
     */
    public boolean allows(Block block, Player actor, Change change) {
        if (block == null || block.getWorld() == null) {
            return true;
        }
        try {
            for (Rule rule : this.rules) {
                if (!rule.allows(block, actor, change)) {
                    return false;
                }
            }
            return true;
        } catch (ReflectiveOperationException error) {
            return false;
        }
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

    @FunctionalInterface
    private interface Rule {
        boolean allows(Block block, Player actor, Change change) throws ReflectiveOperationException;
    }

    /**
     * WorldGuard 区域规则（直接使用 WorldGuard API）：有 bypass 权限的玩家直接放行。
     */
    private static final class WorldGuardRule implements Rule {
        private final RegionQuery query = WorldGuard.getInstance().getPlatform().getRegionContainer().createQuery();

        @Override
        public boolean allows(Block block, Player actor, Change change) {
            Location location = BukkitAdapter.adapt(block.getLocation());
            LocalPlayer user = actor == null ? null : WorldGuardPlugin.inst().wrapPlayer(actor);
            if (user != null && WorldGuard.getInstance().getPlatform().getSessionManager().hasBypass(user, BukkitAdapter.adapt(block.getWorld()))) {
                return true;
            }
            RegionAssociable subject = user == null ? regions -> Association.NON_MEMBER : user;
            switch (change) {
                case BREAK:
                    return this.query.testBuild(location, subject, Flags.BLOCK_BREAK);
                case PLACE:
                    return this.query.testBuild(location, subject, Flags.BLOCK_PLACE);
                case STORM:
                    return this.query.testBuild(location, subject, Flags.BLOCK_BREAK);
                case GROW:
                    return this.query.queryState(location, subject, Flags.CROP_GROWTH) != State.DENY;
                case SNOW:
                    return this.query.queryState(location, subject, Flags.SNOW_FALL) != State.DENY;
                case MELT:
                    return this.query.queryState(location, subject, Flags.SNOW_MELT) != State.DENY;
                case FREEZE:
                    return this.query.queryState(location, subject, Flags.ICE_FORM) != State.DENY;
                case THAW:
                    return this.query.queryState(location, subject, Flags.ICE_MELT) != State.DENY;
                default:
                    throw new IllegalArgumentException(change.name());
            }
        }
    }

    /**
     * GriefPrevention 领地规则（反射，避免编译期依赖）：破坏/放置/风暴才判定，生长与天气变化放行。
     */
    private static final class GriefPreventionRule implements Rule {
        private final Object store;
        private final Object build;
        private final Method claimAt;
        private final Method permission;

        GriefPreventionRule(Plugin dependency) throws ReflectiveOperationException {
            Class<? extends Plugin> type = dependency.getClass();
            ClassLoader loader = type.getClassLoader();
            Class<?> claim = loader.loadClass("me.ryanhamshire.GriefPrevention.Claim");
            Class<?> level = loader.loadClass("me.ryanhamshire.GriefPrevention.ClaimPermission");
            this.build = level.getField("Build").get(null);
            this.store = type.getField("dataStore").get(dependency);
            this.claimAt = this.store.getClass().getMethod("getClaimAt", org.bukkit.Location.class, Boolean.TYPE, claim);
            this.permission = claim.getMethod("checkPermission", Player.class, level, Event.class);
        }

        @Override
        public boolean allows(Block block, Player actor, Change change) throws ReflectiveOperationException {
            if (change == Change.GROW || change == Change.SNOW || change == Change.FREEZE) {
                return true;
            }
            Object claim = this.claimAt.invoke(this.store, block.getLocation(), false, null);
            return claim == null || actor != null && this.permission.invoke(claim, actor, this.build, null) == null;
        }
    }

    /**
     * GPFlags 形态旗帜规则（反射）：NoBlockForm + NoSnowForm 禁止积雪，NoBlockForm + NoIceForm 禁止结冰。
     */
    private static final class GPFlagsRule implements Rule {
        private final List<Flag> flags = new ArrayList<>();

        GPFlagsRule(Plugin dependency) throws ReflectiveOperationException {
            Object manager = dependency.getClass().getMethod("getFlagManager").invoke(dependency);
            Method lookup = manager.getClass().getMethod("getFlagDefinitionByName", String.class);
            for (String name : List.of("NoBlockForm", "NoSnowForm", "NoIceForm")) {
                Object definition = lookup.invoke(manager, name);
                if (definition != null) {
                    this.flags.add(new Flag(name, definition, definition.getClass().getMethod("getFlagInstanceAtLocation", org.bukkit.Location.class, Player.class)));
                }
            }
        }

        @Override
        public boolean allows(Block block, Player actor, Change change) throws ReflectiveOperationException {
            if (change != Change.SNOW && change != Change.FREEZE) {
                return true;
            }
            String specific = change == Change.SNOW ? "NoSnowForm" : "NoIceForm";
            for (Flag flag : this.flags) {
                if ((flag.name().equals("NoBlockForm") || flag.name().equals(specific))
                        && flag.at().invoke(flag.definition(), block.getLocation(), actor) != null) {
                    return false;
                }
            }
            return true;
        }

        private record Flag(String name, Object definition, Method at) {
        }
    }
}
