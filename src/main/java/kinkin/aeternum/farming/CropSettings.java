package kinkin.aeternum.farming;

import java.io.File;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import kinkin.aeternum.calendar.Season;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

public record CropSettings(boolean enabled, double rainGrowthBonus, double offSeasonGrowthChance, double boneMealOffSeasonChance, double undergroundSlowMultiplier, double lowLightMultiplier, int requiredLight, int syntheticIntervalTicks, int syntheticBudget, Greenhouse greenhouse, Moon moon, Dew dew, Pests pests, Map<Material, CropRule> crops, Map<Material, CropRule> seeds) {
   public CropSettings(boolean enabled, double rainGrowthBonus, double offSeasonGrowthChance, double boneMealOffSeasonChance, double undergroundSlowMultiplier, double lowLightMultiplier, int requiredLight, int syntheticIntervalTicks, int syntheticBudget, Greenhouse greenhouse, Moon moon, Dew dew, Pests pests, Map<Material, CropRule> crops, Map<Material, CropRule> seeds) {
      crops = Map.copyOf(crops);
      seeds = Map.copyOf(seeds);
      this.enabled = enabled;
      this.rainGrowthBonus = rainGrowthBonus;
      this.offSeasonGrowthChance = offSeasonGrowthChance;
      this.boneMealOffSeasonChance = boneMealOffSeasonChance;
      this.undergroundSlowMultiplier = undergroundSlowMultiplier;
      this.lowLightMultiplier = lowLightMultiplier;
      this.requiredLight = requiredLight;
      this.syntheticIntervalTicks = syntheticIntervalTicks;
      this.syntheticBudget = syntheticBudget;
      this.greenhouse = greenhouse;
      this.moon = moon;
      this.dew = dew;
      this.pests = pests;
      this.crops = crops;
      this.seeds = seeds;
   }

   public static CropSettings load(File file) throws Exception {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.load(file);
      String root = "seasonal_crops";
      require(yaml.isBoolean(root + ".enabled"), root + ".enabled");
      double rain = probabilityOrPositive(yaml.getDouble(root + ".rain_growth_bonus", (double)1.0F), root + ".rain_growth_bonus", (double)4.0F);
      double offSeason = probability(yaml.getDouble(root + ".off_season_growth_chance", 0.1), root + ".off_season_growth_chance");
      double boneMeal = probability(yaml.getDouble(root + ".bone_meal_off_season_chance", 0.15), root + ".bone_meal_off_season_chance");
      double underground = probability(yaml.getDouble(root + ".underground_slow_multiplier", 0.8), root + ".underground_slow_multiplier");
      double lowLight = probability(yaml.getDouble(root + ".low_light_multiplier", 0.7), root + ".low_light_multiplier");
      int light = integer(yaml, root + ".required_light", 4, 0, 15);
      int interval = integer(yaml, root + ".synthetic_growth.interval_ticks", 100, 20, 72000);
      int budget = integer(yaml, root + ".synthetic_growth.crops_per_interval", 48, 1, 4096);
      String greenhouseRoot = root + ".greenhouse";
      int clearance = integer(yaml, greenhouseRoot + ".clearance_blocks", 3, 1, 16);
      Set<Material> glass = materials(yaml.getStringList(greenhouseRoot + ".block_types"), greenhouseRoot + ".block_types");
      require(!glass.isEmpty(), greenhouseRoot + ".block_types");
      Material debugItem = material(yaml.getString(greenhouseRoot + ".debug.stick", "STICK"), greenhouseRoot + ".debug.stick");
      Greenhouse greenhouse = new Greenhouse(yaml.getBoolean(greenhouseRoot + ".enabled", true), clearance, probabilityOrPositive(yaml.getDouble(greenhouseRoot + ".winter_bonus", (double)1.0F), greenhouseRoot + ".winter_bonus", (double)4.0F), Set.copyOf(glass), yaml.getBoolean(greenhouseRoot + ".debug.enabled", true), debugItem);
      Moon moon = new Moon(probabilityOrPositive(yaml.getDouble(root + ".moon.full_moon_growth_bonus", 0.15), root + ".moon.full_moon_growth_bonus", (double)4.0F), probability(yaml.getDouble(root + ".moon.full_moon_double_yield_chance", 0.15), root + ".moon.full_moon_double_yield_chance"), yaml.getBoolean(root + ".moon.new_moon_freezes_at_night", true));
      Dew dew = new Dew(yaml.getBoolean(root + ".dew.enabled", true), probability(yaml.getDouble(root + ".dew.chance", 0.35), root + ".dew.chance"));
      Set<Season> pestSeasons = seasons(yaml.getStringList(root + ".pests.seasons"), root + ".pests.seasons");
      Pests pests = new Pests(yaml.getBoolean(root + ".pests.enabled", true), pestSeasons, integer(yaml, root + ".pests.refuge_radius", 5, 1, 15), probability(yaml.getDouble(root + ".pests.growth_block_chance", 0.2), root + ".pests.growth_block_chance"), yaml.getBoolean(root + ".pests.particles", true), integer(yaml, root + ".pests.particle_count", 4, 0, 50));
      ConfigurationSection section = yaml.getConfigurationSection(root + ".crops");
      require(section != null && !section.getKeys(false).isEmpty(), root + ".crops");
      Map<Material, CropRule> cropRules = new EnumMap(Material.class);
      Map<Material, CropRule> seedRules = new EnumMap(Material.class);

      for(String id : section.getKeys(false)) {
         String path = root + ".crops." + id;
         Material crop = material(id, path);
         Material seed = material(yaml.getString(path + ".seed"), path + ".seed");
         Set<Season> allowed = seasons(yaml.getStringList(path + ".allowed_seasons"), path + ".allowed_seasons");
         int cropLight = integer(yaml, path + ".light", light, 0, 15);
         int undergroundLight = integer(yaml, path + ".greenhouse_light", Math.min(15, cropLight + 4), 0, 15);
         CropRule rule = new CropRule(crop, seed, allowed, cropLight, undergroundLight);
         require(cropRules.put(crop, rule) == null, path);
         CropRule duplicate = (CropRule)seedRules.put(seed, rule);
         if (duplicate != null && duplicate.crop() != crop) {
            seedRules.put(seed, duplicate);
         }
      }

      return new CropSettings(yaml.getBoolean(root + ".enabled"), rain, offSeason, boneMeal, underground, lowLight, light, interval, budget, greenhouse, moon, dew, pests, cropRules, seedRules);
   }

