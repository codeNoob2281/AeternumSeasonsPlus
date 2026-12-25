package kinkin.aeternum.farming;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Display.Billboard;
import org.bukkit.entity.ItemDisplay.ItemDisplayTransform;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

final class FarmingDisplays {
   private final Map<Key, Map<FarmingChunkData.Position, Visual>> chunks = new ConcurrentHashMap<>();
   private final AtomicInteger used = new AtomicInteger();
   private final Plugin plugin;
   private final SchedulerAdapter scheduler;
   private final FarmingSettings settings;
   private final FarmingItemRegistry items;
   private final LangAdapter lang;
   private final NamespacedKey marker;
   private volatile boolean stopped;

   FarmingDisplays(Plugin plugin, SchedulerAdapter scheduler, FarmingSettings settings, FarmingItemRegistry items, LangAdapter lang) {
      this.plugin = plugin;
      this.scheduler = scheduler;
      this.settings = settings;
      this.items = items;
      this.lang = lang;
      this.marker = new NamespacedKey(plugin, "farming_tree_fruit_v1");
   }

   boolean displayed(Block block) {
      Map<FarmingChunkData.Position, Visual> active = (Map)this.chunks.get(new Key(block.getChunk()));
      return active != null && active.containsKey(position(block));
   }

   int count() {
      return this.used.get();
   }

   void unload(Chunk chunk) {
      Map<FarmingChunkData.Position, Visual> active = (Map)this.chunks.remove(new Key(chunk));
      if (active != null) {
         this.used.addAndGet(-active.size());

         for(Visual visual : active.values()) {
            visual.entity().remove();
         }
      }

   }

   void stop() {
      this.stopped = true;

      for(Key key : this.chunks.keySet()) {
         World world = this.plugin.getServer().getWorld(key.world());
         if (world != null) {
            this.scheduler.region(world, key.x(), key.z(), () -> {
               Map<FarmingChunkData.Position, Visual> active = (Map)this.chunks.remove(key);
               if (active != null) {
                  for(Visual visual : active.values()) {
                     visual.entity().remove();
                  }
               }

            });
         }
      }

   }

   void clean(Chunk chunk) {
      this.unload(chunk);

      for(Entity entity : chunk.getEntities()) {
         if (entity instanceof ItemDisplay display) {
            if (display.getPersistentDataContainer().has(this.marker, PersistentDataType.BYTE)) {
               display.remove();
            }
         }
      }

   }

   void sync(Chunk chunk, FarmingChunkData data) {
      if (!this.stopped) {
         try {
            Key key = new Key(chunk);
            Map<FarmingChunkData.Position, Visual> active = (Map)this.chunks.get(key);
            boolean watched = this.items.models() && (!this.settings.visuals().viewersOnly() || !chunk.getPlayersSeeingChunk().isEmpty());
            if (active != null) {
               active.entrySet().removeIf((e) -> {
                  FarmingChunkData.Plant plant = data.get((FarmingChunkData.Position)e.getKey());
                  if (plant != null && this.visible(plant, watched) && ((Visual)e.getValue()).entity().isValid()) {
                     return false;
                  } else {
                     this.used.decrementAndGet();
                     ((Visual)e.getValue()).entity().remove();
                     return true;
                  }
               });
               if (active.isEmpty()) {
                  this.chunks.remove(key, active);
               }
            }

            if (!watched) {
               return;
            }

            for(Map.Entry<FarmingChunkData.Position, FarmingChunkData.Plant> entry : data.plants().entrySet()) {
               FarmingChunkData.Plant plant = (FarmingChunkData.Plant)entry.getValue();
               if (this.visible(plant, true)) {
                  FarmingChunkData.Position p = (FarmingChunkData.Position)entry.getKey();
                  if (active == null || active.size() < this.settings.visuals().perChunk() || active.containsKey(p)) {
                     this.show(chunk.getBlock(p.x(), p.y(), p.z()), plant, (FarmingSettings.Plant)this.settings.plants().get(plant.species()));
                  }
               }
            }
         } catch (RuntimeException error) {
            this.warn(error);
         }

      }
   }

