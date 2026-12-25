package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.CalendarSnapshot;
import kinkin.aeternum.farming.adapter.LandAccessAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import kinkin.aeternum.util.PlatformScheduler.TaskHandle;
import kinkin.aeternum.farming.adapter.BiomeAdapter;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.plugin.Plugin;

final class FarmingNaturalService {
   private static final String MARKER = "natural_ground_v1";
   private static final int MAX_PENDING_CHUNKS = 8192;
   private final Plugin plugin;
   private final SchedulerAdapter scheduler;
   private final FarmingSettings settings;
   private final PluginSettingsAdapter worlds;
   private final CalendarAdapter calendar;
   private final FarmingChunkStore store;
   private final BiomeAdapter biomes;
   private final LangAdapter lang;
   private final Consumer<Block> track;
   private final Queue queue = new ConcurrentLinkedQueue();
   private final Set queued = ConcurrentHashMap.newKeySet();
   private volatile boolean running;
   private TaskHandle task;
   private FarmingTreeFruitService trees;

   FarmingNaturalService(Plugin plugin, SchedulerAdapter scheduler, FarmingSettings settings, PluginSettingsAdapter worlds, CalendarAdapter calendar, FarmingChunkStore store, BiomeAdapter biomes, LangAdapter lang, Consumer<Block> track) {
      this.plugin = plugin;
      this.scheduler = scheduler;
      this.settings = settings;
      this.worlds = worlds;
      this.calendar = calendar;
      this.store = store;
      this.biomes = biomes;
      this.lang = lang;
      this.track = track;
   }

   void start() {
      if (this.settings.naturalEnabled()) {
         this.running = true;
         this.task = this.scheduler.repeatGlobal(this::tick, (long)this.settings.intervalTicks(), (long)this.settings.intervalTicks());

         for(World world : this.plugin.getServer().getWorlds()) {
            for(Chunk chunk : world.getLoadedChunks()) {
               this.enqueue(chunk);
            }
         }

      }
   }

   void trees(FarmingTreeFruitService trees) {
      this.trees = trees;
   }

   void stop() {
      this.running = false;
      if (this.task != null) {
         this.task.cancel();
      }

      this.queue.clear();
      this.queued.clear();
   }

   void enqueue(Chunk chunk) {
      if (this.running && this.queued.size() < 8192) {
         Key key = new Key(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ());
         if (this.queued.add(key)) {
            this.queue.offer(key);
         }

      }
   }

   private void tick() {
      for(int i = 0; i < this.settings.chunksPerInterval(); ++i) {
         Key key = (Key)this.queue.poll();
         if (key == null) {
            return;
         }

         World world = this.plugin.getServer().getWorld(key.world());
         if (world == null) {
            this.queued.remove(key);
         } else {
            try {
               this.scheduler.region(world, key.x(), key.z(), () -> {
                  boolean retry = false;

                  try {
                     if (this.running && world.isChunkLoaded(key.x(), key.z())) {
                        retry = this.populate(world.getChunkAt(key.x(), key.z()));
                     }
                  } finally {
                     if (retry && this.running) {
                        this.queue.offer(key);
                     } else {
                        this.queued.remove(key);
                     }

                  }

               });
            } catch (RuntimeException error) {
               this.queued.remove(key);
               this.warn(error);
            }
         }
      }

   }

   boolean populate(Chunk chunk) {
      boolean treeRetry = this.trees != null && this.trees.populate(chunk);
      return this.populateGround(chunk) || treeRetry;
   }

