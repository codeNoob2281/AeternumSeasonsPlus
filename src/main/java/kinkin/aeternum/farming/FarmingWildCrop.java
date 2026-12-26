package kinkin.aeternum.farming;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;

/**
 * 野生（自然生成）作物的环境判定工具。
 *
 * <p>定义哪些作物物种会自然生成、甜浆果丛可生长的土壤方块、藤蔓/树果可攀附的棚架材质，
 * 并校验方块当前是否仍是合法的野生作物形态。被 {@code FarmingNaturalService} 与
 * {@code FarmingBreakListener} 等用于自然生成和失效检测。</p>
 */
final class FarmingWildCrop {
    private FarmingWildCrop() {
    }

    /**
     * 是否属于可自然生成在耕地类方块上的作物。
     */
    static boolean supports(FarmingSettings.Plant species) {
        return species.kind() == FarmingSettings.Kind.FARMLAND || species.kind() == FarmingSettings.Kind.WET_FARMLAND;
    }

    /**
     * 甜浆果丛可扎根的土壤方块。
     */
    static boolean soil(Material material) {
        return material == Material.GRASS_BLOCK || material == Material.DIRT || material == Material.COARSE_DIRT || material == Material.PODZOL || material == Material.MOSS_BLOCK;
    }

    /**
     * 可作为藤蔓/树果棚架的材质：任意原木、木板、木质方块或树叶。
     */
    static boolean trellis(Material type) {
        if (type == null) {
            return false;
        }
        return type.name().endsWith("_LOG") || type.name().endsWith("_PLANKS") || type.name().endsWith("_WOOD") || type.name().endsWith("_LEAVES");
    }

    /**
     * 校验方块是否仍符合该物种的野生作物形态。
     *
     * <p>藤蔓要求方块为洞穴藤蔓且上方是棚架；其他可支持物种要求为甜浆果丛且下方是土壤。</p>
     */
    static boolean valid(Block block, FarmingSettings.Plant species) {
        if (species.kind() == FarmingSettings.Kind.VINE) {
            return block.getType() == Material.CAVE_VINES && trellis(block.getRelative(BlockFace.UP).getType());
        }
        return supports(species) && block.getType() == Material.SWEET_BERRY_BUSH && soil(block.getRelative(BlockFace.DOWN).getType());
    }
}
