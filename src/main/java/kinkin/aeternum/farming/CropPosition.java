package kinkin.aeternum.farming;

import java.util.UUID;
import org.bukkit.block.Block;

record CropPosition(UUID world, int x, int y, int z) {
   static CropPosition of(Block block) {
      return new CropPosition(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
   }

   int chunkX() {
      return this.x >> 4;
   }

   int chunkZ() {
      return this.z >> 4;
   }
}
