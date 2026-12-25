package kinkin.aeternum.farming;

import java.io.File;
import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.CompostAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import kinkin.aeternum.farming.adapter.BiomeAdapter;
import kinkin.aeternum.farming.guide.GuideMenuListener;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

public final class FarmingModule implements Listener {
   private final PluginSettingsAdapter worlds;
   private final CalendarAdapter calendar;
   private final Plugin plugin;
   private final LangAdapter lang;
   private final FarmingSettings settings;
   private final FarmingGuide guide;
   private final FarmingChunkStore store;
   private final FarmingBreakListener breaks;
   private final FarmingPlantListener plants;
   private final FarmingGrowthService growth;
   private final FarmingHarvestListener harvest;
   private final FarmingFertilizerListener fertilizer;
   private final FarmingWorldMutationListener mutations;
   private final FarmingItemRegistry items;
   private final FarmingStageService stages;
   private final FarmingNaturalService natural;
   private final FarmingFoodService food;
   private final FarmingRecipeService recipes;
   private final FarmingTreeFruitService trees;
   private final FarmingSaplings saplings;
   private final GuideMenuListener guideMenu;
   private boolean running;

   public FarmingModule(Plugin plugin, LangAdapter lang, File file, PluginSettingsAdapter worlds, CalendarAdapter calendar, SchedulerAdapter scheduler, CropSettings cropSettings, BiomeAdapter biomes, CompostAdapter compost) throws Exception {
      this.worlds = worlds;
      this.calendar = calendar;
      this.plugin = plugin;
      this.lang = lang;
      this.guideMenu = new GuideMenuListener(plugin);
      this.settings = FarmingSettings.load(file);
      Map<String, FarmingItemRegistry.Definition> definitions = FarmingItemRegistry.load(file);
      FarmingFoodCatalog foodDefinitions = FarmingFoodCatalog.load(file);
      Map<String, FarmingRecipeCatalog.Recipe> recipeDefinitions = FarmingRecipeCatalog.load(file, definitions);
      Map<String, FarmingRecipeCatalog.Recipe> var15 = new LinkedHashMap<>(recipeDefinitions);
      var15.values().removeIf((recipe) -> this.settings.plants().values().stream().anyMatch((plant) -> !plant.enabled() && plant.seed().equals(recipe.result())));
      this.settings.validateItems(definitions);

      for(FarmingItemRegistry.Definition item : definitions.values()) {
         if (!lang.has(item.nameKey())) {
            throw new IllegalArgumentException("error.language:" + item.nameKey());
         }
      }

      this.store = new FarmingChunkStore(plugin);
      this.stages = new FarmingStageService(plugin, lang, this.settings, this.store);
      this.items = new FarmingItemRegistry(plugin, lang, definitions, foodDefinitions);
      this.items.models(this.settings.visuals().models());
      this.guide = new FarmingGuide(lang, this.settings, this.items, foodDefinitions, var15);
      this.food = new FarmingFoodService(plugin, scheduler, this.settings, worlds, this.items, foodDefinitions);
      this.recipes = new FarmingRecipeService(plugin, lang, this.items, var15);
      this.guide.bind(this.recipes, cropSettings.greenhouse().enabled());
      this.growth = new FarmingGrowthService(plugin, scheduler, this.settings, worlds, calendar, this.store, cropSettings, lang, compost);
      FarmingYield yields = new FarmingYield(calendar, this.growth.greenhouse());
      this.breaks = new FarmingBreakListener(yields, plugin, this.settings, this.store, this.items, lang);
      this.mutations = new FarmingWorldMutationListener(plugin, this.store, lang, this.settings);
      this.harvest = new FarmingHarvestListener(yields, plugin, this.settings, this.store, this.items, lang);
      FarmingSettings var10006 = this.settings;
      FarmingChunkStore var10009 = this.store;
      FarmingItemRegistry var10011 = this.items;
      FarmingGrowthService var10013 = this.growth;
      Objects.requireNonNull(var10013);
      this.trees = new FarmingTreeFruitService(yields, plugin, scheduler, var10006, worlds, calendar, var10009, biomes, var10011, lang, var10013::track);
      FarmingSettings var10005 = this.settings;
      FarmingChunkStore var10008 = this.store;
      GreenhouseDetector var20 = this.growth.greenhouse();
      FarmingGrowthService var10010 = this.growth;
      Objects.requireNonNull(var10010);
      this.saplings = new FarmingSaplings(plugin, scheduler, var10005, worlds, calendar, var10008, var20, var10010::track, lang);
      this.trees.saplings(this.saplings);
      this.store.displays(this.trees.displays);
      FarmingChunkStore var10000 = this.store;
      FarmingDisplays var10001 = this.trees.displays;
      Objects.requireNonNull(var10001);
      var10000.onVisualChange(var10001::sync);
      this.stages.trees(this.trees);
      this.growth.trees(this.trees);
      var10005 = this.settings;
      var10008 = this.store;
      FarmingGrowthService var22 = this.growth;
      Objects.requireNonNull(var22);
      this.natural = new FarmingNaturalService(plugin, scheduler, var10005, worlds, calendar, var10008, biomes, lang, var22::track);
      this.natural.trees(this.trees);
      this.fertilizer = new FarmingFertilizerListener(plugin, this.settings, worlds, calendar, this.store, this.growth.greenhouse(), lang, this.trees);
      FarmingSettings var10004 = this.settings;
      FarmingChunkStore var10007 = this.store;
      FarmingItemRegistry var19 = this.items;
      var10010 = this.growth;
      Objects.requireNonNull(var10010);
      this.plants = new FarmingPlantListener(plugin, var10004, worlds, calendar, var10007, var19, lang, var10010::track);
   }

