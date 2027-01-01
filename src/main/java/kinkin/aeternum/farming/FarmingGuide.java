package kinkin.aeternum.farming;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import kinkin.aeternum.calendar.Season;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.guide.GuideMenu;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * 农业指南菜单的数据与交互编排。
 *
 * <p>从 {@link FarmingSettings}、{@link FarmingRecipeCatalog} 与 {@link FarmingFoodCatalog} 读取植物、
 * 配方和食物信息，生成指南总览、菜品分页与配方详情三种 {@link GuideMenu}。所有文案都经
 * {@link LangAdapter#withViewer} 按当前查看者的客户端语言渲染；配方是否展示还取决于
 * {@link FarmingRecipeService} 的实际注册结果（由 {@link #bind} 注入），避免展示未成功注册的配方。</p>
 */
final class FarmingGuide {
    private final LangAdapter lang;
    private final FarmingSettings settings;
    private final FarmingItemRegistry items;
    private final FarmingFoodCatalog foods;
    private final List<FarmingRecipeCatalog.Recipe> recipes;
    private boolean greenhouse = true;
    private Predicate<String> registered = id -> true;

    FarmingGuide(LangAdapter lang, FarmingSettings settings, FarmingItemRegistry items, FarmingFoodCatalog foods, Map<String, FarmingRecipeCatalog.Recipe> recipes) {
        this.lang = lang;
        this.settings = settings;
        this.items = items;
        this.foods = foods;
        this.recipes = recipes.values().stream()
                .filter(FarmingRecipeCatalog.Recipe::enabled)
                .sorted(Comparator.comparing(FarmingRecipeCatalog.Recipe::id))
                .toList();
    }

    /**
     * 注入配方注册状态并同步温室可用性；未注入前默认所有已启用配方都已注册、温室可用。
     */
    void bind(FarmingRecipeService service, boolean hasGreenhouse) {
        this.registered = service::registered;
        this.greenhouse = hasGreenhouse;
    }

    void open(Player player, Runnable home) {
        LangAdapter.withViewer(player, () -> this.openMenu(player, home));
    }

    private void openMenu(Player player, Runnable home) {
        GuideMenu menu = new GuideMenu(this.lang, this.lang.text("farming.guide.title"), 54);
        Inventory inventory = menu.getInventory();
        List<FarmingSettings.Plant> plants = this.settings.plants().values().stream()
                .filter(FarmingSettings.Plant::enabled)
                .sorted(Comparator.comparing(FarmingSettings.Plant::id))
                .toList();
        int slot = 1;

        // 第一行放种子、第二行放对应产物，最多展示 8 种植物。
        for (FarmingSettings.Plant plant : plants) {
            if (slot >= 9) {
                break;
            }

            List<String> lore = this.plantLore(plant);
            inventory.setItem(slot, this.icon(plant.seed(), 1, lore));
            inventory.setItem(slot + 9, this.icon(plant.produce(), 1, lore));
            slot++;
        }

        List<FarmingRecipeCatalog.Recipe> active = this.activeRecipes();
        if (active.size() > 27) {
            menu.put(26, GuideMenu.icon(Material.CRAFTING_TABLE, this.lang.text("guide.more")), () -> this.dishes(player, home, 0));
        }

        slot = 27;
        for (FarmingRecipeCatalog.Recipe recipe : active) {
            if (slot >= inventory.getSize()) {
                break;
            }

            menu.put(slot++, this.icon(recipe.result(), recipe.amount(), this.recipeLore(recipe)), () -> this.detail(player, recipe, () -> this.open(player, home)));
        }

        menu.show(player);
    }

    private List<FarmingRecipeCatalog.Recipe> activeRecipes() {
        return this.recipes.stream().filter(recipe -> this.registered.test(recipe.id())).toList();
    }

    private void dishes(Player player, Runnable home, int page) {
        LangAdapter.withViewer(player, () -> this.dishesMenu(player, home, page));
    }

    private void dishesMenu(Player player, Runnable home, int page) {
        List<GuideMenu.Card> cards = this.activeRecipes().stream()
                .map(recipe -> new GuideMenu.Card(
                        this.icon(recipe.result(), recipe.amount(), this.recipeLore(recipe)),
                        () -> this.detail(player, recipe, () -> this.dishes(player, home, page))))
                .toList();
        GuideMenu.page(player, this.lang, this.lang.text("farming.guide.title"), cards, page,
                next -> this.dishes(player, home, next), () -> this.open(player, home));
    }

    private void detail(Player player, FarmingRecipeCatalog.Recipe recipe, Runnable back) {
        LangAdapter.withViewer(player, () -> this.detailMenu(player, recipe, back));
    }

    private void detailMenu(Player player, FarmingRecipeCatalog.Recipe recipe, Runnable back) {
        if (!this.registered.test(recipe.id())) {
            back.run();
            return;
        }

        List<String> lore = this.recipeLore(recipe);
        GuideMenu menu = GuideMenu.recipe(this.lang, this.icon(recipe.result(), recipe.amount(), lore), lore.getFirst(), back);
        int width = recipe.square() ? 2 : 3;

        for (int i = 0; i < recipe.ingredients().size(); i++) {
            FarmingRecipeCatalog.Ingredient ingredient = recipe.ingredients().get(i);
            ItemStack stack = ingredient.farming() ? this.items.create(ingredient.farmingId(), 1) : new ItemStack(ingredient.vanilla());
            menu.put(GuideMenu.gridSlot(i / width * 3 + i % width), stack, null);
        }

        menu.show(player);
    }

    private ItemStack icon(String id, int amount, List<String> lore) {
        ItemStack icon = this.items.create(id, amount);
        ItemMeta meta = icon.getItemMeta();
        meta.displayName(GuideMenu.plain(this.name(id)));
        meta.setLore(lore);
        icon.setItemMeta(meta);
        return icon;
    }

    private String name(String id) {
        return id.equals("vanilla:apple") ? this.lang.text("farming.guide.vanilla.APPLE") : this.lang.text(this.items.nameKey(id));
    }

    private String seasons(Set<Season> seasons) {
        return seasons.stream()
                .sorted()
                .map(season -> this.lang.text("season." + season))
                .collect(Collectors.joining(this.lang.text("crop.lore.separator")));
    }

    private String label(String family, String id) {
        String key = "farming.guide." + family + "." + id;
        return this.lang.has(key) ? this.lang.text(key) : id;
    }

    List<String> plantLore(FarmingSettings.Plant plant) {
        List<String> lore = new ArrayList<>();
        String kind = plant.kind().name();
        if (this.settings.naturalEnabled() && plant.naturalChance() > 0.0 && plant.maxPerChunk() > 0) {
            String source = "farming.guide.source." + plant.id();
            lore.add(this.lang.text(this.lang.has(source) ? source : "farming.guide.wild"));
            List<String> biomes = plant.biomes().stream()
                    .sorted()
                    .map(biome -> this.label("biome", biome.replace("minecraft:", "")))
                    .toList();

            // 生物群系每行最多列出三个，避免单行 lore 过长。
            for (int i = 0; i < biomes.size(); i += 3) {
                lore.add(this.lang.text("farming.guide.biomes", Map.of("values", String.join(this.lang.text("crop.lore.separator"), biomes.subList(i, Math.min(i + 3, biomes.size()))))));
            }
        }

        this.settings.loot.forEach((lootSource, pool) -> {
            if (pool.species().contains(plant)) {
                lore.add(this.lang.text("farming.guide.loot_" + lootSource));
            }
        });

        for (FarmingRecipeCatalog.Recipe recipe : this.activeRecipes()) {
            if (recipe.result().equals(plant.seed())) {
                lore.addAll(this.recipeLore(recipe));
            }
        }

        lore.add(this.lang.text("farming.guide.plant." + kind));
        lore.add(this.lang.text("farming.guide.grows", Map.of("values", this.seasons(plant.seasons()))));
        if (!plant.flowerSeasons().isEmpty()) {
            lore.add(this.lang.text("farming.guide.flowers", Map.of("values", this.seasons(plant.flowerSeasons()))));
        }

        lore.add(this.lang.text("farming.guide.ripe", Map.of("values", this.seasons(plant.fruitSeasons()))));
        if (this.greenhouse) {
            lore.add(this.lang.text("farming.guide.glass"));
        }

        if (plant.kind() == FarmingSettings.Kind.TREE_FRUIT) {
            lore.add(this.lang.text("farming.guide.fertilize_tree"));
            lore.add(this.lang.text("farming.guide.tree"));
        } else if (plant.kind() == FarmingSettings.Kind.VINE && plant.reusable()) {
            lore.add(this.lang.text("farming.guide.pick_vine"));
        } else {
            lore.add(this.lang.text("farming.guide." + (plant.reusable() ? "pick" : "break")));
        }

        FarmingYield.Rules yields = plant.harvest();
        if (plant.early(plant.stages() - 1)) {
            lore.add(this.lang.text("farming.guide.early", Map.of("stage", plant.stages() - 1, "max", plant.stages(), "amount", yields.early())));
        }

        lore.add(this.lang.text("farming.guide.off_season", Map.of("amount", yields.offSeason())));
        if (this.greenhouse) {
            lore.add(this.lang.text("farming.guide.protected_yield", Map.of("amount", yields.greenhouse().label())));
        }

        lore.add(this.lang.text("farming.guide.drops", Map.of("seed", this.name(plant.seed()), "count", plant.seedDrop(), "amount", yields.optimal().label(), "produce", this.name(plant.produce()))));

        for (FarmingRecipeCatalog.Recipe recipe : this.activeRecipes()) {
            if (recipe.ingredients().stream().anyMatch(ingredient -> {
                if (ingredient.farming()) {
                    return ingredient.farmingId().equals(plant.produce());
                }
                return plant.produce().equals("vanilla:" + ingredient.vanilla().name().toLowerCase(Locale.ROOT));
            })) {
                lore.add(this.lang.text("farming.guide.used", Map.of("name", this.name(recipe.result()))));
            }
        }

        return lore;
    }

    List<String> recipeLore(FarmingRecipeCatalog.Recipe recipe) {
        List<String> lore = new ArrayList<>();
        if (!recipe.square() && FarmingRecipeService.ordered()) {
            lore.add(this.lang.text("farming.guide.ordered"));

            for (FarmingRecipeCatalog.Ingredient ingredient : recipe.ingredients()) {
                lore.add(this.lang.text("farming.guide.ingredient", Map.of("count", 1, "name", ingredient.farming() ? this.name(ingredient.farmingId()) : this.label("vanilla", ingredient.vanilla().name()))));
            }
        } else {
            lore.add(this.lang.text("farming.guide." + (recipe.square() ? "square" : "table")));
            Map<FarmingRecipeCatalog.Ingredient, Integer> counts = new LinkedHashMap<>();
            recipe.ingredients().forEach(ingredient -> counts.merge(ingredient, 1, Integer::sum));
            counts.forEach((ingredient, count) -> lore.add(this.lang.text("farming.guide.ingredient", Map.of("count", count, "name", ingredient.farming() ? this.name(ingredient.farmingId()) : this.label("vanilla", ingredient.vanilla().name())))));
        }

        FarmingFoodCatalog.Food food = this.foods.get(recipe.result());
        if (food != null) {
            lore.add(this.lang.text("farming.guide.nutrition", Map.of("food", food.nutrition(), "sat", food.saturation())));
            if (food.clearFreezing()) {
                lore.add(this.lang.text("farming.guide.clear_freezing"));
            }
            for (FarmingFoodCatalog.Effect effect : food.effects()) {
                lore.add(this.lang.text("farming.guide.bonus", Map.of("name", this.lang.text("farming.guide.effect." + effect.type()), "level", effect.amplifier() + 1, "time", effect.durationTicks() / 20.0)));
            }
            if (!food.effects().isEmpty()) {
                lore.add(this.lang.text("farming.guide.cooldown", Map.of("time", this.foods.bonusCooldownTicks() / 20.0)));
            }
        }

        return lore;
    }
}
