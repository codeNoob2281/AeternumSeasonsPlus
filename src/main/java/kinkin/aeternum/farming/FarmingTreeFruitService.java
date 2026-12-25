package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.CalendarSnapshot;
import kinkin.aeternum.farming.adapter.LandAccessAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import kinkin.aeternum.farming.adapter.BiomeAdapter;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.Event.Result;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

final class FarmingTreeFruitService implements Listener {
   private static final String MARKER = "natural_tree_";
   private final FarmingYield yields;
   private final Plugin plugin;
   private final SchedulerAdapter scheduler;
   private final FarmingSettings settings;
   private final PluginSettingsAdapter worlds;
   private final CalendarAdapter calendar;
   private final FarmingChunkStore store;
   private final BiomeAdapter biomes;
   private final FarmingItemRegistry items;
   private final LangAdapter lang;
   private final Consumer<Block> track;
   final FarmingDisplays displays;
   private final Map explosions = Collections.synchronizedMap(new WeakHashMap());
   private volatile boolean running;
   private FarmingSaplings saplings;

   void saplings(FarmingSaplings saplings) {
      this.saplings = saplings;
   }

   FarmingTreeFruitService(FarmingYield yields, Plugin plugin, SchedulerAdapter scheduler, FarmingSettings settings, PluginSettingsAdapter worlds, CalendarAdapter calendar, FarmingChunkStore store, BiomeAdapter biomes, FarmingItemRegistry items, LangAdapter lang, Consumer<Block> track) {
      this.yields = yields;
      this.plugin = plugin;
      this.scheduler = scheduler;
      this.settings = settings;
      this.worlds = worlds;
      this.calendar = calendar;
      this.store = store;
      this.biomes = biomes;
      this.items = items;
      this.lang = lang;
      this.track = track;
      this.displays = new FarmingDisplays(plugin, scheduler, settings, items, lang);
   }

   void start() {
      this.running = true;

      for(World world : this.plugin.getServer().getWorlds()) {
         for(Chunk chunk : world.getLoadedChunks()) {
            this.scheduler.region(world, chunk.getX(), chunk.getZ(), () -> this.load(chunk));
         }
      }

   }

   void stop() {
      this.running = false;
      this.displays.stop();
   }

   void load(Chunk chunk) {
      if (this.running && chunk.isLoaded()) {
         try {
            FarmingChunkData data = this.store.find(chunk);
            if (data == null || data.plants().isEmpty()) {
               return;
            }

            this.displays.clean(chunk);
            this.displays.sync(chunk, data);

            for(Map.Entry entry : data.plants().entrySet()) {
               FarmingSettings.Plant species = (FarmingSettings.Plant)this.settings.plants().get(((FarmingChunkData.Plant)entry.getValue()).species());
               if (species != null && species.kind() == FarmingSettings.Kind.TREE_FRUIT) {
                  FarmingChunkData.Position p = (FarmingChunkData.Position)entry.getKey();
                  Block target = chunk.getBlock(p.x(), p.y(), p.z());
                  this.refresh(target, (FarmingChunkData.Plant)entry.getValue(), species);
               }
            }
         } catch (RuntimeException | IOException error) {
            this.warn(error);
         }

      }
   }

   void unload(Chunk chunk) {
      this.displays.unload(chunk);
   }

   static Material leaves(FarmingSettings.Plant species) {
      Material var10000;
      switch (species.id()) {
         case "apple" -> var10000 = Material.OAK_LEAVES;
         case "banana" -> var10000 = Material.JUNGLE_LEAVES;
         default -> var10000 = null;
      }

      return var10000;
   }

   static boolean valid(Block target, FarmingSettings.Plant species) {
      Material leaves = leaves(species);
      return leaves != null && target.getType() == Material.AIR && target.getRelative(BlockFace.UP).getType() == leaves;
   }

   void refresh(Block target, FarmingChunkData.Plant plant, FarmingSettings.Plant species) {
      if (this.running && species.enabled() && !plant.sapling() && valid(target, species)) {
         if (plant.stage() != species.stages() && (!this.items.models() || this.settings.visuals().viewersOnly() && target.getChunk().getPlayersSeeingChunk().isEmpty())) {
            this.removeVisual(target);
         } else {
            this.displays.show(target, plant, species);
         }

      } else {
         this.removeVisual(target);
      }
   }

   private void removeVisual(Block target) {
      this.displays.remove(target);
   }

