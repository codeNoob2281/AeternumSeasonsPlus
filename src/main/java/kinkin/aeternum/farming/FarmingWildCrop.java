package kinkin.aeternum.farming;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;

final class FarmingWildCrop {
   private FarmingWildCrop() {
   }

   static boolean supports(FarmingSettings.Plant species) {
      return species.kind() == FarmingSettings.Kind.FARMLAND || species.kind() == FarmingSettings.Kind.WET_FARMLAND;
   }

   static boolean soil(Material material) {
      return material == Material.GRASS_BLOCK || material == Material.DIRT || material == Material.COARSE_DIRT || material == Material.PODZOL || material == Material.MOSS_BLOCK;
   }

   static boolean trellis(Material type) {
      if (type == null) {
         return false;
      } else {
         return type.name().endsWith("_LOG") || type.name().endsWith("_PLANKS") || type.name().endsWith("_WOOD") || type.name().endsWith("_LEAVES");
      }
   }

   static boolean valid(Block block, FarmingSettings.Plant species) {
      if (species.kind() == FarmingSettings.Kind.VINE) {
         return block.getType() == Material.CAVE_VINES && trellis(block.getRelative(BlockFace.UP).getType());
      } else {
         return supports(species) && block.getType() == Material.SWEET_BERRY_BUSH && soil(block.getRelative(BlockFace.DOWN).getType());
      }
   }
}
