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
     * 把文本中基岩版字体无法显示的装饰字符清理掉。
     */
    public static String readable(String text) {
        return text.replace("—", "-").replace("»", ">").replace("•", "/").replaceAll("[☾☀❄⚡✦☁☂☃✿★☽]|[\\p{Co}\\x{1F300}-\\x{1FAFF}]|\\uFE0F", "").trim();
    }
}