   private boolean populateGround(Chunk chunk) {
      World world = chunk.getWorld();
      if (this.settings.enabled() && this.settings.naturalEnabled() && this.worlds.allows(world.getName()) && this.settings.allowsWorld(world.getName()) && chunk.getInhabitedTime() <= (long)this.settings.maxInhabitedTicks()) {
         try {
            FarmingChunkData existing = this.store.find(chunk);
            if (existing != null && existing.generatedSpecies().contains("natural_ground_v1")) {
               return false;
            }
         } catch (RuntimeException | IOException error) {
            this.warn(error);
            return false;
         }

         CalendarSnapshot date = (CalendarSnapshot)this.calendar.snapshot(world).orElse(null);
         if (date == null) {
            return false;
         } else {
            List<FarmingSettings.Plant> available = this.settings.plants().values().stream().filter((p) -> p.enabled() && (FarmingWildCrop.supports(p) || p.kind() == FarmingSettings.Kind.VINE) && p.naturalChance() > (double)0.0F && p.maxPerChunk() > 0).sorted(Comparator.comparing(FarmingSettings.Plant::id)).toList();
            if (available.isEmpty()) {
               return false;
            } else {
               List<FarmingSettings.Plant> species = available.stream().filter((p) -> p.seasons().contains(date.season())).toList();
               if (species.isEmpty()) {
                  return true;
               } else {
                  try {
                     FarmingChunkData data = this.store.load(chunk);
                     if (data.generatedSpecies().contains("natural_ground_v1")) {
                        return false;
                     }

                     data.markGenerated("natural_ground_v1");
                     this.store.dirty(chunk);
                     this.store.flush(chunk);
                     Map<String, Long> counts = new HashMap();
                     data.plants().values().forEach((p) -> counts.merge(p.species(), 1L, Long::sum));
                     long seed = world.getSeed() ^ (long)chunk.getX() * 341873128712L ^ (long)chunk.getZ() * 132897987541L;
                     Random random = new Random(seed);

                     for(int attempt = 0; attempt < this.settings.attemptsPerChunk(); ++attempt) {
                        FarmingSettings.Plant plant = (FarmingSettings.Plant)species.get(random.nextInt(species.size()));
                        if (!(random.nextDouble() >= plant.naturalChance()) && (Long)counts.getOrDefault(plant.id(), 0L) < (long)plant.maxPerChunk()) {
                           int x = (chunk.getX() << 4) + 2 + random.nextInt(12);
                           int z = (chunk.getZ() << 4) + 2 + random.nextInt(12);
                           if (plant.kind() == FarmingSettings.Kind.VINE) {
                              int top = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING);

                              for(int h = top; h >= Math.max(world.getMinHeight() + 2, top - 7); --h) {
                                 Block leaf = world.getBlockAt(x, h, z);
                                 BlockData var19 = leaf.getBlockData();
                                 if (var19 instanceof Leaves) {
                                    Leaves leaves = (Leaves)var19;
                                    if (!leaves.isPersistent()) {
                                       Block vine = leaf.getRelative(BlockFace.DOWN);
                                       if (vine.getType() == Material.AIR && vine.getRelative(BlockFace.DOWN).getType() == Material.AIR && plant.biomes().contains(this.biomes.originalBiomeKey(leaf))) {
                                          int stage = random.nextInt(plant.stages() + (plant.fruitSeasons().contains(date.season()) ? 1 : 0));
                                          if (this.place(chunk, data, leaf, vine, plant, stage)) {
                                             counts.merge(plant.id(), 1L, Long::sum);
                                          }
                                          break;
                                       }
                                    }
                                 }
                              }
                           } else {
                              int y = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
                              if (y >= world.getMinHeight() && y + 1 < world.getMaxHeight() && y + 1 <= 2047) {
                                 Block soil = world.getBlockAt(x, y, z);
                                 Block target = world.getBlockAt(x, y + 1, z);
                                 if (soil.getType() == Material.GRASS_BLOCK && target.getType() == Material.AIR && target.getLightFromSky() >= 12 && plant.biomes().contains(this.biomes.originalBiomeKey(target)) && this.naturalNeighborhood(world, x, y, z) && (plant.kind() != FarmingSettings.Kind.WET_FARMLAND || FarmingPlantListener.hasWaterInChunk(target))) {
                                    int stage = random.nextInt(plant.stages() + (plant.fruitSeasons().contains(date.season()) ? 1 : 0));
                                    if (this.place(chunk, data, soil, target, plant, stage)) {
                                       counts.merge(plant.id(), 1L, Long::sum);
                                    }
                                 }
                              }
                           }
                        }
                     }
                  } catch (RuntimeException | IOException error) {
                     this.warn(error);
                  }

                  return false;
               }
            }
         }
      } else {
         return false;
      }
   }

   private boolean naturalNeighborhood(World world, int x, int y, int z) {
      for(int dx = -2; dx <= 2; ++dx) {
         for(int dz = -2; dz <= 2; ++dz) {
            Material ground = world.getBlockAt(x + dx, y, z + dz).getType();
            if (ground != Material.WATER) {
               if (!FarmingWildCrop.soil(ground)) {
                  return false;
               }

               Material above = world.getBlockAt(x + dx, y + 1, z + dz).getType();
               if (above != Material.AIR && above != Material.SHORT_GRASS && above != Material.TALL_GRASS && above != Material.FERN && above != Material.LARGE_FERN) {
                  return false;
               }
            }
         }
      }

      return true;
   }

   private boolean place(Chunk chunk, FarmingChunkData data, Block soil, Block target, FarmingSettings.Plant plant, int stage) throws IOException {
      FarmingChunkData.Position pos = new FarmingChunkData.Position(target.getX() & 15, target.getY(), target.getZ() & 15);
      if (data.get(pos) != null) {
         return false;
      } else {
         boolean vine = plant.kind() == FarmingSettings.Kind.VINE;
         Material carrier = vine ? Material.CAVE_VINES : Material.SWEET_BERRY_BUSH;
         BlockState proposed = target.getState();
         proposed.setType(carrier);
         BlockData var12 = proposed.getBlockData();
         if (var12 instanceof Ageable) {
            Ageable age = (Ageable)var12;
            int var20 = stage * age.getMaximumAge() / plant.stages();
            age.setAge(var20);
            proposed.setBlockData(age);
            if (!LandAccessAdapter.of(this.plugin).allows(target, LandAccessAdapter.Change.PLACE)) {
               return false;
            } else {
               BlockSpreadEvent event = new BlockSpreadEvent(target, soil, proposed);
               this.plugin.getServer().getPluginManager().callEvent(event);
               if (!event.isCancelled() && proposed.getType() == carrier) {
                  BlockData var15 = proposed.getBlockData();
                  if (var15 instanceof Ageable) {
                     Ageable accepted = (Ageable)var15;
                     if (accepted.getAge() == var20 && target.getType() == Material.AIR) {
                        if (vine) {
                           if (!FarmingWildCrop.trellis(soil.getType())) {
                              return false;
                           }
                        } else if (soil.getType() != Material.GRASS_BLOCK) {
                           return false;
                        }

                        if (data.get(pos) == null) {
                           data.put(pos, new FarmingChunkData.Plant(plant.id(), stage, 0L, true));

                           try {
                              this.store.dirty(chunk);
                              this.store.flush(chunk);
                           } catch (RuntimeException | IOException error) {
                              data.remove(pos);
                              throw error;
                           }

                           try {
                              target.setBlockData(accepted, false);
                           } catch (RuntimeException var18) {
                              data.remove(pos);
                              this.store.dirty(chunk);

                              try {
                                 this.store.flush(chunk);
                              } catch (RuntimeException | IOException rollback) {
                                 var18.addSuppressed(rollback);
                              }

                              throw var18;
                           }

                           this.track.accept(target);
                           return true;
                        }
                     }
                  }
               }

               return false;
            }
         } else {
            return false;
         }
      }
   }

   private void warn(Exception error) {
      this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
   }

   private static record Key(UUID world, int x, int z) {
   }
}
