package kinkin.aeternum.farming;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;

final class GreenhouseDetector {
   private final CropSettings settings;
   private final SchedulerAdapter scheduler;
   private final Map<CropPosition, Cached<CropEnvironment>> environments = new ConcurrentHashMap<>();
   private final Map<CropPosition, Cached<Boolean>> refuges = new ConcurrentHashMap<>();

   GreenhouseDetector(CropSettings settings, SchedulerAdapter scheduler) {
      this.settings = settings;
      this.scheduler = scheduler;
   }

   CropEnvironment environment(Block crop) {
      CropPosition key = CropPosition.of(crop);
      long now = System.nanoTime();
      Cached<CropEnvironment> cached = this.environments.get(key);
      if (cached != null && cached.expires() > now) {
         return (CropEnvironment)cached.value();
      } else {
         CropEnvironment result;
         if (this.isGreenhouse(crop)) {
            result = CropEnvironment.GREENHOUSE;
         } else {
            World world = crop.getWorld();
            int highest = world.getHighestBlockYAt(crop.getX(), crop.getZ());
            if (highest <= crop.getY()) {
               result = CropEnvironment.OUTDOOR;
            } else {
               Material roof = world.getBlockAt(crop.getX(), highest, crop.getZ()).getType();
               result = !Tag.LEAVES.isTagged(roof) && !Tag.LOGS.isTagged(roof) ? CropEnvironment.UNDERGROUND : CropEnvironment.OUTDOOR;
            }
         }

         boundedPut(this.environments, key, new Cached<>(result, now + 5000000000L));
         return result;
      }
   }

   boolean isGreenhouse(Block crop, FarmingSettings.Plant species) {
      if (species.kind() != FarmingSettings.Kind.VINE && species.kind() != FarmingSettings.Kind.TREE_FRUIT) {
         return this.isGreenhouse(crop);
      } else {
         Block support = crop.getRelative(BlockFace.UP);
         if (!FarmingWildCrop.trellis(support.getType())) {
            return this.isGreenhouse(crop);
         } else {
            for(int i = 0; i < 12 && support.getY() + 1 < crop.getWorld().getMaxHeight(); ++i) {
               Block next = support.getRelative(BlockFace.UP);
               if (!next.getType().name().endsWith("_LEAVES")) {
                  break;
               }

               support = next;
            }

            return this.isGreenhouse(support);
         }
      }
   }

   boolean isGreenhouse(Block crop) {
      CropSettings.Greenhouse greenhouse = this.settings.greenhouse();
      if (!greenhouse.enabled()) {
         return false;
      } else {
         int minimumRoofY = crop.getY() + greenhouse.roofClearance() + 1;
         if (minimumRoofY >= crop.getWorld().getMaxHeight()) {
            return false;
         } else {
            for(int y = crop.getY() + 1; y < minimumRoofY; ++y) {
               Material between = crop.getWorld().getBlockAt(crop.getX(), y, crop.getZ()).getType();
               if (!air(between)) {
                  return false;
               }
            }

            int highest = crop.getWorld().getHighestBlockYAt(crop.getX(), crop.getZ());

            for(int y = minimumRoofY; y <= highest; ++y) {
               Material material = crop.getWorld().getBlockAt(crop.getX(), y, crop.getZ()).getType();
               if (greenhouse.glass().contains(material)) {
                  return true;
               }

               if (!air(material)) {
                  return false;
               }
            }

            return false;
         }
      }
   }

   private static boolean air(Material material) {
      return material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR;
   }

   boolean seesSky(Block crop) {
      return crop.getWorld().getHighestBlockYAt(crop.getX(), crop.getZ()) <= crop.getY();
   }

   boolean hasPestRefuge(Block crop) {
      CropPosition key = new CropPosition(crop.getWorld().getUID(), crop.getX() >> 2, crop.getY() >> 2, crop.getZ() >> 2);
      long now = System.nanoTime();
      Cached<Boolean> cached = this.refuges.get(key);
      if (cached != null && cached.expires() > now) {
         return (Boolean)cached.value();
      } else {
         int radius = this.settings.pests().radius();
         int minX = crop.getX() - radius;
         int maxX = crop.getX() + radius;
         int minZ = crop.getZ() - radius;
         int maxZ = crop.getZ() + radius;
         if (this.scheduler.isFolia()) {
            minX = Math.max(minX, crop.getChunk().getX() << 4);
            maxX = Math.min(maxX, (crop.getChunk().getX() << 4) + 15);
            minZ = Math.max(minZ, crop.getChunk().getZ() << 4);
            maxZ = Math.min(maxZ, (crop.getChunk().getZ() << 4) + 15);
         }

         int minY = Math.max(crop.getWorld().getMinHeight(), crop.getY() - 2);
         int maxY = Math.min(crop.getWorld().getMaxHeight() - 1, crop.getY() + 3);

         for(int x = minX; x <= maxX; ++x) {
            for(int z = minZ; z <= maxZ; ++z) {
               for(int y = minY; y <= maxY; ++y) {
                  if (this.scheduler.isFolia() || crop.getWorld().isChunkLoaded(x >> 4, z >> 4)) {
                     Material material = crop.getWorld().getBlockAt(x, y, z).getType();
                     if (Tag.FLOWERS.isTagged(material) || Tag.LEAVES.isTagged(material) || Tag.LOGS.isTagged(material)) {
                        boundedPut(this.refuges, key, new Cached<>(true, now + 15000000000L));
                        return true;
                     }
                  }
               }
            }
         }

         boundedPut(this.refuges, key, new Cached<>(false, now + 15000000000L));
         return false;
      }
   }

   private static <T> void boundedPut(Map<CropPosition, Cached<T>> cache, CropPosition key, Cached<T> value) {
      if (cache.size() >= 8192) {
         cache.clear();
      }

      cache.put(key, value);
   }

   private static record Cached<T>(T value, long expires) {
   }
}
