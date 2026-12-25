package kinkin.aeternum.farming;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.FoodComponent;

final class FarmingFoodCatalog {
   private static final Set EFFECTS = Set.of("speed", "haste", "regeneration", "resistance", "absorption", "jump_boost", "water_breathing");
   private final Map foods;
   private final int bonusCooldownTicks;
   private final double spoilageChance;
   private final int poisonTicks;

   boolean spoils(String id, double roll) {
      return ("tomato".equals(id) || "banana".equals(id)) && roll < this.spoilageChance;
   }

   int poisonTicks() {
      return this.poisonTicks;
   }

   private FarmingFoodCatalog(Map foods, int bonusCooldownTicks, double chance, int ticks) {
      this.spoilageChance = chance;
      this.poisonTicks = ticks;
      this.foods = Map.copyOf(foods);
      this.bonusCooldownTicks = bonusCooldownTicks;
   }

   static FarmingFoodCatalog empty() {
      return new FarmingFoodCatalog(Map.of(), 0, (double)0.0F, 60);
   }

   static FarmingFoodCatalog load(File file) throws Exception {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.load(file);
      ConfigurationSection root = yaml.getConfigurationSection("farming.foods");
      if (root == null) {
         return empty();
      } else if (root.isInt("bonus_cooldown_ticks") && root.getInt("bonus_cooldown_ticks") >= 0 && root.getInt("bonus_cooldown_ticks") <= 72000) {
         ConfigurationSection definitions = root.getConfigurationSection("items");
         if (definitions == null) {
            throw invalid("items");
         } else {
            Map<String, Food> foods = new LinkedHashMap();

            for(String id : definitions.getKeys(false)) {
               ConfigurationSection entry = definitions.getConfigurationSection(id);
               if (entry != null && entry.isInt("nutrition") && entry.getInt("nutrition") >= 0 && entry.getInt("nutrition") <= 20) {
                  if (!entry.isDouble("saturation") && !entry.isInt("saturation")) {
                     throw invalid("items." + id + ".saturation");
                  }

                  double saturation = entry.getDouble("saturation");
                  if (Double.isFinite(saturation) && !(saturation < (double)0.0F) && !(saturation > (double)2.0F)) {
                     if (!entry.isBoolean("always_eat")) {
                        throw invalid("items." + id + ".always_eat");
                     }

                     Effect effect = null;
                     if (entry.contains("effect")) {
                        ConfigurationSection e = entry.getConfigurationSection("effect");
                        if (e == null || !e.isString("type") || !EFFECTS.contains(e.getString("type"))) {
                           throw invalid("items." + id + ".effect.type");
                        }

                        if (!e.isInt("duration_ticks") || e.getInt("duration_ticks") < 1 || e.getInt("duration_ticks") > 12000) {
                           throw invalid("items." + id + ".effect.duration_ticks");
                        }

                        if (!e.isInt("amplifier") || e.getInt("amplifier") < 0 || e.getInt("amplifier") > 1) {
                           throw invalid("items." + id + ".effect.amplifier");
                        }

                        effect = new Effect(e.getString("type"), e.getInt("duration_ticks"), e.getInt("amplifier"));
                     }

                     foods.put(id, new Food(entry.getInt("nutrition"), (float)saturation, entry.getBoolean("always_eat"), effect));
                     continue;
                  }

                  throw invalid("items." + id + ".saturation");
               }

               throw invalid("items." + id + ".nutrition");
            }

            double chance = (double)0.0F;
            int ticks = 60;
            if (root.contains("spoilage")) {
               Object var9 = root.get("spoilage.chance");
               if (!(var9 instanceof Number)) {
                  throw invalid("spoilage.chance");
               }

               Number value = (Number)var9;
               if (!Double.isFinite(value.doubleValue()) || value.doubleValue() < (double)0.0F || value.doubleValue() > (double)1.0F) {
                  throw invalid("spoilage.chance");
               }

               chance = value.doubleValue();
               ticks = root.getInt("spoilage.duration_ticks");
               if (!root.isInt("spoilage.duration_ticks") || ticks < 1 || ticks > 1200) {
                  throw invalid("spoilage.duration_ticks");
               }
            }

            return new FarmingFoodCatalog(foods, root.getInt("bonus_cooldown_ticks"), chance, ticks);
         }
      } else {
         throw invalid("bonus_cooldown_ticks");
      }
   }

   void apply(String id, ItemMeta meta) {
      Food food = (Food)this.foods.get(id);
      if (food != null) {
         FoodComponent component = meta.getFood();
         component.setNutrition(food.nutrition());
         component.setSaturation(food.saturation());
         component.setCanAlwaysEat(food.alwaysEat());
         meta.setFood(component);
      }
   }

   Food get(String id) {
      return (Food)this.foods.get(id);
   }

   Set ids() {
      return this.foods.keySet();
   }

   int bonusCooldownTicks() {
      return this.bonusCooldownTicks;
   }

   private static IllegalArgumentException invalid(String path) {
      return new IllegalArgumentException("error.farming:foods." + path);
   }

   static record Effect(String type, int durationTicks, int amplifier) {
   }

   static record Food(int nutrition, float saturation, boolean alwaysEat, Effect effect) {
   }
}
