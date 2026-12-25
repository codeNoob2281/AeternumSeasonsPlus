package kinkin.aeternum.farming;

import java.io.File;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.random.RandomGenerator;
import java.util.stream.Stream;
import kinkin.aeternum.calendar.Season;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

final class FarmingSettings {
   final Map<String, SeedPool> loot;
   private final Visuals visuals;
   private final boolean enabled;
   private final boolean naturalEnabled;
   private final int intervalTicks;
   private final int plantsPerInterval;
   private final int chunksPerInterval;
   private final int attemptsPerChunk;
   private final int maxInhabitedTicks;
   private final int fruitsPerTree;
   private final FarmingYield.Range appleFruits;
   private final Set<String> disabledWorlds;
   private final Map<String, Plant> plants;

   private static Map<String, SeedPool> pools(ConfigurationSection root, Map<String, Plant> plants) {
      Map<String, SeedPool> result = new LinkedHashMap<>();

      for(String source : List.of("village", "dungeon")) {
         String base = "loot." + source + ".";
         if (root.contains("loot." + source) && bool(root, base + "enabled")) {
            double chance = decimal(root, base + "chance");
            int min = number(root, base + "min", 1, 64);
            int max = number(root, base + "max", min, 64);
            Stream<String> var10000 = requiredList(root, base + "species").stream().distinct();
            Objects.requireNonNull(plants);
            List<Plant> species = var10000.map(plants::get).filter(Objects::nonNull).filter(Plant::enabled).toList();
            if (chance > (double)0.0F && !species.isEmpty()) {
               result.put(source, new SeedPool(chance, min, max, species));
            }
         }
      }

      return Collections.unmodifiableMap(result);
   }

   Visuals visuals() {
      return this.visuals;
   }

   private FarmingSettings(Visuals visuals, boolean enabled, boolean naturalEnabled, int intervalTicks, int plantsPerInterval, int chunksPerInterval, int attemptsPerChunk, int maxInhabitedTicks, int fruitsPerTree, FarmingYield.Range appleFruits, Set<String> disabledWorlds, Map<String, Plant> plants, Map<String, SeedPool> loot) {
      this.loot = loot;
      this.appleFruits = appleFruits;
      this.visuals = visuals;
      this.enabled = enabled;
      this.naturalEnabled = naturalEnabled;
      this.intervalTicks = intervalTicks;
      this.plantsPerInterval = plantsPerInterval;
      this.chunksPerInterval = chunksPerInterval;
      this.attemptsPerChunk = attemptsPerChunk;
      this.disabledWorlds = Set.copyOf(disabledWorlds);
      this.maxInhabitedTicks = maxInhabitedTicks;
      this.fruitsPerTree = fruitsPerTree;
      this.plants = Map.copyOf(plants);
   }

