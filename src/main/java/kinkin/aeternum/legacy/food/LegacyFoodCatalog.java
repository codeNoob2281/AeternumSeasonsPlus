package kinkin.aeternum.legacy.food;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.datacomponent.item.consumable.ItemUseAnimation;
import kinkin.aeternum.AeternumSeasonsPlugin;
import kinkin.aeternum.calendar.Season;
import kinkin.aeternum.lang.LanguageManager;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.FoodComponent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 旧版季节食物目录（legacy 兼容层）。
 *
 * <p>保存上一代“季节食物”系统仍在使用的物品原型与 8 条硬编码工作台配方：番茄、洋葱、水稻
 * 3 种食材，以及 8 道旧菜（tomato_salad、vegetable_bread、meat_sandwich、beef_rice_stew、
 * coffee、herbal_tea、energy_drink、hot_chocolate）。物品以 {@code food_id} 持久化标签识别，
 * 并使用 2301–2313 的 CustomModelData 对应旧材质包模型。</p>
 *
 * <p>新农业模块（{@code farming}）接管了作物种植与生长；旧目录只保留“合成、食用、展示”的
 * 兼容能力，不再读写 {@code seasonfoods_crops.yml}，也不管理任何作物外观。目录本身无状态，
 * 事件响应由 {@link LegacyFoodListener} 负责。</p>
 */
public final class LegacyFoodCatalog {
    public static final String ID_TOMATO = "tomato";
    public static final String ID_ONION = "onion";
    public static final String ID_RICE = "rice";
    private static final String ID_TOMATO_SALAD = "tomato_salad";
    private static final String ID_VEGETABLE_BREAD = "vegetable_bread";
    private static final String ID_MEAT_SANDWICH = "meat_sandwich";
    private static final String ID_BEEF_RICE_STEW = "beef_rice_stew";
    private static final String ID_COFFEE = "coffee";
    private static final String ID_HERBAL_TEA = "herbal_tea";
    private static final String ID_ENERGY_DRINK = "energy_drink";
    private static final String ID_HOT_CHOCOLATE = "hot_chocolate";
    private static final int CMD_TOMATO = 2301;
    private static final int CMD_ONION = 2302;
    private static final int CMD_RICE = 2303;
    private static final int CMD_TOMATO_SALAD = 2304;
    private static final int CMD_VEGETABLE_BREAD = 2305;
    private static final int CMD_MEAT_SANDWICH = 2306;
    private static final int CMD_BEEF_RICE_STEW = 2307;
    private static final int CMD_COFFEE = 2310;
    private static final int CMD_HERBAL_TEA = 2311;
    private static final int CMD_ENERGY_DRINK = 2312;
    private static final int CMD_HOT_CHOCOLATE = 2313;
    private static final int CROP_BUNDLE_SEED_AMOUNT = 16;
    private static final Map<String, DishDefinition> DISH_DEFINITIONS = createDishDefinitions();
    private static final Set<String> DISH_IDS = DISH_DEFINITIONS.keySet();
    private static final Map<String, EnumSet<Season>> GROWTH_SEASONS = createGrowthSeasons();

    private final AeternumSeasonsPlugin plugin;
    private final LanguageManager lang;
    private final NamespacedKey foodIdKey;
    private final Map<String, EnumSet<Season>> growthSeasons = GROWTH_SEASONS;
    private ItemStack tomatoProto;
    private ItemStack onionProto;
    private ItemStack riceProto;

    public LegacyFoodCatalog(AeternumSeasonsPlugin plugin, LanguageManager lang) {
        this.plugin = plugin;
        this.lang = lang;
        this.foodIdKey = new NamespacedKey(plugin, "food_id");
        this.buildIngredientPrototypes();
    }

    /**
     * 登记全部旧版季节菜肴的底材与自定义模型数据；顺序即“季节食物包”中的排列顺序。
     */
    private static Map<String, DishDefinition> createDishDefinitions() {
        Map<String, DishDefinition> definitions = new LinkedHashMap<>();
        definitions.put(ID_TOMATO_SALAD, new DishDefinition(Material.MUSHROOM_STEW, CMD_TOMATO_SALAD));
        definitions.put(ID_VEGETABLE_BREAD, new DishDefinition(Material.BREAD, CMD_VEGETABLE_BREAD));
        definitions.put(ID_MEAT_SANDWICH, new DishDefinition(Material.BREAD, CMD_MEAT_SANDWICH));
        definitions.put(ID_BEEF_RICE_STEW, new DishDefinition(Material.RABBIT_STEW, CMD_BEEF_RICE_STEW));
        definitions.put(ID_COFFEE, new DishDefinition(Material.HONEY_BOTTLE, CMD_COFFEE));
        definitions.put(ID_HERBAL_TEA, new DishDefinition(Material.HONEY_BOTTLE, CMD_HERBAL_TEA));
        definitions.put(ID_ENERGY_DRINK, new DishDefinition(Material.HONEY_BOTTLE, CMD_ENERGY_DRINK));
        definitions.put(ID_HOT_CHOCOLATE, new DishDefinition(Material.HONEY_BOTTLE, CMD_HOT_CHOCOLATE));
        return Collections.unmodifiableMap(definitions);
    }

