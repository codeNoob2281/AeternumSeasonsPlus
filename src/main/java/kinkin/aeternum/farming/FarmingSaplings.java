package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.CalendarSnapshot;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.plugin.Plugin;

final class FarmingSaplings implements Listener {
   private final Plugin plugin;
   private final SchedulerAdapter scheduler;
   private final FarmingSettings settings;
   private final PluginSettingsAdapter worlds;
   private final CalendarAdapter calendar;
   private final FarmingChunkStore store;
   private final GreenhouseDetector greenhouse;
   private final Consumer<Block> track;
   private final LangAdapter lang;
   private volatile boolean running = true;
   private static final List<BlockFace> SIDES;

   FarmingSaplings(Plugin plugin, SchedulerAdapter scheduler, FarmingSettings settings, PluginSettingsAdapter worlds, CalendarAdapter calendar, FarmingChunkStore store, GreenhouseDetector greenhouse, Consumer<Block> track, LangAdapter lang) {
      this.plugin = plugin;
      this.scheduler = scheduler;
      this.settings = settings;
      this.worlds = worlds;
      this.calendar = calendar;
      this.store = store;
      this.greenhouse = greenhouse;
      this.track = track;
      this.lang = lang;
   }

   void stop() {
      this.running = false;
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void grow(StructureGrowEvent event) {
      if (this.running && !event.isCancelled()) {
         Block root = event.getLocation().getBlock();

         try {
            FarmingChunkData data = this.store.find(root.getChunk());
            FarmingChunkData.Plant plant = data == null ? null : data.get(position(root));

            for(BlockState state : event.getBlocks()) {
               Block block = state.getBlock();
               if (!root.equals(block)) {
                  if (!FarmingWorldMutationListener.owned(block) || !block.getWorld().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)) {
                     event.setCancelled(true);
                     return;
                  }

                  FarmingChunkData other = this.store.find(block.getChunk());
                  if (other != null && other.get(position(block)) != null) {
                     event.setCancelled(true);
                     return;
                  }
               }
            }

            if (plant == null) {
               return;
            }

            FarmingSettings.Plant species = (FarmingSettings.Plant)this.settings.plants().get(plant.species());
            World world = root.getWorld();
            CalendarSnapshot date = (CalendarSnapshot)this.calendar.snapshot(world).orElse(null);
            if (!plant.sapling() || species == null || !species.enabled() || date == null || !this.worlds.allows(world.getName()) || !this.settings.allowsWorld(world.getName()) || !species.seasons().contains(date.season()) && !this.greenhouse.isGreenhouse(root)) {
               event.setCancelled(true);
               return;
            }

            int cx = root.getX() >> 4;
            int cz = root.getZ() >> 4;
            HashSet<FarmingChunkData.Position> canopy = new HashSet();

            for(BlockState state : event.getBlocks()) {
               if (state.getType() == FarmingTreeFruitService.leaves(species) && state.getX() >> 4 == cx && state.getZ() >> 4 == cz) {
                  canopy.add(position(state.getBlock()));
               }
            }

            this.scheduler.regionLater(world, cx, cz, () -> {
               if (this.running && !event.isCancelled() && world.isChunkLoaded(cx, cz)) {
                  try {
                     FarmingChunkData current = this.store.find(root.getChunk());
                     if (current != null && plant.equals(current.get(position(root)))) {
                        this.reconcile(root, current, species, canopy);
                     }
                  } catch (RuntimeException | IOException error) {
                     this.warn(error);
                  }

               }
            }, 1L);
         } catch (RuntimeException | IOException error) {
            event.setCancelled(true);
            this.warn(error);
         }

      }
   }

   void reconcile(Block root, FarmingChunkData data, FarmingSettings.Plant species) throws IOException {
      this.reconcile(root, data, species, (Set)null);
   }

   private void reconcile(Block root, FarmingChunkData data, FarmingSettings.Plant species, Set canopy) throws IOException {
      FarmingChunkData.Position pos = position(root);
      FarmingChunkData.Plant plant = data.get(pos);
      if (this.running && plant != null && plant.sapling() && !FarmingPlantListener.isCarrier(root.getType(), species.seed())) {
         Material log = species.seed().equals("banana_sapling") ? Material.JUNGLE_LOG : Material.OAK_LOG;
         ArrayList<Block> targets = new ArrayList();
         if (root.getType() == log) {
            int top;
            for(top = root.getY(); top + 1 < root.getWorld().getMaxHeight() && top < root.getY() + 32 && root.getRelative(0, top + 1 - root.getY(), 0).getType() == log; ++top) {
            }

            ThreadLocalRandom random = ThreadLocalRandom.current();
            int count = this.settings.fruitsPerTree(species.id(), random);
            ArrayList<Block> candidates = new ArrayList();
            Chunk chunk = root.getChunk();
            int low = Math.max(root.getY() + 1, top - 5);
            int high = Math.min(top + 2, root.getWorld().getMaxHeight() - 1);

            for(int x = Math.max(0, pos.x() - 2); x <= Math.min(15, pos.x() + 2); ++x) {
               for(int z = Math.max(0, pos.z() - 2); z <= Math.min(15, pos.z() + 2); ++z) {
                  if (x != pos.x() || z != pos.z()) {
                     for(int y = low; y <= high; ++y) {
                        if (canopy == null || canopy.contains(new FarmingChunkData.Position(x, y, z))) {
                           Block below = chunk.getBlock(x, y - 1, z);
                           if (available(below, data, species)) {
                              candidates.add(below);
                              break;
                           }
                        }
                     }
                  }
               }
            }

            Collections.shuffle(candidates, random);
            targets.addAll(candidates.subList(0, Math.min(count, candidates.size())));
         }

         data.remove(pos);

         try {
            for(Block target : targets) {
               data.put(position(target), new FarmingChunkData.Plant(species.id(), 0, 0L, false));
            }

            this.store.dirty(root.getChunk());
            this.store.flush(root.getChunk());
         } catch (RuntimeException | IOException error) {
            for(Block target : targets) {
               data.remove(position(target));
            }

            data.put(pos, plant);
            throw error;
         }

         targets.forEach(this.track);
      }
   }