   boolean populate(Chunk chunk) {
      World world = chunk.getWorld();
      if (this.running && this.settings.naturalEnabled() && this.worlds.allows(world.getName()) && this.settings.allowsWorld(world.getName()) && chunk.getInhabitedTime() <= (long)this.settings.maxInhabitedTicks()) {
         try {
            FarmingChunkData existing = this.store.find(chunk);
            CalendarSnapshot date = (CalendarSnapshot)this.calendar.snapshot(world).orElse(null);
            if (date == null) {
               return false;
            } else {
               List<FarmingSettings.Plant> candidates = this.settings.plants().values().stream().filter((p) -> p.enabled() && p.kind() == FarmingSettings.Kind.TREE_FRUIT && leaves(p) != null && p.naturalChance() > (double)0.0F && p.maxPerChunk() > 0).sorted(Comparator.comparing(FarmingSettings.Plant::id)).toList();
               List<FarmingSettings.Plant> pending = candidates.stream().filter((p) -> existing == null || !existing.generatedSpecies().contains("natural_tree_" + p.id())).toList();
               if (pending.isEmpty()) {
                  return false;
               } else {
                  List<FarmingSettings.Plant> seasonal = pending.stream().filter((p) -> p.seasons().contains(date.season())).toList();
                  boolean retry = seasonal.size() < pending.size();
                  if (seasonal.isEmpty()) {
                     return retry;
                  } else {
                     FarmingChunkData data = this.store.load(chunk);

                     for(FarmingSettings.Plant species : seasonal) {
                        data.markGenerated("natural_tree_" + species.id());
                     }

                     this.store.dirty(chunk);
                     this.store.flush(chunk);
                     Map<String, Long> counts = new HashMap();
                     data.plants().values().forEach((p) -> counts.merge(p.species(), 1L, Long::sum));
                     Random random = new Random(world.getSeed() ^ (long)chunk.getX() * 341873128712L ^ (long)chunk.getZ() * 132897987541L ^ 77130992546892L);

                     for(int n = 0; n < this.settings.attemptsPerChunk(); ++n) {
                        FarmingSettings.Plant species = (FarmingSettings.Plant)seasonal.get(random.nextInt(seasonal.size()));
                        if (!(random.nextDouble() >= species.naturalChance()) && (Long)counts.getOrDefault(species.id(), 0L) < (long)species.maxPerChunk()) {
                           int x = (chunk.getX() << 4) + 2 + random.nextInt(12);
                           int z = (chunk.getZ() << 4) + 2 + random.nextInt(12);
                           int top = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING);
                           Block leaf = null;
                           Block target = null;

                           for(int y = top; y >= Math.max(world.getMinHeight() + 1, top - 6); --y) {
                              if (y - 1 >= -2048 && y - 1 <= 2047) {
                                 Block candidate = world.getBlockAt(x, y, z);
                                 Block below = candidate.getRelative(BlockFace.DOWN);
                                 if (valid(below, species)) {
                                    BlockData var23 = candidate.getBlockData();
                                    if (var23 instanceof Leaves) {
                                       Leaves leaves = (Leaves)var23;
                                       if (!leaves.isPersistent()) {
                                          leaf = candidate;
                                          target = below;
                                          break;
                                       }
                                    }
                                 }
                              }
                           }

                           if (leaf != null && species.biomes().contains(this.biomes.originalBiomeKey(leaf))) {
                              FarmingChunkData.Position pos = this.position(target);
                              if (data.get(pos) == null) {
                                 int stage = random.nextInt(species.stages() + (species.fruitSeasons().contains(date.season()) ? 1 : 0));
                                 FarmingChunkData.Plant plant = new FarmingChunkData.Plant(species.id(), stage, 0L, true);
                                 data.put(pos, plant);

                                 try {
                                    this.store.dirty(chunk);
                                    this.store.flush(chunk);
                                 } catch (RuntimeException | IOException error) {
                                    data.remove(pos);
                                    throw error;
                                 }

                                 this.track.accept(target);
                                 this.refresh(target, plant, species);
                                 counts.merge(species.id(), 1L, Long::sum);
                              }
                           }
                        }
                     }

                     return retry;
                  }
               }
            }
         } catch (RuntimeException | IOException error) {
            this.warn(error);
            return false;
         }
      } else {
         return false;
      }
   }

   void grow(Block target, FarmingChunkData data, FarmingChunkData.Position pos, FarmingChunkData.Plant plant, FarmingSettings.Plant species, CalendarSnapshot date, boolean inside) throws IOException {
      if (this.running) {
         if (plant.sapling()) {
            if (this.saplings != null) {
               this.saplings.reconcile(target, data, species);
            }

         } else if (!valid(target, species)) {
            data.remove(pos);

            try {
               this.store.dirty(target.getChunk());
               this.store.flush(target.getChunk());
            } catch (RuntimeException | IOException error) {
               data.put(pos, plant);
               throw error;
            }

            this.removeVisual(target);
         } else if (plant.stage() >= species.stages()) {
            this.refresh(target, plant, species);
         } else {
            FarmingGrowthClock.State next = FarmingGrowthClock.advance(plant, species, this.settings.intervalTicks(), date.season(), inside, target.getLightLevel() >= species.minimumLight());
            if (next.stage() != plant.stage() || next.progressTicks() != plant.progressTicks()) {
               FarmingChunkData.Plant updated = new FarmingChunkData.Plant(plant.species(), next.stage(), next.progressTicks(), plant.natural());
               data.put(pos, updated);
               this.store.dirty(target.getChunk());
               if (next.stage() != plant.stage()) {
                  this.refresh(target, updated, species);
               }

            }
         }
      }
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void harvest(PlayerInteractEvent event) {
      if (!event.isCancelled() && event.useInteractedBlock() != Result.DENY && event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getHand() == EquipmentSlot.HAND && event.getClickedBlock() != null) {
         if (event.getItem() == null || event.getItem().getType() != Material.BONE_MEAL) {
            Block target = event.getClickedBlock().getRelative(BlockFace.DOWN);

            try {
               FarmingChunkData data = this.store.find(target.getChunk());
               if (data == null) {
                  return;
               }

               FarmingChunkData.Position pos = this.position(target);
               FarmingChunkData.Plant plant = data.get(pos);
               FarmingSettings.Plant species = plant == null ? null : (FarmingSettings.Plant)this.settings.plants().get(plant.species());
               if (species == null || !species.enabled() || species.kind() != FarmingSettings.Kind.TREE_FRUIT || !species.reusable() || !valid(target, species)) {
                  return;
               }

               if (plant.stage() != species.stages() && (!species.early(plant.stage()) || event.getItem() != null && !event.getItem().getType().isAir())) {
                  return;
               }

               if (!LandAccessAdapter.of(this.plugin).allows(target, event.getPlayer(), LandAccessAdapter.Change.BREAK)) {
                  event.setCancelled(true);
                  return;
               }

               FarmingHarvestPolicy.Result result = FarmingHarvestPolicy.harvest(this.yields.resolve(target, species, plant.stage()), plant.stage());
               List<ItemStack> stacks = this.stacks(result.drops());
               if (stacks.isEmpty()) {
                  return;
               }

               Block next = !plant.natural() && this.saplings != null ? this.saplings.nextFruit(target, data, species) : target;
               FarmingChunkData.Position destination = this.position(next);
               if (!FarmingPlantLifecycle.commit(data, pos, plant, result)) {
                  return;
               }

               try {
                  if (!destination.equals(pos)) {
                     data.put(destination, data.remove(pos));
                  }

                  this.store.dirty(target.getChunk());
                  this.store.flush(target.getChunk());
               } catch (RuntimeException | IOException error) {
                  data.remove(destination);
                  data.put(pos, plant);
                  throw error;
               }

               if (!destination.equals(pos)) {
                  this.removeVisual(target);
                  this.track.accept(next);
               }

               this.refresh(next, data.get(destination), species);
               event.setCancelled(true);
               this.drop(target, stacks);
            } catch (RuntimeException | IOException error) {
               this.warn(error);
            }

         }
      }
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void prepareBreak(BlockBreakEvent event) {
      try {
         if (this.treeBelow(event.getBlock()) != null) {
            event.setDropItems(false);
         }
      } catch (RuntimeException | IOException error) {
         event.setCancelled(true);
         this.warn(error);
      }

   }

   @EventHandler(
      priority = EventPriority.MONITOR,
      ignoreCancelled = true
   )
   public void breakLeaf(BlockBreakEvent event) {
      try {
         this.removeTree(event.getBlock(), true);
      } catch (RuntimeException | IOException error) {
         this.warn(error);
      }

   }

   @EventHandler(
      priority = EventPriority.MONITOR,
      ignoreCancelled = true
   )
   public void decay(LeavesDecayEvent event) {
      try {
         this.removeTree(event.getBlock(), false);
      } catch (RuntimeException | IOException error) {
         this.warn(error);
      }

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

   private void prepareExplosion(Event event, List blocks) {
      List<Block> leaves = new ArrayList();
      Iterator<Block> iterator = blocks.iterator();

      while(iterator.hasNext()) {
         Block block = (Block)iterator.next();
         if (!FarmingWorldMutationListener.owned(block)) {
            if (this.store.mayHaveData(block.getWorld().getUID(), block.getX() >> 4, block.getZ() >> 4)) {
               iterator.remove();
            }
         } else {
            try {
               if (this.treeBelow(block) != null) {
                  leaves.add(block);
               }
            } catch (RuntimeException | IOException error) {
               iterator.remove();
               this.warn(error);
            }
         }
      }

      if (!leaves.isEmpty()) {
         this.explosions.put(event, leaves);
      }

   }

   private void finishExplosion(Event event, List blocks, boolean cancelled) {
      List<Block> leaves = (List)this.explosions.remove(event);
      if (!cancelled && leaves != null) {
         for(Block leaf : leaves) {
            if (blocks.contains(leaf)) {
               try {
                  if (this.treeBelow(leaf) == null) {
                     blocks.remove(leaf);
                  } else {
                     this.removeTree(leaf, true);
                     blocks.remove(leaf);
                     leaf.setType(Material.AIR, false);
                  }
               } catch (RuntimeException | IOException error) {
                  blocks.remove(leaf);
                  this.warn(error);
               }
            }
         }

      }
   }

   private FarmingChunkData.Plant treeBelow(Block leaf) throws IOException {
      Block target = leaf.getRelative(BlockFace.DOWN);
      FarmingChunkData data = this.store.find(target.getChunk());
      if (data == null) {
         return null;
      } else {
         FarmingChunkData.Plant plant = data.get(this.position(target));
         FarmingSettings.Plant species = plant == null ? null : (FarmingSettings.Plant)this.settings.plants().get(plant.species());
         return species != null && species.kind() == FarmingSettings.Kind.TREE_FRUIT && valid(target, species) ? plant : null;
      }
   }

   private void removeTree(Block leaf, boolean drops) throws IOException {
      Block target = leaf.getRelative(BlockFace.DOWN);
      FarmingChunkData data = this.store.find(target.getChunk());
      if (data != null) {
         FarmingChunkData.Position pos = this.position(target);
         FarmingChunkData.Plant plant = data.get(pos);
         FarmingSettings.Plant species = plant == null ? null : (FarmingSettings.Plant)this.settings.plants().get(plant.species());
         if (species != null && species.kind() == FarmingSettings.Kind.TREE_FRUIT && valid(target, species)) {
            FarmingHarvestPolicy.Result plan = drops ? FarmingHarvestPolicy.breakPlant(this.yields.resolve(target, species, plant.stage()), plant.stage()) : new FarmingHarvestPolicy.Result(Map.of(), true, 0);
            List<ItemStack> result = this.stacks(plan.drops());
            if (FarmingPlantLifecycle.commit(data, pos, plant, plan)) {
               try {
                  this.store.dirty(target.getChunk());
                  this.store.flush(target.getChunk());
               } catch (RuntimeException | IOException error) {
                  data.put(pos, plant);
                  throw error;
               }

               this.removeVisual(target);
               if (drops) {
                  this.drop(target, result);
               }

            }
         }
      }
   }

   private List<ItemStack> stacks(Map<String, Integer> drops) {
      List<ItemStack> result = new ArrayList();

      int count;
      for(Map.Entry entry : drops.entrySet()) {
         for(int remaining = (Integer)entry.getValue(); remaining > 0; remaining -= count) {
            count = Math.min(this.items.maximumStack((String)entry.getKey()), remaining);
            result.add(this.items.create((String)entry.getKey(), count));
         }
      }

      return result;
   }

   private void drop(Block target, List<ItemStack> stacks) {
      Location location = target.getLocation().add((double)0.5F, (double)0.25F, (double)0.5F);

      for(ItemStack stack : stacks) {
         target.getWorld().dropItemNaturally(location, stack);
      }

   }

   private FarmingChunkData.Position position(Block block) {
      return new FarmingChunkData.Position(block.getX() & 15, block.getY(), block.getZ() & 15);
   }

   private void warn(Exception error) {
      this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
   }
}
