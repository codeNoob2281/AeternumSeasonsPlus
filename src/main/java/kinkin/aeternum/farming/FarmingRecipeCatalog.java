package kinkin.aeternum.farming;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

final class FarmingRecipeCatalog {
   private FarmingRecipeCatalog() {
   }

   static Map<String, Recipe> load(File file, Map<String, FarmingItemRegistry.Definition> items) throws Exception {
      return load(file, items, Material::isItem);
   }

   static Map<String, Recipe> load(File file, Map<String, FarmingItemRegistry.Definition> items, Predicate<Material> isItem) throws Exception {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.load(file);
      ConfigurationSection root = yaml.getConfigurationSection("farming.recipes");
      if (root == null) {
         return Map.of();
      } else {
         Map<String, Recipe> recipes = new LinkedHashMap();
         Set<String> enabledSignatures = new HashSet();

         for(String id : root.getKeys(false)) {
            if (!id.matches("[a-z0-9_]{1,96}")) {
               throw invalid(id);
            }

            ConfigurationSection section = root.getConfigurationSection(id);
            if (section != null && section.isBoolean("enabled")) {
               String result = section.getString("result");
               if (!items.containsKey(result)) {
                  throw invalid(id + ".result");
               }

               if (section.isInt("amount") && section.getInt("amount") >= 1 && section.getInt("amount") <= 64) {
                  if (!section.isList("ingredients")) {
                     throw invalid(id + ".ingredients");
                  }

                  List<?> raw = section.getList("ingredients");
                  if (raw != null && !raw.isEmpty() && raw.size() <= 9 && !raw.stream().anyMatch((valuex) -> !(valuex instanceof String))) {
                     List<Ingredient> ingredients = new ArrayList<>();

                     for(String value : section.getStringList("ingredients")) {
                        if (!value.startsWith("farm:") || !items.containsKey(value.substring(5))) {
                           if (!value.startsWith("vanilla:")) {
                              throw invalid(id + ".ingredients");
                           }

                           Material material = Material.matchMaterial(value.substring(8));
                           if (material == null || material == Material.AIR || !isItem.test(material)) {
                              throw invalid(id + ".ingredients");
                           }

                           ingredients.add(new Ingredient((String)null, material));
                        } else {
                           ingredients.add(new Ingredient(value.substring(5), (Material)null));
                        }
                     }

                     Recipe recipe = new Recipe(id, section.getBoolean("enabled"), result, section.getInt("amount"), ingredients);
                     if (recipe.enabled() && !enabledSignatures.add(signature(recipe.ingredients()))) {
                        throw invalid(id + ".ingredients");
                     }

                     recipes.put(id, recipe);
                     continue;
                  }

                  throw invalid(id + ".ingredients");
               }

               throw invalid(id + ".amount");
            }

            throw invalid(id + ".enabled");
         }

         return Map.copyOf(recipes);
      }
   }

   static String signature(List<Ingredient> ingredients) {
      return (String)ingredients.stream().map((i) -> i.farming() ? "farm:" + i.farmingId() : "vanilla:" + i.vanilla().name()).sorted().collect(Collectors.joining("\u0000"));
   }

   private static IllegalArgumentException invalid(String path) {
      return new IllegalArgumentException("error.farming:recipes." + path);
   }

   static record Ingredient(String farmingId, Material vanilla) {
      boolean farming() {
         return this.farmingId != null;
      }
   }

   static record Recipe(String id, boolean enabled, String result, int amount, List<Ingredient> ingredients) {
      Recipe(String id, boolean enabled, String result, int amount, List<Ingredient> ingredients) {
         ingredients = List.copyOf(ingredients);
         this.id = id;
         this.enabled = enabled;
         this.result = result;
         this.amount = amount;
         this.ingredients = ingredients;
      }

      boolean square() {
         boolean var1;
         if (this.ingredients.size() == 4) {
            Stream<Ingredient> var10000 = this.ingredients.stream();
            Ingredient var10001 = (Ingredient)this.ingredients.getFirst();
            Objects.requireNonNull(var10001);
            if (var10000.allMatch(var10001::equals)) {
               var1 = true;
               return var1;
            }
         }

         var1 = false;
         return var1;
      }
   }
}