   private static boolean available(Block below, FarmingChunkData data, FarmingSettings.Plant species) {
      boolean var10000;
      if (data.get(position(below)) == null && FarmingTreeFruitService.valid(below, species)) {
         BlockData var4 = below.getRelative(BlockFace.UP).getBlockData();
         if (var4 instanceof Leaves) {
            Leaves leaf = (Leaves)var4;
            if (!leaf.isPersistent()) {
               var10000 = true;
               return var10000;
            }
         }
      }

      var10000 = false;
      return var10000;
   }

   Block nextFruit(Block old, FarmingChunkData data, FarmingSettings.Plant species) {
      FarmingChunkData.Position start = position(old);
      Chunk chunk = old.getChunk();
      FarmingChunkData.Position trunk = trunkNear(old, species);
      int cx = trunk == null ? start.x() : trunk.x();
      int cz = trunk == null ? start.z() : trunk.z();
      ArrayList<Block> opposite = new ArrayList();
      ArrayList<Block> other = new ArrayList();
      HashSet<FarmingChunkData.Position> seen = new HashSet();
      seen.add(start);
      ArrayDeque<FarmingChunkData.Position> queue = new ArrayDeque();
      queue.add(start);
      boolean protectedCrop = this.greenhouse.isGreenhouse(old, species);

      while(!queue.isEmpty()) {
         FarmingChunkData.Position current = (FarmingChunkData.Position)queue.removeFirst();

         for(BlockFace face : SIDES) {
            int x = current.x() + face.getModX();
            int z = current.z() + face.getModZ();
            int y = current.y() + face.getModY();
            if (x >= 0 && x <= 15 && z >= 0 && z <= 15 && Math.abs(x - cx) <= 2 && Math.abs(z - cz) <= 2 && Math.abs(y - start.y()) <= 1 && y >= old.getWorld().getMinHeight() && y + 1 < old.getWorld().getMaxHeight()) {
               FarmingChunkData.Position pos = new FarmingChunkData.Position(x, y, z);
               if (seen.add(pos)) {
                  Block leaf = chunk.getBlock(x, y + 1, z);
                  if (leaf.getType() == FarmingTreeFruitService.leaves(species)) {
                     BlockData var23 = leaf.getBlockData();
                     if (var23 instanceof Leaves) {
                        Leaves leaves = (Leaves)var23;
                        if (!leaves.isPersistent()) {
                           queue.add(pos);
                           Block target = chunk.getBlock(x, y, z);
                           if (data.get(pos) == null && target.getType() == Material.AIR) {
                              if ((x - cx) * (start.x() - cx) + (z - cz) * (start.z() - cz) < 0) {
                                 opposite.add(target);
                              } else {
                                 other.add(target);
                              }
                           }
                        }
                     }
                  }
               }
            }
         }
      }

      for(ArrayList<Block> candidates : List.of(opposite, other)) {
         Collections.shuffle(candidates, ThreadLocalRandom.current());

         for(Block target : candidates) {
            if (this.greenhouse.isGreenhouse(target, species) == protectedCrop) {
               return target;
            }
         }
      }

      return old;
   }

   private static FarmingChunkData.Position trunkNear(Block old, FarmingSettings.Plant species) {
      FarmingChunkData.Position start = position(old);
      Chunk chunk = old.getChunk();
      Material log = species.id().equals("banana") ? Material.JUNGLE_LOG : Material.OAK_LOG;
      FarmingChunkData.Position nearest = null;
      int best = Integer.MAX_VALUE;

      for(int x = Math.max(0, start.x() - 2); x <= Math.min(15, start.x() + 2); ++x) {
         for(int z = Math.max(0, start.z() - 2); z <= Math.min(15, start.z() + 2); ++z) {
            int dx = x - start.x();
            int dz = z - start.z();
            int distance = dx * dx + dz * dz;
            if (distance < best && chunk.getBlock(x, start.y(), z).getType() == log) {
               best = distance;
               nearest = new FarmingChunkData.Position(x, start.y(), z);
            }
         }
      }

      return nearest;
   }

   private static FarmingChunkData.Position position(Block b) {
      return new FarmingChunkData.Position(b.getX() & 15, b.getY(), b.getZ() & 15);
   }

   private void warn(Exception error) {
      this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
   }

   static {
      SIDES = List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.WEST, BlockFace.EAST, BlockFace.UP, BlockFace.DOWN);
   }
}