    /**
     * 旧版 3 种食材的“生长季节”提示数据（仅用于物品 lore，不代表当前 farming 物种规则）。
     */
    private static Map<String, EnumSet<Season>> createGrowthSeasons() {
        Map<String, EnumSet<Season>> seasons = new LinkedHashMap<>();
        seasons.put(ID_TOMATO, EnumSet.of(Season.SUMMER, Season.AUTUMN));
        seasons.put(ID_ONION, EnumSet.of(Season.SPRING, Season.SUMMER));
        seasons.put(ID_RICE, EnumSet.of(Season.SPRING, Season.SUMMER, Season.AUTUMN));
        return Collections.unmodifiableMap(seasons);
    }

    /**
     * 构建 3 种食材的原型：旧版名称、lore、CustomModelData 与 {@code food_id} 标签。
     */
    private void buildIngredientPrototypes() {
        this.tomatoProto = this.buildIngredient(ID_TOMATO, Material.BEETROOT_SEEDS, CMD_TOMATO);
        this.onionProto = this.buildIngredient(ID_ONION, Material.WHEAT_SEEDS, CMD_ONION);
        this.riceProto = this.buildIngredient(ID_RICE, Material.BEETROOT_SEEDS, CMD_RICE);
    }

    /**
     * 以基础材料为模板构建一种自定义食材（番茄/洋葱/水稻）的原型物品。
     */
    private ItemStack buildIngredient(String id, Material base, int cmd) {
        ItemStack item = new ItemStack(base);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return item;
        }
        String baseKey = "items.food." + id;
        meta.setDisplayName(this.lang.trServer(baseKey + ".name"));
        List<String> lore = new ArrayList<>();
        lore.add(this.lang.trServer(baseKey + ".lore_1"));
        lore.add(this.lang.trServer(baseKey + ".lore_2"));
        this.appendGrowthLore(null, lore, id);
        meta.setLore(lore);
        meta.setCustomModelData(cmd);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(this.foodIdKey, PersistentDataType.STRING, id);
        if (ID_TOMATO.equals(id)) {
            this.configureTomatoFood(meta);
        }
        item.setItemMeta(meta);
        if (ID_TOMATO.equals(id)) {
            this.configurePaperConsumable(item);
        }
        return item;
    }

    /**
     * 旧版番茄可生吃：2 点饥饿、0.1 饱和度。
     */
    private void configureTomatoFood(ItemMeta meta) {
        FoodComponent food = meta.getFood();
        food.setNutrition(2);
        food.setSaturation(0.1F);
        meta.setFood(food);
    }

    /**
     * 旧版番茄的食用时长固定为 1.6 秒、动画为 EAT（直接使用 Paper 26.4 的 CONSUMABLE 数据组件）。
     */
    private void configurePaperConsumable(ItemStack item) {
        Consumable consumable = Consumable.consumable()
                .consumeSeconds(1.6F)
                .animation(ItemUseAnimation.EAT)
                .build();
        item.setData(DataComponentTypes.CONSUMABLE, consumable);
    }

    /**
     * 向物品 lore 追加“生长季节”一行；传入玩家时使用玩家语言，否则使用服务端默认语言。
     */
    private void appendGrowthLore(Player player, List<String> lore, String cropId) {
        EnumSet<Season> seasons = this.growthSeasons.get(cropId);
        if (seasons != null && !seasons.isEmpty() && lore != null) {
            String seasonsText = seasons.stream()
                    .map(season -> player != null ? this.lang.tr(player, "season." + season.name()) : this.lang.trServer("season." + season.name()))
                    .collect(Collectors.joining(", "));
            String template = player != null ? this.lang.tr(player, "items.food.grows_in") : this.lang.trServer("items.food.grows_in");
            String line = template.replace("{seasons}", seasonsText);
            if (!lore.contains(line)) {
                lore.add(line);
            }
        }
    }

    /**
     * 构建“特殊作物包”收纳袋：内含番茄、洋葱、稻米种子各 {@value #CROP_BUNDLE_SEED_AMOUNT} 个。
     */
    public ItemStack createCropBundle(Player player) {
        ItemStack bundle = new ItemStack(Material.BUNDLE);
        BundleMeta meta = (BundleMeta) bundle.getItemMeta();
        if (meta == null) {
            return bundle;
        }
        meta.setDisplayName(this.lang.tr(player, "items.bundle.crop_bundle.name"));
        meta.addItem(this.createIngredient(ID_TOMATO, player, CROP_BUNDLE_SEED_AMOUNT));
        meta.addItem(this.createIngredient(ID_ONION, player, CROP_BUNDLE_SEED_AMOUNT));
        meta.addItem(this.createIngredient(ID_RICE, player, CROP_BUNDLE_SEED_AMOUNT));
        bundle.setItemMeta(meta);
        return bundle;
    }

    /**
     * 构建“季节食物包”收纳袋：内含全部旧版季节菜肴各 1 份。
     *
     * <p>菜肴中的炖菜与饮品为低堆叠上限物品，整包重量会超过原版收纳袋的常规上限；
     * 这里直接写入内容列表，玩家仍可正常查看与逐个取出。</p>
     */
    public ItemStack createFoodBundle(Player player) {
        ItemStack bundle = new ItemStack(Material.BUNDLE);
        BundleMeta meta = (BundleMeta) bundle.getItemMeta();
        if (meta == null) {
            return bundle;
        }
        meta.setDisplayName(this.lang.tr(player, "items.bundle.food_bundle.name"));
        for (String dishId : DISH_DEFINITIONS.keySet()) {
            meta.addItem(this.createDish(dishId, player));
        }
        bundle.setItemMeta(meta);
        return bundle;
    }

    /**
     * 构建指定食材（番茄/洋葱/稻米）的本地化物品；未知 ID 或原型尚未构建时返回 {@code null}。
     */
    private ItemStack createIngredient(String cropId, Player player, int amount) {
        ItemStack prototype = switch (cropId) {
            case ID_TOMATO -> this.tomatoProto;
            case ID_ONION -> this.onionProto;
            case ID_RICE -> this.riceProto;
            default -> null;
        };
        if (prototype == null) {
            return null;
        }
        ItemStack drop = prototype.clone();
        drop.setAmount(Math.max(1, amount));
        this.applyFoodLocalization(player, drop, cropId);
        return drop;
    }

    /**
     * 构建指定旧版季节菜肴；{@code player} 为 {@code null} 时使用服务端默认语言，否则按该玩家语言本地化。
     */
    private ItemStack createDish(String id, Player player) {
        DishDefinition definition = DISH_DEFINITIONS.get(id);
        if (definition == null) {
            return null;
        }
        ItemStack item = this.buildDishBase(id, definition.material(), definition.customModelData());
        if (player != null) {
            this.applyDishLocalization(player, item, id);
        }
        return item;
    }

    /**
     * 构建菜肴原型物品：写入本地化名称、lore、自定义模型数据与食物 ID。
     */
    private ItemStack buildDishBase(String id, Material base, int cmd) {
        ItemStack item = new ItemStack(base);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return item;
        }
        String baseKey = "items.food." + id;
        meta.setDisplayName(this.lang.trServer(baseKey + ".name"));
        meta.setLore(Arrays.asList(this.lang.trServer(baseKey + ".lore_1"), this.lang.trServer(baseKey + ".lore_2")));
        meta.setCustomModelData(cmd);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(this.foodIdKey, PersistentDataType.STRING, id);
        item.setItemMeta(meta);
        return item;
    }

    /**
     * 读取物品的 {@code food_id} 持久化标签；不是旧版食物时返回 {@code null}。
     */
    String getFoodId(ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return null;
        }
        return meta.getPersistentDataContainer().get(this.foodIdKey, PersistentDataType.STRING);
    }

    /**
     * 判断给定 ID 是否为 8 道旧版菜肴之一。
     */
    boolean isDishId(String foodId) {
        return foodId != null && DISH_IDS.contains(foodId);
    }

    /**
     * 对菜肴物品应用针对指定玩家的本地化名称与 lore（会清除诱饵附魔）。
     */
    void applyDishLocalization(Player player, ItemStack item, String foodId) {
        if (foodId == null || item == null || !DISH_IDS.contains(foodId) || !item.hasItemMeta()) {
            return;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.removeEnchant(Enchantment.LURE);
        String baseKey = "items.food." + foodId;
        meta.setDisplayName(this.lang.tr(player, baseKey + ".name"));
        meta.setLore(Arrays.asList(this.lang.tr(player, baseKey + ".lore_1"), this.lang.tr(player, baseKey + ".lore_2")));
        item.setItemMeta(meta);
    }

    /**
     * 对物品应用食物本地化（名称与 lore，含生长季节）；传入玩家用其语言，否则用服务端默认语言。
     */
    void applyFoodLocalization(Player player, ItemStack item, String foodId) {
        if (item == null || foodId == null) {
            return;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return;
        }
        if (this.isIngredientId(foodId)) {
            meta.removeEnchant(Enchantment.LURE);
        }
        String baseKey = "items.food." + foodId;
        String name = player != null ? this.lang.tr(player, baseKey + ".name") : this.lang.trServer(baseKey + ".name");
        String lore1 = player != null ? this.lang.tr(player, baseKey + ".lore_1") : this.lang.trServer(baseKey + ".lore_1");
        String lore2 = player != null ? this.lang.tr(player, baseKey + ".lore_2") : this.lang.trServer(baseKey + ".lore_2");
        meta.setDisplayName(name);
        List<String> lore = new ArrayList<>();
        lore.add(lore1);
        lore.add(lore2);
        this.appendGrowthLore(player, lore, foodId);
        meta.setLore(lore);
        item.setItemMeta(meta);
    }

    /**
     * 判断是否为旧版自定义食材 ID（番茄/洋葱/水稻）。
     */
    private boolean isIngredientId(String foodId) {
        return ID_TOMATO.equals(foodId) || ID_ONION.equals(foodId) || ID_RICE.equals(foodId);
    }

    /**
     * 判断是否为旧版自定义食物 ID（食材或菜肴）。
     */
    private boolean isFoodId(String foodId) {
        return this.isIngredientId(foodId) || DISH_IDS.contains(foodId);
    }

    /**
     * 清除玩家背包内旧版食物上的诱饵附魔（发光）标记，并补全番茄的食用组件。
     */
    void removeFoodGlint(Player player) {
        for (ItemStack item : player.getInventory().getContents()) {
            if (item == null) {
                continue;
            }
            String foodId = this.getFoodId(item);
            if (!this.isFoodId(foodId)) {
                continue;
            }
            ItemMeta meta = item.getItemMeta();
            if (meta == null) {
                continue;
            }
            boolean changed = false;
            if (meta.hasEnchant(Enchantment.LURE)) {
                meta.removeEnchant(Enchantment.LURE);
                changed = true;
            }
            if (ID_TOMATO.equals(foodId)) {
                this.configureTomatoFood(meta);
                changed = true;
            }
            if (changed) {
                item.setItemMeta(meta);
                if (ID_TOMATO.equals(foodId)) {
                    this.configurePaperConsumable(item);
                }
            }
        }
    }

    /**
     * 注册 8 条旧版菜肴的工作台配方（无序/有序）。
     *
     * <p>配方键使用 {@code new NamespacedKey(plugin, dishId)}，与 farming 模块的
     * {@code farming_food_<id>} 键互不冲突，可安全并存。</p>
     */
    void registerRecipes() {
        ItemStack tomatoSalad = this.createDish(ID_TOMATO_SALAD, null);
        NamespacedKey saladKey = new NamespacedKey(this.plugin, "tomato_salad");
        ShapelessRecipe saladRecipe = new ShapelessRecipe(saladKey, tomatoSalad);
        saladRecipe.addIngredient(Material.BEETROOT_SEEDS);
        saladRecipe.addIngredient(Material.BEETROOT_SEEDS);
        saladRecipe.addIngredient(Material.BOWL);
        Bukkit.addRecipe(saladRecipe);
        ItemStack vegBread = this.createDish(ID_VEGETABLE_BREAD, null);
        NamespacedKey vegKey = new NamespacedKey(this.plugin, "vegetable_bread");
        ShapedRecipe vegRecipe = new ShapedRecipe(vegKey, vegBread);
        vegRecipe.shape(new String[]{" T ", "BO ", "   "});
        vegRecipe.setIngredient('B', Material.BREAD);
        vegRecipe.setIngredient('T', Material.BEETROOT_SEEDS);
        vegRecipe.setIngredient('O', Material.WHEAT_SEEDS);
        Bukkit.addRecipe(vegRecipe);
        ItemStack meatSandwich = this.createDish(ID_MEAT_SANDWICH, null);
        NamespacedKey sandwichKey = new NamespacedKey(this.plugin, "meat_sandwich");
        ShapelessRecipe sandwichRecipe = new ShapelessRecipe(sandwichKey, meatSandwich);
        sandwichRecipe.addIngredient(Material.BREAD);
        sandwichRecipe.addIngredient(new RecipeChoice.MaterialChoice(new Material[]{Material.COOKED_BEEF, Material.COOKED_MUTTON, Material.COOKED_PORKCHOP, Material.COOKED_CHICKEN, Material.COOKED_RABBIT, Material.COOKED_SALMON, Material.COOKED_COD}));
        sandwichRecipe.addIngredient(Material.BEETROOT_SEEDS);
        sandwichRecipe.addIngredient(Material.WHEAT_SEEDS);
        Bukkit.addRecipe(sandwichRecipe);
        ItemStack beefRiceStew = this.createDish(ID_BEEF_RICE_STEW, null);
        NamespacedKey stewKey = new NamespacedKey(this.plugin, "beef_rice_stew");
        ShapelessRecipe stewRecipe = new ShapelessRecipe(stewKey, beefRiceStew);
        stewRecipe.addIngredient(Material.BOWL);
        stewRecipe.addIngredient(new RecipeChoice.MaterialChoice(new Material[]{Material.COOKED_BEEF, Material.COOKED_MUTTON, Material.COOKED_PORKCHOP, Material.COOKED_CHICKEN}));
        stewRecipe.addIngredient(Material.BEETROOT_SEEDS);
        Bukkit.addRecipe(stewRecipe);
        ItemStack coffee = this.createDish(ID_COFFEE, null);
        NamespacedKey coffeeKey = new NamespacedKey(this.plugin, "coffee");
        ShapelessRecipe coffeeRecipe = new ShapelessRecipe(coffeeKey, coffee);
        coffeeRecipe.addIngredient(Material.GLASS_BOTTLE);
        coffeeRecipe.addIngredient(Material.COCOA_BEANS);
        coffeeRecipe.addIngredient(Material.SUGAR);
        Bukkit.addRecipe(coffeeRecipe);
        ItemStack herbalTea = this.createDish(ID_HERBAL_TEA, null);
        NamespacedKey teaKey = new NamespacedKey(this.plugin, "herbal_tea");
        ShapelessRecipe teaRecipe = new ShapelessRecipe(teaKey, herbalTea);
        teaRecipe.addIngredient(Material.GLASS_BOTTLE);
        teaRecipe.addIngredient(new RecipeChoice.MaterialChoice(new Material[]{Material.DANDELION, Material.POPPY, Material.AZURE_BLUET, Material.BLUE_ORCHID, Material.ALLIUM, Material.CORNFLOWER, Material.OXEYE_DAISY}));
        Bukkit.addRecipe(teaRecipe);
        ItemStack energyDrink = this.createDish(ID_ENERGY_DRINK, null);
        NamespacedKey energyKey = new NamespacedKey(this.plugin, "energy_drink");
        ShapelessRecipe energyRecipe = new ShapelessRecipe(energyKey, energyDrink);
        energyRecipe.addIngredient(Material.GLASS_BOTTLE);
        energyRecipe.addIngredient(Material.SUGAR);
        energyRecipe.addIngredient(Material.REDSTONE);
        energyRecipe.addIngredient(Material.GLOWSTONE_DUST);
        Bukkit.addRecipe(energyRecipe);
        ItemStack hotChocolate = this.createDish(ID_HOT_CHOCOLATE, null);
        NamespacedKey chocoKey = new NamespacedKey(this.plugin, "hot_chocolate");
        ShapelessRecipe chocoRecipe = new ShapelessRecipe(chocoKey, hotChocolate);
        chocoRecipe.addIngredient(Material.GLASS_BOTTLE);
        chocoRecipe.addIngredient(Material.COCOA_BEANS);
        chocoRecipe.addIngredient(Material.MILK_BUCKET);
        Bukkit.addRecipe(chocoRecipe);
    }

    /**
     * 移除 8 条旧版菜肴配方。
     */
    void removeRecipes() {
        for (String key : DISH_DEFINITIONS.keySet()) {
            Bukkit.removeRecipe(new NamespacedKey(this.plugin, key));
        }
    }

    /**
     * 旧版季节菜肴定义：物品底材与 CustomModelData。
     */
    private record DishDefinition(Material material, int customModelData) {
    }
}
