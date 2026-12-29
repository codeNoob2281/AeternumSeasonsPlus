package kinkin.aeternum.farming;

import java.io.File;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import kinkin.aeternum.farming.adapter.LangAdapter;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 新版热饮的默认配方、解冻与双增益配置，以及中英文指南的回归测试。 */
class FarmingHotDrinkTest {
    private static File resource(String path) throws URISyntaxException {
        return Path.of(FarmingHotDrinkTest.class.getClassLoader().getResource(path).toURI()).toFile();
    }

    @Test
    void hotDrinksKeepTheirBonusesWithoutChangingOtherFoods() throws Exception {
        FarmingFoodCatalog foods = FarmingFoodCatalog.load(resource("farming.yml"));
        assertEquals(new FarmingFoodCatalog.Food(3, 0.4F, true, true, List.of(
                new FarmingFoodCatalog.Effect("speed", 900, 0),
                new FarmingFoodCatalog.Effect("night_vision", 1200, 0))), foods.get("coffee"));
        assertEquals(new FarmingFoodCatalog.Food(5, 0.6F, true, true, List.of(
                new FarmingFoodCatalog.Effect("resistance", 400, 0),
                new FarmingFoodCatalog.Effect("absorption", 600, 1))), foods.get("hot_chocolate"));
        assertFalse(foods.get("banana_smoothie").clearFreezing());
        assertEquals(List.of(new FarmingFoodCatalog.Effect("jump_boost", 500, 0)), foods.get("banana_smoothie").effects());
        assertTrue(foods.get("apple_juice").effects().isEmpty());
    }

    @Test
    void recipesUseOriginalIngredientsAndShowBothEffectsInEachLanguage() throws Exception {
        File file = resource("farming.yml");
        var items = FarmingItemRegistry.load(file, material -> true);
        var recipes = FarmingRecipeCatalog.load(file, items, material -> true);
        FarmingFoodCatalog foods = FarmingFoodCatalog.load(file);
        for (String id : List.of("coffee", "hot_chocolate")) {
            boolean coffee = id.equals("coffee");
            assertEquals(new FarmingItemRegistry.Definition(id, Material.POTION, coffee ? 20133 : 20134,
                    "farming.item." + id), items.get(id));
            var recipe = recipes.get(id);
            assertTrue(recipe.enabled());
            assertEquals(id, recipe.result());
            assertEquals(1, recipe.amount());
            assertEquals(coffee
                            ? List.of(Material.GLASS_BOTTLE, Material.COCOA_BEANS, Material.COCOA_BEANS, Material.SUGAR, Material.MILK_BUCKET)
                            : List.of(Material.GLASS_BOTTLE, Material.COCOA_BEANS, Material.MILK_BUCKET),
                    recipe.ingredients().stream().map(FarmingRecipeCatalog.Ingredient::vanilla).toList());
        }

        for (String locale : List.of("zh_CN", "en_US")) {
            LangAdapter lang = new LangAdapter(resource("lang/" + locale + ".yml"));
            // 两个配方只含原版材料，生成配方说明时无需初始化服务端物品或作物。
            FarmingGuide guide = new FarmingGuide(lang, null, null, foods, recipes);
            for (String id : List.of("coffee", "hot_chocolate")) {
                assertTrue(lang.has(items.get(id).nameKey()));
                if (id.equals("coffee")) {
                    assertEquals(locale.equals("zh_CN") ? "§f经典拿铁" : "§fClassic Latte",
                            lang.text(items.get(id).nameKey()));
                }
                List<String> lore = guide.recipeLore(recipes.get(id));
                assertFalse(lore.stream().anyMatch(line -> line.contains("farming.") || line.contains("COCOA_BEANS")));
                assertTrue(lore.contains(lang.text("farming.guide.clear_freezing")));
                for (var effect : foods.get(id).effects()) {
                    String name = lang.text("farming.guide.effect." + effect.type());
                    assertTrue(lore.stream().anyMatch(line -> line.contains(name)), name);
                }
                String cooldown = lang.text("farming.guide.cooldown", Map.of("time", foods.bonusCooldownTicks() / 20.0));
                assertEquals(1, lore.stream().filter(cooldown::equals).count());
            }
        }
    }

    @Test
    void seedChoiceIgnoresOnlyOurCropLore() throws Exception {
        CropSettings crops = CropSettings.load(resource("crops.yml"));
        assertTrue(crops.seeds().containsKey(Material.COCOA_BEANS));
        SeedStack plain = new SeedStack(Material.COCOA_BEANS, false, false);
        var choice = FarmingRecipeService.seedChoice(plain, stack -> {
            SeedStack seed = (SeedStack) stack;
            return seed.cropLore ? new SeedStack(seed.getType(), false, seed.custom) : null;
        });

        assertTrue(choice.test(plain));
        assertTrue(choice.test(new SeedStack(Material.COCOA_BEANS, true, false)));
        assertFalse(choice.test(new SeedStack(Material.COCOA_BEANS, true, true)));
        assertFalse(choice.test(new SeedStack(Material.COCOA_BEANS, false, true)));
        assertFalse(choice.test(new SeedStack(Material.WHEAT_SEEDS, true, false)));
    }

    /** 脱离运行服测试配方选择器，用两个独立标志模拟季节提示与不能忽略的其他元数据。 */
    private static final class SeedStack extends ItemStack {
        private final Material material;
        private final boolean cropLore;
        private final boolean custom;

        SeedStack(Material material, boolean cropLore, boolean custom) {
            this.material = material;
            this.cropLore = cropLore;
            this.custom = custom;
        }

        @Override
        public Material getType() {
            return this.material;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public boolean isSimilar(ItemStack other) {
            return other instanceof SeedStack seed && seed.material == this.material
                    && seed.cropLore == this.cropLore && seed.custom == this.custom;
        }

        @Override
        public SeedStack clone() {
            return new SeedStack(this.material, this.cropLore, this.custom);
        }
    }

    @Test
    void validatesSecondaryEffectAndFreezingFlag(@TempDir Path dir) throws Exception {
        File file = dir.resolve("farming.yml").toFile();
        for (String key : List.of("secondary_effect.type", "secondary_effect.duration_ticks", "secondary_effect.amplifier", "clear_freezing")) {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(resource("farming.yml"));
            yaml.set("farming.foods.items.coffee." + key, "invalid");
            yaml.save(file);
            var error = assertThrows(IllegalArgumentException.class, () -> FarmingFoodCatalog.load(file));
            assertEquals("error.farming:foods.items.coffee." + key, error.getMessage());
        }
    }
}