   static FarmingSettings load(File file) throws Exception {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.load(file);
      ConfigurationSection root = yaml.getConfigurationSection("farming");
      if (root == null) {
         throw invalid("farming");
      } else {
         ConfigurationSection definitions = root.getConfigurationSection("plants");
         if (definitions != null && !definitions.getKeys(false).isEmpty()) {
            Map<String, Plant> plants = new LinkedHashMap<>();

            for(String id : definitions.getKeys(false)) {
               if (!id.matches("[a-z0-9_]{1,128}")) {
                  throw invalid("plants." + id);
               }

               String base = "plants." + id + ".";

               Kind kind;
               try {
                  kind = FarmingSettings.Kind.valueOf(requiredString(root, base + "kind").toUpperCase(Locale.ROOT));
               } catch (IllegalArgumentException var16) {
                  throw invalid(base + "kind");
               }

               int stages = number(root, base + "stages", 1, 255);
               String seed = requiredString(root, base + "seed");
               String produce = requiredString(root, base + "produce");
               if (!seed.matches("[a-z0-9_]{1,128}") || !produce.matches("(?:vanilla:)?[a-z0-9_]{1,128}")) {
                  throw invalid(base + "seed/produce");
               }

               Set<String> biomes = new LinkedHashSet();

               for(String biome : requiredList(root, base + "biomes")) {
                  String normalized = biome.toLowerCase(Locale.ROOT);
                  if (!normalized.matches("(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+")) {
                     throw invalid(base + "biomes");
                  }

                  biomes.add(normalized.contains(":") ? normalized : "minecraft:" + normalized);
               }

               plants.put(id, new Plant(id, bool(root, base + "enabled"), kind, seed, produce, stages, number(root, base + "regrowth_stage", 0, stages - 1), bool(root, base + "reusable"), (long)number(root, base + "growth_ticks", 1, 12096000), seasons(root, base + "seasons"), seasons(root, base + "fruit_seasons"), biomes, decimal(root, base + "natural_chance"), number(root, base + "max_per_chunk", 0, 256), number(root, base + "seed_drop", 1, 64), harvest(root, base), root.contains(base + "flower_seasons") ? seasons(root, base + "flower_seasons") : Set.of(), rates(root, base + "growth_rates"), root.contains(base + "minimum_light") ? number(root, base + "minimum_light", 0, 15) : 4));
            }

            Visuals visuals = new Visuals(!root.contains("visuals.item_models") || bool(root, "visuals.item_models"), !root.contains("visuals.viewers_only") || bool(root, "visuals.viewers_only"), root.contains("visuals.displays_per_chunk") ? number(root, "visuals.displays_per_chunk", 0, 1024) : 32, root.contains("visuals.displays_total") ? number(root, "visuals.displays_total", 0, 100000) : 512);
            String apples = "growth.apple_fruits_per_tree";
            int min = root.contains(apples) ? number(root, apples + ".min", 1, 12) : 1;
            int max = root.contains(apples) ? number(root, apples + ".max", min, 12) : 4;
            return new FarmingSettings(visuals, bool(root, "enabled"), bool(root, "natural_generation.enabled"), number(root, "growth.interval_ticks", 1, 72000), number(root, "growth.plants_per_interval", 1, 4096), number(root, "natural_generation.chunks_per_interval", 1, 64), number(root, "natural_generation.attempts_per_chunk", 1, 256), root.contains("natural_generation.max_inhabited_ticks") ? number(root, "natural_generation.max_inhabited_ticks", 0, 12096000) : 12000, root.contains("growth.fruits_per_tree") ? number(root, "growth.fruits_per_tree", 1, 12) : 2, new FarmingYield.Range(min, max), new HashSet(root.getStringList("worlds.disabled").stream().map((s) -> s.toLowerCase(Locale.ROOT)).toList()), plants, pools(root, plants));
         } else {
            throw invalid("plants");
         }
      }
   }

   boolean enabled() {
      return this.enabled;
   }

   boolean naturalEnabled() {
      return this.naturalEnabled;
   }

   int fruitsPerTree(String species, RandomGenerator random) {
      return species.equals("apple") ? this.appleFruits.roll(random) : this.fruitsPerTree;
   }

   int intervalTicks() {
      return this.intervalTicks;
   }

   int plantsPerInterval() {
      return this.plantsPerInterval;
   }

   int chunksPerInterval() {
      return this.chunksPerInterval;
   }

   int attemptsPerChunk() {
      return this.attemptsPerChunk;
   }

   int maxInhabitedTicks() {
      return this.maxInhabitedTicks;
   }

   boolean allowsWorld(String name) {
      return !this.disabledWorlds.contains(name.toLowerCase(Locale.ROOT));
   }

   Map<String, Plant> plants() {
      return this.plants;
   }