   @EventHandler(
      ignoreCancelled = true,
      priority = EventPriority.HIGH
   )
   public void onLoot(LootGenerateEvent event) {
      if (this.running && !event.isPlugin() && !this.settings.loot.isEmpty()) {
         NamespacedKey key = event.getLootTable().getKey();
         if (key.getNamespace().equals("minecraft")) {
            String source;
            if (key.getKey().startsWith("chests/village/village_")) {
               source = "village";
            } else {
               if (!key.getKey().equals("chests/simple_dungeon")) {
                  return;
               }

               source = "dungeon";
            }

            FarmingSettings.SeedPool pool = (FarmingSettings.SeedPool)this.settings.loot.get(source);
            World world = event.getWorld();
            if (pool != null && this.settings.allowsWorld(world.getName()) && this.worlds.allows(world.getName()) && !this.calendar.snapshot(world).isEmpty() && event.getLoot().size() < 27) {
               ThreadLocalRandom random = ThreadLocalRandom.current();
               FarmingSettings.Plant plant = pool.roll(random);
               if (plant != null) {
                  int amount = Math.min(this.items.maximumStack(plant.seed()), random.nextInt(pool.min(), pool.max() + 1));
                  if (event.getEntity() instanceof Player viewer) {
                     LangAdapter.withViewer(viewer, () -> event.getLoot().add(this.items.create(plant.seed(), amount)));
                  } else {
                     event.getLoot().add(this.items.create(plant.seed(), amount));
                  }
               }
            }
         }
      }
   }

   public void openGuide(Player player, Runnable home) {
      if (this.running) {
         this.guide.open(player, home);
      } else {
         home.run();
      }

   }

   public boolean enabled() {
      return this.settings.enabled();
   }

   public Set itemIds() {
      HashSet<String> ids = new HashSet(this.items.ids());
      ids.add("vanilla:apple");
      return Set.copyOf(ids);
   }

   public Set speciesIds() {
      return this.settings.plants().keySet();
   }

   public String stats() {
      return this.lang.text("farming.command.stats", Map.of("plants", this.growth.size(), "chunks", this.store.loadedChunks(), "displays", this.trees.displays.count(), "micros", this.growth.meanMicros()));
   }

   public List<String> info(String id) {
      FarmingSettings.Plant species = (FarmingSettings.Plant)this.settings.plants().get(id);
      return species == null ? List.of(this.lang.text("farming.command.unknown_species")) : this.guide.plantLore(species);
   }

   public String generate(Chunk chunk) {
      try {
         FarmingChunkData before = this.store.find(chunk);
         int n = before == null ? 0 : before.plants().size();
         this.natural.populate(chunk);
         FarmingChunkData after = this.store.find(chunk);
         return this.lang.text("farming.command.generated", Map.of("count", (after == null ? 0 : after.plants().size()) - n));
      } catch (IOException var5) {
         return this.lang.text("farming.command.storage_error");
      }
   }

