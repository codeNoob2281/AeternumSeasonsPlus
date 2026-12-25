package kinkin.aeternum.farming.adapter;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 适配上游 {@code config.PluginSettings} 的世界开关判定。
 *
 * <p>与上游 {@code PluginSettings.allows(String)} 精确对齐：仅判断世界名是否在
 * {@code worlds.disabled_season_fx} 名单中（大小写不敏感），不附加 calendar 通道判定。</p>
 */
public final class PluginSettingsAdapter {
    private final Set<String> disabledWorlds;

    public PluginSettingsAdapter(List<String> disabledWorlds) {
        this.disabledWorlds = disabledWorlds == null ? Set.of() : disabledWorlds.stream().map((name) -> name.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    }

    public boolean allows(String world) {
        return world != null && !this.disabledWorlds.contains(world.toLowerCase(Locale.ROOT));
    }
}