   void validateItems(Map<String, ?> items) {
      for(Plant plant : this.plants.values()) {
         if (!items.containsKey(plant.seed())) {
            throw invalid("plants." + plant.id() + ".seed");
         }

         if (!plant.produce().equals("vanilla:apple") && !items.containsKey(plant.produce())) {
            throw invalid("plants." + plant.id() + ".produce");
         }
      }

   }

   private static Map<Season, Double> rates(ConfigurationSection root, String path) {
      if (!root.contains(path)) {
         return Map.of();
      } else {
         ConfigurationSection section = root.getConfigurationSection(path);
         if (section == null) {
            throw invalid(path);
         } else {
            EnumMap<Season, Double> result = new EnumMap(Season.class);
            Iterator var4 = section.getKeys(false).iterator();

            while(true) {
               if (var4.hasNext()) {
                  String key = (String)var4.next();

                  Season season;
                  try {
                     season = Season.valueOf(key);
                  } catch (IllegalArgumentException var9) {
                     throw invalid(path);
                  }

                  double value = section.getDouble(key, Double.NaN);
                  if (Double.isFinite(value) && !(value < (double)0.0F) && !(value > (double)10.0F)) {
                     result.put(season, value);
                     continue;
                  }

                  throw invalid(path);
               }

               return result;
            }
         }
      }
   }

   private static Set<Season> seasons(ConfigurationSection c, String path) {
      EnumSet<Season> out = EnumSet.noneOf(Season.class);

      for(String value : requiredList(c, path)) {
         try {
            out.add(Season.valueOf(value.toUpperCase(Locale.ROOT)));
         } catch (IllegalArgumentException var6) {
            throw invalid(path);
         }
      }

      return out;
   }

   private static List<String> requiredList(ConfigurationSection c, String path) {
      if (!c.isList(path)) {
         throw invalid(path);
      } else {
         List<?> values = c.getList(path);
         if (values != null && !values.isEmpty() && !values.stream().anyMatch((v) -> {
            boolean var10000;
            if (v instanceof String s) {
               if (!s.isBlank()) {
                  var10000 = false;
                  return var10000;
               }
            }

            var10000 = true;
            return var10000;
         })) {
            return c.getStringList(path);
         } else {
            throw invalid(path);
         }
      }
   }

   private static String requiredString(ConfigurationSection c, String path) {
      String value = c.getString(path);
      if (c.isString(path) && value != null && !value.isBlank()) {
         return value;
      } else {
         throw invalid(path);
      }
   }

   private static boolean bool(ConfigurationSection c, String path) {
      if (!c.isBoolean(path)) {
         throw invalid(path);
      } else {
         return c.getBoolean(path);
      }
   }

   private static FarmingYield.Rules harvest(ConfigurationSection root, String base) {
      if (!root.contains(base + "harvest")) {
         int old = number(root, base + "mature_drop", 0, 64);
         FarmingYield.Range fixed = new FarmingYield.Range(old, old);
         return new FarmingYield.Rules(0, old, fixed, fixed);
      } else {
         String path = base + "harvest.";
         return new FarmingYield.Rules(number(root, path + "early", 0, 64), number(root, path + "off_season", 0, 64), range(root, path + "optimal."), range(root, path + "greenhouse."));
      }
   }

   private static FarmingYield.Range range(ConfigurationSection root, String path) {
      int min = number(root, path + "min", 0, 64);
      return new FarmingYield.Range(min, number(root, path + "max", min, 64));
   }

   private static int number(ConfigurationSection c, String path, int min, int max) {
      if (c.isInt(path) && c.getInt(path) >= min && c.getInt(path) <= max) {
         return c.getInt(path);
      } else {
         throw invalid(path);
      }
   }

   private static double decimal(ConfigurationSection c, String path) {
      if (!c.isDouble(path) && !c.isInt(path)) {
         throw invalid(path);
      } else {
         double value = c.getDouble(path);
         if (Double.isFinite(value) && !(value < (double)0.0F) && !(value > (double)1.0F)) {
            return value;
         } else {
            throw invalid(path);
         }
      }
   }

