package kinkin.aeternum.farming;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import kinkin.aeternum.farming.adapter.LangAdapter;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByBlockEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.plugin.Plugin;

final class FarmingWorldMutationListener implements Listener {
   private static final boolean REGION_THREADED = regionThreaded();
   private static final Method OWNERSHIP = ownershipMethod();
   private final FarmingChunkStore store;
   private final Plugin plugin;
   private final LangAdapter lang;
   private final FarmingSettings settings;

   FarmingWorldMutationListener(Plugin plugin, FarmingChunkStore store, LangAdapter lang) {
      this(plugin, store, lang, (FarmingSettings)null);
   }

   FarmingWorldMutationListener(Plugin plugin, FarmingChunkStore store, LangAdapter lang, FarmingSettings settings) {
      this.plugin = plugin;
      this.store = store;
      this.lang = lang;
      this.settings = settings;
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void pistonExtend(BlockPistonExtendEvent event) {
      if (this.affected(event.getBlock().getRelative(event.getDirection())) || this.moved(event.getBlocks(), event.getDirection())) {
         event.setCancelled(true);
      }

   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void pistonRetract(BlockPistonRetractEvent event) {
      if (this.moved(event.getBlocks(), event.getDirection().getOppositeFace())) {
         event.setCancelled(true);
      }

   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void fluid(BlockFromToEvent event) {
      if (this.affected(event.getToBlock())) {
         event.setCancelled(true);
      }

   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void burn(BlockBurnEvent event) {
      if (this.affected(event.getBlock())) {
         event.setCancelled(true);
      }

   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void fade(BlockFadeEvent event) {
      if (this.affected(event.getBlock())) {
         event.setCancelled(true);
      }

   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void form(BlockFormEvent event) {
      if (this.affected(event.getBlock())) {
         event.setCancelled(true);
      }

   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void place(BlockPlaceEvent event) {
      if (this.affected(event.getBlockPlaced())) {
         event.setCancelled(true);
      }

   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void entityChange(EntityChangeBlockEvent event) {
      if (this.affected(event.getBlock())) {
         event.setCancelled(true);
      }

   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void contact(EntityDamageByBlockEvent event) {
      Block block = event.getDamager();
      if (block != null && event.getCause() == DamageCause.CONTACT && owned(block) && block.getType() == Material.SWEET_BERRY_BUSH) {
         try {
            FarmingChunkData data = this.store.find(block.getChunk());
            int y = block.getY();
            if (data == null || y < -2048 || y > 2047) {
               return;
            }

            FarmingChunkData.Plant plant = data.get(new FarmingChunkData.Position(block.getX() & 15, y, block.getZ() & 15));
            if (plant != null && plant.natural()) {
               event.setCancelled(true);
            }
         } catch (RuntimeException | IOException error) {
            this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(((Exception)error).getMessage()))));
         }

      }
   }

   private boolean moved(List<Block> blocks, BlockFace direction) {
      for(Block block : blocks) {
         if (this.affected(block) || this.affected(block.getRelative(direction))) {
            return true;
         }
      }

      return false;
   }

   private boolean affected(Block block) {
      if (!owned(block)) {
         return this.store.mayHaveData(block.getWorld().getUID(), block.getX() >> 4, block.getZ() >> 4);
      } else {
         try {
            FarmingChunkData data = this.store.find(block.getChunk());
            if (data == null) {
               return false;
            } else {
               int y = block.getY();
               int x = block.getX() & 15;
               int z = block.getZ() & 15;
               if ((y < -2048 || y > 2047 || data.get(new FarmingChunkData.Position(x, y, z)) == null) && (y < -2049 || y >= 2047 || data.get(new FarmingChunkData.Position(x, y + 1, z)) == null)) {
                  if (this.settings != null && y > -2048 && y <= 2048) {
                     FarmingChunkData.Plant below = data.get(new FarmingChunkData.Position(x, y - 1, z));
                     FarmingSettings.Plant species = below == null ? null : (FarmingSettings.Plant)this.settings.plants().get(below.species());
                     return species != null && (species.kind() == FarmingSettings.Kind.TREE_FRUIT || species.kind() == FarmingSettings.Kind.VINE);
                  } else {
                     return false;
                  }
               } else {
                  return true;
               }
            }
         } catch (RuntimeException | IOException error) {
            this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(((Exception)error).getMessage()))));
            return true;
         }
      }
   }

   private static boolean regionThreaded() {
      try {
         Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
         return true;
      } catch (ClassNotFoundException var1) {
         return false;
      }
   }

   private static Method ownershipMethod() {
      if (!REGION_THREADED) {
         return null;
      } else {
         try {
            return Bukkit.class.getMethod("isOwnedByCurrentRegion", World.class, Integer.TYPE, Integer.TYPE);
         } catch (ReflectiveOperationException var1) {
            return null;
         }
      }
   }

   static boolean owned(Block block) {
      if (!REGION_THREADED) {
         return true;
      } else if (OWNERSHIP == null) {
         return false;
      } else {
         try {
            return (Boolean)OWNERSHIP.invoke((Object)null, block.getWorld(), block.getX() >> 4, block.getZ() >> 4);
         } catch (RuntimeException | ReflectiveOperationException var2) {
            return false;
         }
      }
   }
}