   private static int integer(YamlConfiguration yaml, String path, int fallback, int min, int max) {
      int value = yaml.getInt(path, fallback);
      require(value >= min && value <= max, path);
      return value;
   }

   private static double probability(double value, String path) {
      return probabilityOrPositive(value, path, (double)1.0F);
   }

   private static double probabilityOrPositive(double value, String path, double max) {
      require(Double.isFinite(value) && value >= (double)0.0F && value <= max, path);
      return value;
   }

   private static Material material(String id, String path) {
      require(id != null && !id.isBlank(), path);
      Material material = Material.matchMaterial(id.trim());
      require(material != null, path);
      return material;
   }

   private static Set<Material> materials(List<String> values, String path) {
      Set<Material> result = EnumSet.noneOf(Material.class);

      for(String value : values) {
         result.add(material(value, path));
      }

      return result;
   }

   private static Set<Season> seasons(List<String> values, String path) {
      Set<Season> result = EnumSet.noneOf(Season.class);

      for(String value : values) {
         try {
            result.add(Season.valueOf(value.trim().toUpperCase(Locale.ROOT)));
         } catch (RuntimeException var6) {
            throw new IllegalArgumentException("error.crops:" + path);
         }
      }

      require(!result.isEmpty(), path);
      return result;
   }

   private static void require(boolean valid, String path) {
      if (!valid) {
         throw new IllegalArgumentException("error.crops:" + path);
      }
   }

   public static record Greenhouse(boolean enabled, int roofClearance, double winterBonus, Set<Material> glass, boolean debug, Material debugItem) {
   }

   public static record Moon(double fullGrowthBonus, double fullDoubleYieldChance, boolean newMoonFreezesAtNight) {
   }

   public static record Dew(boolean enabled, double chance) {
   }

   public static record Pests(boolean enabled, Set<Season> seasons, int radius, double growthBlockChance, boolean particles, int particleCount) {
   }
}
