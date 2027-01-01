package kinkin.aeternum.farming.adapter;

import kinkin.aeternum.compat.BedrockPlayers;
import org.bukkit.entity.Player;

/**
 * 适配上游 {@code compatibility.BedrockPlayers} 的基岩版玩家判断。
 */
public final class BedrockAdapter {
    private BedrockAdapter() {
    }

    /**
     * 玩家是否为基岩版（Floodgate / Geyser）客户端。
     */
    public static boolean contains(Player player) {
        return BedrockPlayers.isBedrock(player);
    }

    /**
     * 把文本中基岩版字体无法显示的装饰字符清理掉，并把常见分隔符替换为 ASCII 字符。
     *
     * <p>会移除月相/天气等装饰图标、Unicode 私用区字符、emoji 以及变体选择符；
     * 替换规则保持与上游一致，仅用于基岩版客户端的展示文本。</p>
     */
    public static String readable(String text) {
        return text.replace("—", "-")
                .replace("»", ">")
                .replace("•", "/")
                .replaceAll("[☾☀❄⚡✦☁☂☃✿★☽]|[\\p{Co}\\x{1F300}-\\x{1FAFF}]|\\uFE0F", "")
                .trim();
    }
}
