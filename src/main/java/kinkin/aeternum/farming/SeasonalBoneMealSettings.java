package kinkin.aeternum.farming;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import kinkin.aeternum.calendar.Season;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

public record SeasonalBoneMealSettings(boolean enabled, int radius, int attempts, double placementChance, double normalGrassChance, int particleCount, List<Palette> palettes) {
   public static SeasonalBoneMealSettings load(File file) throws Exception {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.load(file);
      String root = "seasonal_bone_meal";
      if (!yaml.isBoolean(root + ".enabled")) {
         throw new IllegalArgumentException("error.crops:" + root + ".enabled");
      } else {
         int radius = integer(yaml, root + ".radius", 3, 1, 8);
         int attempts = integer(yaml, root + ".attempts", 24, 1, 128);
         double chance = yaml.getDouble(root + ".placement_chance", 0.55);
         if (Double.isFinite(chance) && !(chance < (double)0.0F) && !(chance > (double)1.0F)) {
            double normalGrassChance = yaml.getDouble(root + ".normal_grass_chance", 0.3);
            if (Double.isFinite(normalGrassChance) && !(normalGrassChance < (double)0.0F) && !(normalGrassChance > (double)1.0F)) {
               int particleCount = integer(yaml, root + ".particle_count", 15, 0, 100);
               ConfigurationSection section = yaml.getConfigurationSection(root + ".palettes");
               if (section != null && !section.getKeys(false).isEmpty()) {
                  List<Palette> palettes = new ArrayList();

                  for(String id : section.getKeys(false)) {
                     String path = root + ".palettes." + id;
                     Set<String> biomes = new LinkedHashSet();

                     for(String biome : yaml.getStringList(path + ".biomes")) {
                        biomes.add(biome.trim().toLowerCase(Locale.ROOT));
                     }

                     Set<Material> ground = EnumSet.noneOf(Material.class);

                     for(String value : yaml.getStringList(path + ".ground")) {
                        Material material = Material.matchMaterial(value.trim());
                        if (material != null) {
                           ground.add(material);
                        }
                     }

                     if (ground.isEmpty()) {
                        ground.addAll(fallbackGround(id));
                     }

                     if (!ground.isEmpty()) {
                        double cactus = yaml.getDouble(path + ".cactus_chance", (double)0.0F);
                        if (!Double.isFinite(cactus) || cactus < (double)0.0F || cactus > (double)1.0F) {
                           throw new IllegalArgumentException("error.crops:" + path);
                        }

                        Map<Season, List<Material>> plants = new EnumMap(Season.class);

                        for(Season season : Season.values()) {
                           List<Material> resolved = new ArrayList();

                           for(String value : yaml.getStringList(path + ".seasons." + season.name())) {
                              Material material = Material.matchMaterial(value.trim());
                              if (material != null) {
                                 resolved.add(material);
                              }
                           }

                           plants.put(season, List.copyOf(resolved));
                        }

                        palettes.add(new Palette(id, biomes, ground, cactus, plants));
                     }
                  }

                  palettes.sort(Comparator.comparingInt((palette) -> palette.biomes().isEmpty() ? 1 : 0));
                  return new SeasonalBoneMealSettings(yaml.getBoolean(root + ".enabled"), radius, attempts, chance, normalGrassChance, particleCount, List.copyOf(palettes));
               } else {
                  throw new IllegalArgumentException("error.crops:" + root + ".palettes");
               }
            } else {
               throw new IllegalArgumentException("error.crops:" + root + ".normal_grass_chance");
            }
         } else {
            throw new IllegalArgumentException("error.crops:" + root);
         }
      }
   }

   private static Set<Material> fallbackGround(String paletteId) {
      EnumSet var10000;
      switch (paletteId.toUpperCase(Locale.ROOT)) {
         case "BEACH":
         case "DESERT":
            var10000 = EnumSet.of(Material.SAND, Material.RED_SAND);
            break;
         case "BADLANDS":
            var10000 = EnumSet.of(Material.RED_SAND, Material.SAND);
            break;
         case "DEFAULT":
            var10000 = EnumSet.of(Material.GRASS_BLOCK);
            break;
         default:
            var10000 = EnumSet.noneOf(Material.class);
      }

      return var10000;
   }

   Palette palette(String biome, Material ground) {
      for(Palette palette : this.palettes) {
         if (palette.ground().contains(ground) && palette.matches(biome)) {
            return palette;
         }
      }

      return null;
   }

   boolean supportsGround(Material material) {
      return this.palettes.stream().anyMatch((palette) -> palette.ground().contains(material));
   }

   Material normalGrass() {
      Material current = Material.matchMaterial("SHORT_GRASS");
      return current != null ? current : Material.matchMaterial("GRASS");
   }

   private static int integer(YamlConfiguration yaml, String path, int fallback, int min, int max) {
      int value = yaml.getInt(path, fallback);
      if (value >= min && value <= max) {
         return value;
      } else {
         throw new IllegalArgumentException("error.crops:" + path);
      }
   }

   static record Palette(String id, Set<String> biomes, Set<Material> ground, double cactusChance, Map<Season, List<Material>> plants) {
      Palette(String id, Set<String> biomes, Set<Material> ground, double cactusChance, Map<Season, List<Material>> plants) {
         biomes = Set.copyOf(biomes);
         ground = Set.copyOf(ground);
         EnumMap<Season, List<Material>> copy = new EnumMap(Season.class);
         plants.forEach((season, values) -> copy.put(season, List.copyOf(values)));
         plants = Collections.unmodifiableMap(copy);
         this.id = id;
         this.biomes = biomes;
         this.ground = ground;
         this.cactusChance = cactusChance;
         this.plants = plants;
      }

      boolean matches(String biome) {
         if (this.biomes.isEmpty()) {
            return true;
         } else {
            String normalized = biome.toLowerCase(Locale.ROOT);
            String path = normalized.contains(":") ? normalized.substring(normalized.indexOf(58) + 1) : normalized;
            return this.biomes.contains(normalized) || this.biomes.contains(path);
         }
      }
   }
}