   private boolean visible(FarmingChunkData.Plant plant, boolean watched) {
      FarmingSettings.Plant species = (FarmingSettings.Plant)this.settings.plants().get(plant.species());
      return species != null && species.enabled() && !plant.sapling() && (watched || species.kind() == FarmingSettings.Kind.TREE_FRUIT && plant.stage() == species.stages());
   }

   void remove(Block target) {
      Key key = new Key(target.getChunk());
      Map<FarmingChunkData.Position, Visual> active = (Map)this.chunks.get(key);
      if (active != null) {
         Visual old = (Visual)active.remove(position(target));
         if (old != null) {
            this.used.decrementAndGet();
            old.entity().remove();
         }

         if (active.isEmpty()) {
            this.chunks.remove(key, active);
         }

      }
   }

   void show(Block block, FarmingChunkData.Plant plant, FarmingSettings.Plant species) {
      if (!this.stopped) {
         Key key = new Key(block.getChunk());
         FarmingChunkData.Position pos = position(block);
         Map<FarmingChunkData.Position, Visual> active = (Map)this.chunks.get(key);
         Visual old = active == null ? null : (Visual)active.get(pos);
         if (old != null && old.entity().isValid()) {
            if (old.stage() != plant.stage() || !old.species().equals(plant.species())) {
               old.entity().setItemStack(this.items.visual(species, plant.stage()));
               active.put(pos, new Visual(plant.species(), plant.stage(), old.entity()));
            }

         } else {
            if (old != null) {
               this.remove(block);
            }

            if (this.settings.visuals().perChunk() != 0 && (active == null || active.size() < this.settings.visuals().perChunk())) {
               if (this.used.incrementAndGet() > this.settings.visuals().total()) {
                  this.used.decrementAndGet();
               } else {
                  boolean retained = false;

                  try {
                     boolean model = this.items.models();
                     ItemStack stack = model ? this.items.visual(species, plant.stage()) : this.items.create(species.produce(), 1);
                     ItemDisplay entity = (ItemDisplay)block.getWorld().spawn(block.getLocation().add((double)0.5F, model ? (double)0.5F : 0.68, (double)0.5F), ItemDisplay.class, (e) -> {
                        e.setPersistent(false);
                        e.setGravity(false);
                        e.setViewRange(0.65F);
                        e.setBillboard(model ? Billboard.FIXED : Billboard.CENTER);
                        e.setItemDisplayTransform(ItemDisplayTransform.NONE);
                        e.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(model ? 1.0F : 0.5F), new AxisAngle4f()));
                        e.setItemStack(stack);
                        e.getPersistentDataContainer().set(this.marker, PersistentDataType.BYTE, (byte)1);
                     });
                     if (entity.isValid()) {
                        this.chunks.computeIfAbsent(key, (ignored) -> new HashMap<>()).put(pos, new Visual(plant.species(), plant.stage(), entity));
                        retained = true;
                        if (model && block.getType() == Material.WHEAT) {
                           BlockData var13 = block.getBlockData();
                           if (var13 instanceof Ageable) {
                              Ageable age = (Ageable)var13;
                              if (age.getAge() > 2) {
                                 age.setAge(2);
                                 block.setBlockData(age, false);
                              }
                           }
                        }
                     }
                  } catch (RuntimeException error) {
                     this.warn(error);
                  } finally {
                     if (!retained) {
                        this.used.decrementAndGet();
                     }

                  }

               }
            }
         }
      }
   }

   private static FarmingChunkData.Position position(Block block) {
      return new FarmingChunkData.Position(block.getX() & 15, block.getY(), block.getZ() & 15);
   }

   private void warn(Exception error) {
      this.plugin.getLogger().warning(this.lang.text("farming.error.visual", Map.of("reason", String.valueOf(error.getMessage()))));
   }

   private static record Key(UUID world, int x, int z) {
      Key(Chunk c) {
         this(c.getWorld().getUID(), c.getX(), c.getZ());
      }
   }

   private static record Visual(String species, int stage, ItemDisplay entity) {
   }
}