   private static IllegalArgumentException invalid(String path) {
      return new IllegalArgumentException("error.farming:" + path);
   }

   static enum Kind {
      TREE_FRUIT,
      VINE,
      FARMLAND,
      WET_FARMLAND;

      // $FF: synthetic method
      private static Kind[] $values() {
         return new Kind[]{TREE_FRUIT, VINE, FARMLAND, WET_FARMLAND};
      }
   }

   static record Plant(String id, boolean enabled, Kind kind, String seed, String produce, int stages, int regrowthStage, boolean reusable, long growthTicks, Set<Season> seasons, Set<Season> fruitSeasons, Set<String> biomes, double naturalChance, int maxPerChunk, int seedDrop, FarmingYield.Rules harvest, Set<Season> flowerSeasons, Map<Season, Double> growthRates, int minimumLight) {
      Plant(String id, boolean enabled, Kind kind, String seed, String produce, int stages, int regrowthStage, boolean reusable, long growthTicks, Set<Season> seasons, Set<Season> fruitSeasons, Set<String> biomes, double naturalChance, int maxPerChunk, int seedDrop, FarmingYield.Rules harvest, Set<Season> flowerSeasons, Map<Season, Double> growthRates, int minimumLight) {
         flowerSeasons = Set.copyOf(flowerSeasons);
         growthRates = Map.copyOf(growthRates);
         seasons = Set.copyOf(seasons);
         fruitSeasons = Set.copyOf(fruitSeasons);
         biomes = Set.copyOf(biomes);
         this.id = id;
         this.enabled = enabled;
         this.kind = kind;
         this.seed = seed;
         this.produce = produce;
         this.stages = stages;
         this.regrowthStage = regrowthStage;
         this.reusable = reusable;
         this.growthTicks = growthTicks;
         this.seasons = seasons;
         this.fruitSeasons = fruitSeasons;
         this.biomes = biomes;
         this.naturalChance = naturalChance;
         this.maxPerChunk = maxPerChunk;
         this.seedDrop = seedDrop;
         this.harvest = harvest;
         this.flowerSeasons = flowerSeasons;
         this.growthRates = growthRates;
         this.minimumLight = minimumLight;
      }

      boolean allowsStage(int next, Season season, boolean greenhouse) {
         if (greenhouse) {
            return true;
         } else if (this.seasons.contains(season) && (Double)this.growthRates.getOrDefault(season, (double)1.0F) != (double)0.0F) {
            if (next == this.stages) {
               return this.fruitSeasons.contains(season);
            } else {
               return next != 2 || this.flowerSeasons.isEmpty() || this.flowerSeasons.contains(season);
            }
         } else {
            return false;
         }
      }

      long observedTicks(int interval, Season season, boolean greenhouse) {
         if (greenhouse) {
            return (long)interval;
         } else {
            double rate = (Double)this.growthRates.getOrDefault(season, (double)1.0F);
            return rate == (double)0.0F ? 0L : Math.max(1L, Math.round((double)interval * rate));
         }
      }

      boolean early(int stage) {
         return stage == this.stages - 1 && stage > 0 && this.harvest.early() > 0 && (!this.reusable || stage > this.regrowthStage);
      }

      FarmingHarvestPolicy.Species harvestPolicy(int amount) {
         return new FarmingHarvestPolicy.Species(this.seed, this.produce, this.stages, this.seedDrop, amount, this.reusable, this.regrowthStage, this.early(this.stages - 1) ? this.harvest.early() : 0);
      }
   }

   static record Visuals(boolean models, boolean viewersOnly, int perChunk, int total) {
   }

   static record SeedPool(double chance, int min, int max, List<Plant> species) {
      Plant roll(RandomGenerator random) {
         return random.nextDouble() >= this.chance ? null : (Plant)this.species.get(random.nextInt(this.species.size()));
      }
   }
}
