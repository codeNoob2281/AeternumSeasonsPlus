package kinkin.aeternum.farming;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import kinkin.aeternum.farming.adapter.LangAdapter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

final class FarmingRecipeService {
   private final Plugin plugin;
   private final LangAdapter lang;
   private final FarmingItemRegistry items;
   private final Map<String, FarmingRecipeCatalog.Recipe> recipes;
   private final Set<NamespacedKey> registered = ConcurrentHashMap.newKeySet();

   FarmingRecipeService(Plugin plugin, LangAdapter lang, FarmingItemRegistry items, Map<String, FarmingRecipeCatalog.Recipe> recipes) {
      this.plugin = plugin;
      this.lang = lang;
      this.items = items;
      this.recipes = recipes;
   }

   boolean registered(String id) {
      return this.registered.contains(new NamespacedKey(this.plugin, "farming_food_" + id));
   }

   void start() {
      List<LangAdapter> languages = this.recipeLanguages();

      for(FarmingRecipeCatalog.Recipe definition : this.recipes.values()) {
         if (definition.enabled()) {
            if (definition.amount() > this.items.maximumStack(definition.result())) {
               throw new IllegalArgumentException("error.farming:recipes." + definition.id() + ".amount");
            }

            NamespacedKey key = new NamespacedKey(this.plugin, "farming_food_" + definition.id());
            ArrayList<RecipeChoice> ingredients = new ArrayList();
            ItemStack result = this.items.create(definition.result(), definition.amount());
            this.localizeResultName(result, definition.result());

            for(FarmingRecipeCatalog.Ingredient ingredient : definition.ingredients()) {
               if (ingredient.farming()) {
                  List<ItemStack> choices = new ArrayList();
                  choices.add(this.items.create(ingredient.farmingId(), 1));

                  for(LangAdapter language : languages) {
                     if (language.has(this.items.nameKey(ingredient.farmingId()))) {
                        ItemStack candidate = this.items.create(ingredient.farmingId(), 1, language);
                        Stream<ItemStack> var10000 = choices.stream();
                        Objects.requireNonNull(candidate);
                        if (var10000.noneMatch(candidate::isSimilar)) {
                           choices.add(candidate);
                        }
                     }
                  }

                  ingredients.add(new RecipeChoice.ExactChoice(choices));
               } else {
                  ingredients.add(new RecipeChoice.ExactChoice(new ItemStack(ingredient.vanilla())));
               }
            }

            Recipe recipe;
            if (!definition.square() && !ordered()) {
               ShapelessRecipe shapeless = new ShapelessRecipe(key, result);
               Objects.requireNonNull(shapeless);
               ingredients.forEach(shapeless::addIngredient);
               recipe = shapeless;
            } else {
               ShapedRecipe shaped = new ShapedRecipe(key, result);
               int width = definition.square() ? 2 : Math.min(3, ingredients.size());
               String[] rows = new String[(ingredients.size() + width - 1) / width];
               String pattern = "ABCDEFGHI".substring(0, ingredients.size()) + "  ";

               for(int i = 0; i < rows.length; ++i) {
                  rows[i] = pattern.substring(i * width, i * width + width);
               }

               shaped.shape(rows);

               for(int i = 0; i < ingredients.size(); ++i) {
                  shaped.setIngredient((char)(65 + i), (RecipeChoice)ingredients.get(i));
               }

               recipe = shaped;
            }

            if (Bukkit.addRecipe(recipe)) {
               this.registered.add(key);
            } else {
               this.plugin.getLogger().warning(this.lang.text("farming.log.recipe_conflict", Map.of("recipe", definition.id())));
            }
         }
      }

   }

   static boolean ordered() {
      try {
         Class.forName("io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler");
         return false;
      } catch (ClassNotFoundException var1) {
         return true;
      }
   }

   /**
    * 原版配方书/合成表里的产物名来自注册时固定的 ItemStack，不能走逐玩家 tr()；
    * 改用 TranslatableComponent（对应的键在 farming 资源包 lang 文件里提供 zh_cn/en_us 两种译文），
    * 由客户端按自身语言渲染，并显式关闭默认斜体。
    */
   private void localizeResultName(ItemStack result, String id) {
      ItemMeta meta = result.getItemMeta();
      if (meta != null) {
         String nameKey = this.items.nameKey(id);
         meta.displayName(Component.translatable(nameKey).fallback(this.lang.text(nameKey)).decoration(TextDecoration.ITALIC, false));
         result.setItemMeta(meta);
      }
   }

   void stop() {
      for(NamespacedKey key : this.registered) {
         Bukkit.removeRecipe(key);
      }

      this.registered.clear();
   }

   private List<LangAdapter> recipeLanguages() {
      List<LangAdapter> out = new ArrayList<>();

      for(String locale : List.of("en_US", "es_MX")) {
         File file = new File(this.plugin.getDataFolder(), "lang/" + locale + ".yml");
         if (file.isFile()) {
            try {
               out.add(new LangAdapter(file));
            } catch (Exception error) {
               this.plugin.getLogger().warning(this.lang.text("farming.log.language_unavailable", Map.of("language", locale, "reason", String.valueOf(error.getMessage()))));
            }
         }
      }

      return out;
   }
}
