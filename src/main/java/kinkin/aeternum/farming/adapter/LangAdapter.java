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
 * <p>把上游 {@code Lang} 的文本、占位符替换与基岩可读化语义桥接到当前
 * {@link LanguageManager}：使用 {@link LanguageManager} 时，{@code text(key)} 优先按当前线程
 * 查看者翻译，否则回退 {@code trServer(key)}；带变量的重载按 {@code {name}} 形式替换占位符；
 * {@code has(key)} 以全部已加载语言包（en_US、zh_CN）的译文判断是否存在。</p>
 *
 * <p>另提供按语言文件加载的构造（{@code LangAdapter(File)}），供 {@code FarmingRecipeService}
 * 生成 {@code ExactChoice} 多语言候选物品时使用。该模式下翻译只读取当前 YAML 文件，缺失键返回
 * 键名，不查询 {@link LanguageManager}。</p>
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

    /**
     * 使用运行时语言管理器构造翻译门面。
     *
     * @param language 当前语言管理器
     */
    public LangAdapter(LanguageManager language) {
        this.language = language;
        this.yaml = null;
    }

    /**
     * 从语言 YAML 文件构造翻译门面。
     *
     * @param file 语言文件
     * @throws Exception 读取或解析文件失败
     */
    public LangAdapter(File file) throws Exception {
        this.language = null;
        this.yaml = new YamlConfiguration();
        this.yaml.load(file);
    }

    /**
     * 在当前线程临时把玩家设为翻译上下文，供无玩家参数的 {@code text} 使用其客户端语言。
     *
     * <p>支持嵌套调用：退出时恢复调用前的查看者；若此前没有查看者则移除 ThreadLocal，
     * 避免线程复用导致玩家上下文泄漏。</p>
     *
     * @param player 当前查看者；为 {@code null} 时等同于无查看者
     * @param action 在上下文内执行的操作
     */
    public static void withViewer(Player player, Runnable action) {
        Player previousViewer = VIEWER.get();
        VIEWER.set(player);
        try {
            action.run();
        } finally {
            if (previousViewer == null) {
                VIEWER.remove();
            } else {
                VIEWER.set(previousViewer);
            }
        }
    }

    /**
     * 按当前翻译上下文返回文本。
     *
     * <p>YAML 文件模式直接读取文件并在存在时转换 {@code &} 颜色代码；LanguageManager 模式优先
     * 使用 {@link #withViewer} 设置的当前线程查看者，否则使用服务端默认语言。</p>
     */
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
     *
     * <p>YAML 文件模式下忽略 {@code player}，读取当前文件。</p>
     */
    public String text(Player player, String key) {
        return this.language == null ? this.text(key) : this.language.tr(player, key);
    }

    /**
     * 按当前翻译上下文替换 {@code {name}} 占位符并翻译。
     *
     * <p>YAML 文件模式按条目顺序逐个替换占位符，再转换 {@code &} 颜色代码；键不存在时直接
     * 返回键名。LanguageManager 模式将变量表原样传给
     * {@link LanguageManager#trf(Player, String, Map)}，保留其 null 处理与遍历语义。</p>
     *
     * @param key       翻译键
     * @param variables 占位符变量表，键必须为字符串
     * @return 替换并翻译后的文本
     */
    public String text(String key, Map<?, ?> variables) {
        if (this.yaml != null) {
            String value = this.yaml.getString(key);
            if (value == null) {
                return key;
            }
            for (Map.Entry<?, ?> entry : variables.entrySet()) {
                value = value.replace("{" + entry.getKey() + "}", String.valueOf(entry.getValue()));
            }
            return ChatColor.translateAlternateColorCodes('&', value);
        }
        Player viewer = VIEWER.get();
        if (viewer != null) {
            return this.language.trf(viewer, key, asStringKeyedMap(variables));
        }
        return this.language.trf(null, key, asStringKeyedMap(variables));
    }

    /**
     * 按指定玩家语言翻译并替换占位符（不依赖 {@link #withViewer}）。
     *
     * <p>YAML 文件模式下忽略 {@code player}，等价于 {@link #text(String, Map)}；
     * 否则将变量表原样传给 {@link LanguageManager#trf(Player, String, Map)}。</p>
     */
    public String text(Player player, String key, Map<?, ?> variables) {
        return this.language == null
                ? this.text(key, variables)
                : this.language.trf(player, key, asStringKeyedMap(variables));
    }

    /**
     * 按指定玩家语言翻译；YAML 文件模式下忽略玩家并读取当前文件。
     *
     * <p>与 {@link #text(Player, String)} 等价，保留上游 {@code tr} 命名。</p>
     */
    public String tr(Player player, String key) {
        return this.language == null ? this.text(key) : this.language.tr(player, key);
    }

    /**
     * 按服务端默认语言翻译；YAML 文件模式下读取当前文件。
     */
    public String trServer(String key) {
        return this.language == null ? this.text(key) : this.language.trServer(key);
    }

    /**
     * 判断是否存在该键的非空译文。
     *
     * <p>YAML 文件模式要求键值为字符串；LanguageManager 模式检查所有已加载语言包，
     * 任一语言存在非空译文即返回 {@code true}（因此 en_US 有键时必为 {@code true}）。</p>
     */
    public boolean has(String key) {
        if (this.yaml != null) {
            return this.yaml.isString(key);
        }
        return !this.language.getAllTranslations(key).isEmpty();
    }

    /**
     * 把 {@code &} 颜色代码转换为实际颜色字符。
     */
    public String color(String value) {
        return ChatColor.translateAlternateColorCodes('&', value);
    }

    /**
     * 判断玩家是否为基岩版客户端。
     */
    public boolean bedrock(Player player) {
        return BedrockPlayers.isBedrock(player);
    }

    /**
     * 按玩家客户端类型清理文本：基岩版玩家返回去除装饰字符后的文本，Java 版原样返回。
     */
    public String readable(Player player, String text) {
        return this.bedrock(player) ? BedrockAdapter.readable(text) : text;
    }

    /**
     * 将通配符变量表按 {@link LanguageManager#trf} 的签名传入。
     *
     * <p>调用点均以字符串为键（如 {@code Map.of(...)}）；这里仅做擦除后的视图转换，
     * 不复制或改写映射，以保持原有的遍历顺序、null 处理与异常行为。</p>
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> asStringKeyedMap(Map<?, ?> variables) {
        return (Map<String, Object>) variables;
    }
}
