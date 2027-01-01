package kinkin.aeternum.farming;

import java.util.Map;
import kinkin.aeternum.farming.adapter.LangAdapter;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;

/**
 * 玩家交互辅助：把点击位置解析到真正的农业目标方块，并发送动作栏反馈。
 *
 * <p>{@link #target(Block, FarmingChunkData, FarmingSettings)} 在点击处本身没有植物记录、
 * 且点击的是藤蔓或果实所依附的棚架（原木、木板、木质方块或树叶）时，向下寻找植物记录。
 * 这样玩家点击上方的棚架仍能命中下方的藤蔓或果实；其余情况原样返回点击方块。
 */
final class FarmingInteraction {
    private FarmingInteraction() {
    }

    /**
     * 把世界坐标转换为区块内局部坐标；{@code & 15} 对负数也得到 0..15 的模值。
     * Y 保持世界绝对坐标，因为区块数据按绝对 Y 存储。
     */
    static FarmingChunkData.Position position(Block block) {
        return new FarmingChunkData.Position(block.getX() & 15, block.getY(), block.getZ() & 15);
    }

    /**
     * 解析交互目标。只有点击位置没有植物记录、Y 坐标允许下移一格、且点击的是棚架材质时才检查下方；
     * 下方植物必须存在、不是树苗、物种定义存在且位置仍通过对应类型的有效性校验，否则返回原点击方块。
     */
    static Block target(Block clicked, FarmingChunkData data, FarmingSettings settings) {
        // Y <= -2048 时下移会超出 FarmingChunkData.Position 的合法高度范围，因此在入口处直接返回。
        if (data.get(position(clicked)) != null
                || clicked.getY() <= -2048
                || !FarmingWildCrop.trellis(clicked.getType())) {
            return clicked;
        }

        Block below = clicked.getRelative(BlockFace.DOWN);
        FarmingChunkData.Plant plant = data.get(position(below));
        if (plant == null || plant.sapling()) {
            return clicked;
        }

        FarmingSettings.Plant species = settings.plants().get(plant.species());
        if (species == null) {
            return clicked;
        }

        return switch (species.kind()) {
            case TREE_FRUIT -> FarmingTreeFruitService.valid(below, species) ? below : clicked;
            case VINE -> FarmingWildCrop.valid(below, species) ? below : clicked;
            default -> clicked;
        };
    }

    /** 以动作栏向玩家发送当前阶段/最大阶段提示，文案按玩家语言解析。 */
    static void feedback(Player player, LangAdapter lang, String key, int stage, int max) {
        String message = lang.text(player, "farming.interact." + key, Map.of("stage", stage, "max", max));
        player.spigot().sendMessage(ChatMessageType.ACTION_BAR, TextComponent.fromLegacyText(message));
    }
}