   public boolean spawn(Player player, String id) {
      FarmingSettings.Plant species = (FarmingSettings.Plant)this.settings.plants().get(id);
      if (species != null && species.enabled() && this.running) {
         Block support = player.getTargetBlockExact(5);
         if (support != null && FarmingWorldMutationListener.owned(support)) {
            Block target = support.getRelative(species.kind() == FarmingSettings.Kind.VINE ? BlockFace.DOWN : BlockFace.UP);
            if (target.getType().isAir() && !this.owns(target) && FarmingPlantListener.supports(target, species)) {
               ItemStack seed = this.createItem(species.seed(), 1);
               Material var10000;
               switch (species.kind()) {
                  case TREE_FRUIT -> var10000 = seed.getType();
                  case VINE -> var10000 = Material.CAVE_VINES;
                  default -> var10000 = species.seed().equals("onion") ? Material.POTATOES : Material.WHEAT;
               }

               Material type = var10000;
               BlockState prior = target.getState();
               target.setType(type, false);

               boolean var10;
               try {
                  BlockPlaceEvent event = new BlockPlaceEvent(target, prior, support, seed, player, true, EquipmentSlot.HAND);
                  this.plugin.getServer().getPluginManager().callEvent(event);
                  var10 = !event.isCancelled() && event.canBuild() && this.owns(target);
               } finally {
                  if (!this.owns(target) && target.getType() == type) {
                     prior.update(true, false);
                  }

               }

               return var10;
            } else {
               return false;
            }
         } else {
            return false;
         }
      } else {
         return false;
      }
   }

   public ItemStack createItem(String id, int amount) {
      return this.items.create(id, amount);
   }

   public int itemStackLimit(String id) {
      return this.items.maximumStack(id);
   }

   public boolean owns(Block block) {
      if (!this.settings.enabled()) {
         return false;
      } else if (!FarmingWorldMutationListener.owned(block)) {
         return true;
      } else {
         try {
            int y = block.getY();
            if (y >= -2048 && y <= 2047) {
               FarmingChunkData data = this.store.find(block.getChunk());
               return data != null && data.get(new FarmingChunkData.Position(block.getX() & 15, y, block.getZ() & 15)) != null;
            } else {
               return false;
            }
         } catch (RuntimeException | IOException error) {
            this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(((Exception)error).getMessage()))));
            return true;
         }
      }
   }

   public StageResult setStage(Block block, int requestedStage) {
      return this.stages.set(block, requestedStage);
   }

   public void start() {
      if (this.settings.enabled() && !this.running) {
         this.running = true;
         this.plugin.getServer().getPluginManager().registerEvents(this, this.plugin);
         this.plugin.getServer().getPluginManager().registerEvents(this.breaks, this.plugin);
         this.plugin.getServer().getPluginManager().registerEvents(this.mutations, this.plugin);
         this.plugin.getServer().getPluginManager().registerEvents(this.plants, this.plugin);
         this.plugin.getServer().getPluginManager().registerEvents(this.harvest, this.plugin);
         this.plugin.getServer().getPluginManager().registerEvents(this.fertilizer, this.plugin);
         this.plugin.getServer().getPluginManager().registerEvents(this.food, this.plugin);
         this.plugin.getServer().getPluginManager().registerEvents(this.trees, this.plugin);
         this.plugin.getServer().getPluginManager().registerEvents(this.saplings, this.plugin);
         this.plugin.getServer().getPluginManager().registerEvents(this.guideMenu, this.plugin);
         this.food.start();
         this.recipes.start();
         this.growth.start();
         this.trees.start();
         this.natural.start();
      }
   }

   public void stop() {
      if (this.running) {
         this.running = false;
         this.recipes.stop();
         this.food.stop();
         this.natural.stop();
         this.saplings.stop();
         HandlerList.unregisterAll(this.saplings);
         this.trees.stop();
         this.growth.stop();
         HandlerList.unregisterAll(this.breaks);
         HandlerList.unregisterAll(this.mutations);
         HandlerList.unregisterAll(this.plants);
         HandlerList.unregisterAll(this.harvest);
         HandlerList.unregisterAll(this.fertilizer);
         HandlerList.unregisterAll(this.food);
         HandlerList.unregisterAll(this.trees);
         HandlerList.unregisterAll(this.guideMenu);
         HandlerList.unregisterAll(this);
      }
   }

   @EventHandler
   public void onUnload(ChunkUnloadEvent event) {
      this.trees.unload(event.getChunk());
      this.growth.unload(event.getChunk());

      try {
         this.store.unload(event.getChunk());
      } catch (IOException error) {
         this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
      }

   }

   @EventHandler
   public void onLoad(ChunkLoadEvent event) {
      this.growth.load(event.getChunk());
      this.trees.load(event.getChunk());
      this.natural.enqueue(event.getChunk());
   }

   public static enum StageResult {
      UPDATED,
      NOT_FOUND,
      INVALID_STAGE,
      INVALID_BLOCK,
      STORAGE_ERROR;

      // $FF: synthetic method
      private static StageResult[] $values() {
         return new StageResult[]{UPDATED, NOT_FOUND, INVALID_STAGE, INVALID_BLOCK, STORAGE_ERROR};
      }
   }
}
