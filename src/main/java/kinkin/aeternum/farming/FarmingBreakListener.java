package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import kinkin.aeternum.farming.adapter.LangAdapter;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

final class FarmingBreakListener implements Listener {
   private final FarmingYield yields;
   private final Plugin plugin;
   private final FarmingSettings settings;
   private final FarmingChunkStore store;
   private final FarmingItemRegistry items;
   private final LangAdapter lang;
   private final Map explosions = Collections.synchronizedMap(new WeakHashMap());

   FarmingBreakListener(FarmingYield yields, Plugin plugin, FarmingSettings settings, FarmingChunkStore store, FarmingItemRegistry items, LangAdapter lang) {
      this.yields = yields;
      this.plugin = plugin;
      this.settings = settings;
      this.store = store;
      this.items = items;
      this.lang = lang;
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void prepareBreak(BlockBreakEvent event) {
      LangAdapter.withViewer(event.getPlayer(), () -> this.prepareBreak0(event));
    }

    private void prepareBreak0(BlockBreakEvent event) {
      if (!event.isCancelled()) {
         try {
            FarmingChunkData data = this.store.find(event.getBlock().getChunk());
            if (data == null) {
               return;
            }

            FarmingChunkData.Plant plant = data.get(this.position(event.getBlock()));
            FarmingChunkData.Plant above = data.get(this.position(event.getBlock().getRelative(BlockFace.UP)));
            if (this.isTree(plant) || this.staleCarrier(event.getBlock(), plant)) {
               plant = null;
            }

            if (this.isVine(above) || this.isTree(above) || this.staleCarrier(event.getBlock().getRelative(BlockFace.UP), above)) {
               above = null;
            }

            if (plant != null && !this.settings.plants().containsKey(plant.species()) || above != null && !this.settings.plants().containsKey(above.species())) {
               event.setCancelled(true);
               return;
            }

            if (plant != null) {
               FarmingHarvestPolicy.checkStage(((FarmingSettings.Plant)this.settings.plants().get(plant.species())).harvestPolicy(0), plant.stage());
            }

            if (above != null) {
               FarmingHarvestPolicy.checkStage(((FarmingSettings.Plant)this.settings.plants().get(above.species())).harvestPolicy(0), above.stage());
            }

            FarmingChunkData.Plant vine = this.vineBelow(data, event.getBlock());
            if (vine != null) {
               FarmingHarvestPolicy.checkStage(((FarmingSettings.Plant)this.settings.plants().get(vine.species())).harvestPolicy(0), vine.stage());
            }

            if (plant != null) {
               event.setDropItems(false);
            }
         } catch (IllegalArgumentException | IOException error) {
            event.setCancelled(true);
            this.warn(error);
         }

      }
   }

   @EventHandler(
      priority = EventPriority.MONITOR,
      ignoreCancelled = true
   )
   public void commitBreak(BlockBreakEvent event) {
      LangAdapter.withViewer(event.getPlayer(), () -> this.commitBreak0(event));
    }

    private void commitBreak0(BlockBreakEvent event) {
      if (!event.isCancelled()) {
         Block block = event.getBlock();

         try {
            FarmingChunkData data = this.store.find(block.getChunk());
            if (data == null) {
               return;
            }

            this.dropPlant(data, block, false);
            Block upper = block.getRelative(BlockFace.UP);
            if (!this.isVine(data.get(this.position(upper)))) {
               this.dropPlant(data, upper, true);
            }

            if (this.vineBelow(data, block) != null) {
               this.dropPlant(data, block.getRelative(BlockFace.DOWN), true);
            }
         } catch (IOException error) {
            this.warn(error);
         }

      }
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void prepareEntityExplosion(EntityExplodeEvent event) {
      this.prepareExplosion(event, event.blockList());
   }

   @EventHandler(
      priority = EventPriority.MONITOR
   )
   public void finishEntityExplosion(EntityExplodeEvent event) {
      this.finishExplosion(event, event.blockList(), event.isCancelled());
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void prepareBlockExplosion(BlockExplodeEvent event) {
      this.prepareExplosion(event, event.blockList());
   }

   @EventHandler(
      priority = EventPriority.MONITOR
   )
   public void finishBlockExplosion(BlockExplodeEvent event) {
      this.finishExplosion(event, event.blockList(), event.isCancelled());
   }

   private void prepareExplosion(Event event, List blocks) {
      Map<Block, ExplosionCrop> crops = new LinkedHashMap();
      Iterator<Block> iterator = blocks.iterator();

      while(iterator.hasNext()) {
         Block block = (Block)iterator.next();
         if (!FarmingWorldMutationListener.owned(block)) {
            if (this.store.mayHaveData(block.getWorld().getUID(), block.getX() >> 4, block.getZ() >> 4)) {
               iterator.remove();
            }
         } else {
            try {
               FarmingChunkData data = this.store.find(block.getChunk());
               if (data != null) {
                  FarmingChunkData.Plant direct = data.get(this.position(block));
                  Block above = block.getRelative(BlockFace.UP);
                  FarmingChunkData.Plant supported = data.get(this.position(above));
                  if (this.isTree(direct)) {
                     direct = null;
                  }

                  if (this.isTree(supported) || this.isVine(supported)) {
                     supported = null;
                  }

                  FarmingChunkData.Plant vine = this.vineBelow(data, block);
                  if (vine != null) {
                     Block lower = block.getRelative(BlockFace.DOWN);
                     if (!this.validExplosionPlant(lower, vine)) {
                        iterator.remove();
                        continue;
                     }

                     ((ExplosionCrop)crops.computeIfAbsent(lower, (ignored) -> new ExplosionCrop())).supports.add(block);
                  }

                  if ((direct == null || this.validExplosionPlant(block, direct)) && (supported == null || this.validExplosionPlant(above, supported))) {
                     if (direct != null) {
                        ((ExplosionCrop)crops.computeIfAbsent(block, (ignored) -> new ExplosionCrop())).directlyAffected = true;
                     }

                     if (supported != null) {
                        ((ExplosionCrop)crops.computeIfAbsent(above, (ignored) -> new ExplosionCrop())).supports.add(block);
                     }
                  } else {
                     iterator.remove();
                  }
               }
            } catch (RuntimeException | IOException error) {
               iterator.remove();
               this.warn(error);
            }
         }
      }

      if (!crops.isEmpty()) {
         this.explosions.put(event, new ExplosionPlan(crops));
      }

   }

   private boolean validExplosionPlant(Block block, FarmingChunkData.Plant plant) {
      FarmingSettings.Plant species = (FarmingSettings.Plant)this.settings.plants().get(plant.species());
      if (species == null) {
         return false;
      } else {
         FarmingHarvestPolicy.checkStage(species.harvestPolicy(0), plant.stage());
         return plant.natural() ? FarmingWildCrop.valid(block, species) : FarmingPlantListener.isCarrier(block.getType(), species.seed());
      }
   }

   private void finishExplosion(Event event, List blocks, boolean cancelled) {
      ExplosionPlan plan = (ExplosionPlan)this.explosions.remove(event);
      if (!cancelled && plan != null) {
         for(Map.Entry entry : plan.crops().entrySet()) {
            Block crop = (Block)entry.getKey();
            ExplosionCrop cause = (ExplosionCrop)entry.getValue();
            boolean cropAffected = cause.directlyAffected && blocks.contains(crop);
            boolean supportAffected = !Collections.disjoint(blocks, cause.supports);
            if (cause.directlyAffected && !cropAffected) {
               blocks.removeAll(cause.supports);
            } else if (cropAffected || supportAffected) {
               try {
                  FarmingChunkData data = this.store.find(crop.getChunk());
                  FarmingChunkData.Plant plant = data == null ? null : data.get(this.position(crop));
                  if (plant != null && this.validExplosionPlant(crop, plant)) {
                     this.dropPlant(data, crop, true);
                     blocks.remove(crop);
                  } else {
                     blocks.remove(crop);
                     blocks.removeAll(cause.supports);
                  }
               } catch (RuntimeException | IOException error) {
                  blocks.remove(crop);
                  blocks.removeAll(cause.supports);
                  this.warn(error);
               }
            }
         }

      }
   }

   private void dropPlant(FarmingChunkData data, Block block, boolean removeCarrier) throws IOException {
      FarmingChunkData.Position pos = this.position(block);
      FarmingChunkData.Plant plant = data.get(pos);
      if (plant != null) {
         FarmingSettings.Plant species = (FarmingSettings.Plant)this.settings.plants().get(plant.species());
         if (species != null && !this.isTree(plant) && !this.staleCarrier(block, plant)) {
            FarmingHarvestPolicy.Result result = FarmingHarvestPolicy.breakPlant(this.yields.resolve(block, species, plant.stage()), plant.stage());
            List<ItemStack> drops = new ArrayList();

            int amount;
            for(Map.Entry entry : result.drops().entrySet()) {
               for(int remaining = (Integer)entry.getValue(); remaining > 0; remaining -= amount) {
                  amount = Math.min(this.items.maximumStack((String)entry.getKey()), remaining);
                  drops.add(this.items.create((String)entry.getKey(), amount));
               }
            }

            if (FarmingPlantLifecycle.commit(data, pos, plant, result)) {
               try {
                  this.store.dirty(block.getChunk());
                  this.store.flush(block.getChunk());
               } catch (RuntimeException | IOException failure) {
                  data.put(pos, plant);
                  if (failure instanceof IOException io) {
                     throw io;
                  }

                  throw (RuntimeException) failure;
               }

               if (removeCarrier) {
                  block.setType(Material.AIR, false);
               }

               Location location = block.getLocation().add((double)0.5F, (double)0.25F, (double)0.5F);

               for(ItemStack drop : drops) {
                  block.getWorld().dropItemNaturally(location, drop);
               }

            }
         }
      }
   }

   private FarmingChunkData.Position position(Block block) {
      return block.getY() >= -2048 && block.getY() <= 2047 ? new FarmingChunkData.Position(block.getX() & 15, block.getY(), block.getZ() & 15) : null;
   }

   @EventHandler(
      priority = EventPriority.MONITOR,
      ignoreCancelled = true
   )
   public void decay(LeavesDecayEvent event) {
      Block leaf = event.getBlock();

      try {
         FarmingChunkData data = this.store.find(leaf.getChunk());
         if (data != null && this.vineBelow(data, leaf) != null) {
            this.dropPlant(data, leaf.getRelative(BlockFace.DOWN), true);
         }
      } catch (RuntimeException | IOException error) {
         this.warn(error);
      }

   }

   private FarmingChunkData.Plant vineBelow(FarmingChunkData data, Block block) {
      if (block.getY() > -2048 && block.getY() <= 2048) {
         FarmingChunkData.Plant below = data.get(new FarmingChunkData.Position(block.getX() & 15, block.getY() - 1, block.getZ() & 15));
         return this.isVine(below) ? below : null;
      } else {
         return null;
      }
   }

   private boolean isVine(FarmingChunkData.Plant plant) {
      FarmingSettings.Plant species = plant == null ? null : (FarmingSettings.Plant)this.settings.plants().get(plant.species());
      return species != null && species.kind() == FarmingSettings.Kind.VINE;
   }

   private boolean staleCarrier(Block block, FarmingChunkData.Plant plant) {
      if (plant != null && !this.isTree(plant)) {
         FarmingSettings.Plant species = (FarmingSettings.Plant)this.settings.plants().get(plant.species());
         if (species == null) {
            return false;
         } else {
            return plant.natural() ? !FarmingWildCrop.valid(block, species) : !FarmingPlantListener.isCarrier(block.getType(), species.seed());
         }
      } else {
         return false;
      }
   }

   private boolean isTree(FarmingChunkData.Plant plant) {
      FarmingSettings.Plant species = plant == null ? null : (FarmingSettings.Plant)this.settings.plants().get(plant.species());
      return species != null && !plant.sapling() && species.kind() == FarmingSettings.Kind.TREE_FRUIT;
   }

   private void warn(Exception error) {
      this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
   }

   private static final class ExplosionCrop {
      boolean directlyAffected;
      final Set supports = new HashSet();
   }

   private static record ExplosionPlan(Map<Block, ExplosionCrop> crops) {
   }
}
