package kinkin.aeternum.farming;

import java.io.File;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.guide.GuideMenu;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

final class FarmingItemRegistry {
   private final NamespacedKey idKey;
   private final Map<String, Definition> items;
   private final LangAdapter lang;
   private final FarmingFoodCatalog foods;
   private boolean models;
   void models(boolean enabled) {
      this.models = enabled;
   }

   boolean models() {
      return this.models;
   }

   private void applyModel(ItemMeta meta, String path) {
      if (this.models) {
         meta.setItemModel(new NamespacedKey("aeternumseasons", "farming/" + path));
      }
   }

   ItemStack visual(FarmingSettings.Plant species, int stage) {
      if (!this.models) {
         return this.create(species.produce(), 1);
      } else {
         ItemStack item = new ItemStack(Material.PAPER);
         ItemMeta meta = item.getItemMeta();
         this.applyModel(meta, "plants/" + species.id() + "_" + stage);
         item.setItemMeta(meta);
         return item;
      }
   }

   FarmingItemRegistry(Plugin plugin, LangAdapter lang, Map<String, Definition> definitions) {
      this(plugin, lang, definitions, FarmingFoodCatalog.empty());
   }

   FarmingItemRegistry(Plugin plugin, LangAdapter lang, Map<String, Definition> definitions, FarmingFoodCatalog foods) {
      this.idKey = new NamespacedKey(plugin, "farming_item_v1");
      this.lang = lang;
      this.items = Map.copyOf(definitions);
      this.foods = foods;
   }

   static Map<String, Definition> load(File file) throws Exception {
      return load(file, Material::isItem);
   }

   static Map<String, Definition> load(File file, Predicate<Material> isItem) throws Exception {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.load(file);
      Map<String, Definition> result = new LinkedHashMap<>();
      Set<String> models = new HashSet<>();
      ConfigurationSection root = yaml.getConfigurationSection("farming.items");
      if (root != null && !root.getKeys(false).isEmpty()) {
         readDefinitions(root, "items", isItem, result, models);
         ConfigurationSection food = yaml.getConfigurationSection("farming.foods.items");
         if (food != null) {
            readDefinitions(food, "foods.items", isItem, result, models);
         }

         return Map.copyOf(result);
      } else {
         throw invalid("items");
      }
   }

   private static void readDefinitions(ConfigurationSection root, String path, Predicate<Material> isItem, Map<String, Definition> result, Set<String> models) {
      for(String id : root.getKeys(false)) {
         if (id.matches("[a-z0-9_]{1,128}") && !result.containsKey(id)) {
            ConfigurationSection section = root.getConfigurationSection(id);
            if (section == null) {
               throw invalid("items." + id);
            }

            String rawMaterial = section.getString("material");
            String name = section.getString("name_key");
            Material material = rawMaterial == null ? null : Material.matchMaterial(rawMaterial);
            if (material != null && isItem.test(material)) {
               if (section.isInt("model") && section.getInt("model") >= 1) {
                  int model = section.getInt("model");
                  String var10001 = material.name();
                  if (!models.add(var10001 + ":" + model)) {
                     throw invalid("items." + id + ".model");
                  }

                  if (name != null && name.matches("[a-z0-9_.]+")) {
                     result.put(id, new Definition(id, material, model, name));
                     continue;
                  }

                  throw invalid("items." + id + ".name_key");
               }

               throw invalid("items." + id + ".model");
            }

            throw invalid("items." + id + ".material");
         }

         throw invalid(path + "." + id);
      }

   }

   ItemStack create(String id, int amount) {
      return this.create(id, amount, this.lang);
   }

   ItemStack create(String id, int amount, LangAdapter displayLanguage) {
      if (amount >= 1 && amount <= this.maximumStack(id)) {
         if ("vanilla:apple".equals(id)) {
            return new ItemStack(Material.APPLE, amount);
         } else {
            Definition definition = (Definition)Objects.requireNonNull((Definition)this.items.get(id), "Unknown farming item");
            ItemStack item = new ItemStack(definition.material(), amount);
            ItemMeta meta = item.getItemMeta();
            meta.displayName(GuideMenu.plain(displayLanguage.text(definition.nameKey())));
            meta.setCustomModelData(definition.model());
            this.applyModel(meta, id);
            meta.getPersistentDataContainer().set(this.idKey, PersistentDataType.STRING, id);
            this.foods.apply(id, meta);
            item.setItemMeta(meta);
            return item;
         }
      } else {
         throw new IllegalArgumentException("Invalid farming item amount");
      }
   }

   int maximumStack(String id) {
      Material material = "vanilla:apple".equals(id) ? Material.APPLE : ((Definition)Objects.requireNonNull((Definition)this.items.get(id), "Unknown farming item")).material();
      return Math.max(1, material.getMaxStackSize());
   }

   boolean matches(ItemStack item, String id) {
      if (item != null && item.getAmount() >= 1) {
         if ("vanilla:apple".equals(id)) {
            return item.getType() == Material.APPLE && this.identity(item).isEmpty();
         } else {
            Definition definition = (Definition)this.items.get(id);
            boolean var4;
            if (definition != null && item.getType() == definition.material()) {
               Optional<String> var10000 = this.identity(item);
               Objects.requireNonNull(id);
               if (var10000.filter(id::equals).isPresent()) {
                  var4 = true;
                  return var4;
               }
            }

            var4 = false;
            return var4;
         }
      } else {
         return false;
      }
   }

   Optional<String> identity(ItemStack item) {
      if (item != null && item.hasItemMeta()) {
         ItemMeta meta = item.getItemMeta();
         return meta == null ? Optional.empty() : Optional.ofNullable((String)meta.getPersistentDataContainer().get(this.idKey, PersistentDataType.STRING));
      } else {
         return Optional.empty();
      }
   }

   Set<String> ids() {
      return this.items.keySet();
   }

   String nameKey(String id) {
      return ((Definition)Objects.requireNonNull((Definition)this.items.get(id), "Unknown farming item")).nameKey();
   }

   private static IllegalArgumentException invalid(String path) {
      return new IllegalArgumentException("error.farming:" + path);
   }

   static record Definition(String id, Material material, int model, String nameKey) {
   }
}
