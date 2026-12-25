package kinkin.aeternum.farming.adapter;

import kinkin.aeternum.compat.BedrockPlayers;
import kinkin.aeternum.lang.LanguageManager;
import net.md_5.bungee.api.ChatColor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.util.Map;

/**
 * 适配上游 {@code kinkin.aeternumseasons.lang.Lang} 的翻译门面。
 *
 * <p>把上游 {@code Lang} 的文本/占位符/基岩可读化语义桥接到当前 {@link LanguageManager}：
 * {@code text(key)} → {@code trServer(key)}；{@code text(key, map)} → {@code trf(null, key, map)}；
 * {@code has(key)} 用跨语言的全部译文判断（en_US 有键即为 true）。</p>
 *
 * <p>另提供按语言文件加载的构造（{@code LangAdapter(File)}），供 {@code FarmingRecipeService}
 * 生成 {@code ExactChoice} 多语言候选物品时使用。</p>
 *
 * <p>当前项目的语言是逐玩家解析的（{@link LanguageManager#tr(Player, String)}）。
 * 上游代码只调用无玩家参数的 {@code text(key)}；在玩家交互路径中通过
 * {@link #withViewer(Player, Runnable)} 设置当前查看者，{@code text} 会优先按该玩家的
 * 客户端语言翻译，其余情况回退 {@code trServer}（服务端默认）。</p>
 */
public final class LangAdapter {
    private static final ThreadLocal<Player> VIEWER = new ThreadLocal<>();
    private final LanguageManager language;
    private final YamlConfiguration yaml;

    public LangAdapter(LanguageManager language) {
        this.language = language;
        this.yaml = null;
    }

    public LangAdapter(File file) throws Exception {
        this.language = null;
        this.yaml = new YamlConfiguration();
        this.yaml.load(file);
    }

    /**
     * 在当前线程临时把玩家设为翻译上下文，供无玩家参数的 {@code text} 使用其客户端语言。
     */
    public static void withViewer(Player player, Runnable action) {
        Player previous = VIEWER.get();
        VIEWER.set(player);
        try {
            action.run();
        } finally {
            if (previous == null) {
                VIEWER.remove();
            } else {
                VIEWER.set(previous);
            }
        }
    }

    public String text(String key) {
        if (this.yaml != null) {
            String value = this.yaml.getString(key);
            return value == null ? key : ChatColor.translateAlternateColorCodes('&', value);
        }
        Player viewer = VIEWER.get();
        if (viewer != null) {
            return this.language.tr(viewer, key);
        }
        return this.language.trServer(key);
    }

    /**
     * 按指定玩家语言翻译（不依赖 {@link #withViewer}）。
     */
    public String text(Player player, String key) {
        return this.language == null ? this.text(key) : this.language.tr(player, key);
    }

    @SuppressWarnings("unchecked")
    public String text(String key, Map values) {
        if (this.yaml != null) {
            String value = this.yaml.getString(key);
            if (value == null) {
                return key;
            }
            for (Object raw : values.entrySet()) {
                Map.Entry<Object, Object> entry = (Map.Entry<Object, Object>) raw;
                value = value.replace("{" + entry.getKey() + "}", String.valueOf(entry.getValue()));
            }
            return ChatColor.translateAlternateColorCodes('&', value);
        }
        Player viewer = VIEWER.get();
        if (viewer != null) {
            return this.language.trf(viewer, key, (Map<String, Object>) values);
        }
        return this.language.trf(null, key, (Map<String, Object>) values);
    }

    /**
     * 按指定玩家语言翻译并替换占位符（不依赖 {@link #withViewer}）。
     */
    @SuppressWarnings("unchecked")
    public String text(Player player, String key, Map values) {
        return this.language == null ? this.text(key, values) : this.language.trf(player, key, (Map<String, Object>) values);
    }

    public String tr(Player player, String key) {
        return this.language == null ? this.text(key) : this.language.tr(player, key);
    }

    public String trServer(String key) {
        return this.language == null ? this.text(key) : this.language.trServer(key);
    }

    public boolean has(String key) {
        if (this.yaml != null) {
            return this.yaml.isString(key);
        }
        return !this.language.getAllTranslations(key).isEmpty();
    }

    public String color(String value) {
        return ChatColor.translateAlternateColorCodes('&', value);
    }

    public boolean bedrock(Player player) {
        return BedrockPlayers.isBedrock(player);
    }

    public String readable(Player player, String text) {
        return this.bedrock(player) ? BedrockAdapter.readable(text) : text;
    }
}
