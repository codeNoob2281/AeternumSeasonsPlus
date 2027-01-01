package kinkin.aeternum.farming;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * 合成配方目录：解析 {@code farming.recipes}，校验材料并生成不可变的 {@link Recipe} 映射。
 *
 * <p>{@link #load(File, Map, Predicate)} 在加载时把材料 ID 解析为自定义农业物品或原版
 * {@link Material}；启用的配方之间不允许重复使用相同的无序材料组合。加载错误统一为
 * 消息 {@code error.farming:recipes.<path>} 的 {@link IllegalArgumentException}。
 */
final class FarmingRecipeCatalog {
    private FarmingRecipeCatalog() {
    }

    static Map<String, Recipe> load(File file, Map<String, FarmingItemRegistry.Definition> items) throws Exception {
        return load(file, items, Material::isItem);
    }

    /**
     * 加载并校验配方；缺少 {@code farming.recipes} 段时返回空映射。
     *
     * <p>配方 ID 仅允许小写字母、数字和下划线；{@code amount} 为 1..64，材料数量为 1..9
     * 且必须是字符串列表。材料要么是已注册的 {@code farm:<物品ID>}，要么是可作为物品的原版材质
     * （排除空气）。不同启用配方的材料签名不能重复。
     */
    static Map<String, Recipe> load(File file, Map<String, FarmingItemRegistry.Definition> items, Predicate<Material> isItem) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        ConfigurationSection root = yaml.getConfigurationSection("farming.recipes");
        if (root == null) {
            return Map.of();
        }

        Map<String, Recipe> recipes = new LinkedHashMap<>();
        Set<String> enabledSignatures = new HashSet<>();

        for (String id : root.getKeys(false)) {
            if (!id.matches("[a-z0-9_]{1,96}")) {
                throw invalid(id);
            }

            ConfigurationSection section = root.getConfigurationSection(id);
            if (section == null || !section.isBoolean("enabled")) {
                throw invalid(id + ".enabled");
            }

            String result = section.getString("result");
            if (!items.containsKey(result)) {
                throw invalid(id + ".result");
            }

            if (!section.isInt("amount") || section.getInt("amount") < 1 || section.getInt("amount") > 64) {
                throw invalid(id + ".amount");
            }

            if (!section.isList("ingredients")) {
                throw invalid(id + ".ingredients");
            }

            List<?> raw = section.getList("ingredients");
            if (raw == null || raw.isEmpty() || raw.size() > 9
                    || raw.stream().anyMatch(value -> !(value instanceof String))) {
                throw invalid(id + ".ingredients");
            }

            List<Ingredient> ingredients = new ArrayList<>();
            for (String value : section.getStringList("ingredients")) {
                if (!value.startsWith("farm:") || !items.containsKey(value.substring(5))) {
                    if (!value.startsWith("vanilla:")) {
                        throw invalid(id + ".ingredients");
                    }

                    Material material = Material.matchMaterial(value.substring(8));
                    if (material == null || material == Material.AIR || !isItem.test(material)) {
                        throw invalid(id + ".ingredients");
                    }
                    ingredients.add(new Ingredient(null, material));
                } else {
                    ingredients.add(new Ingredient(value.substring(5), null));
                }
            }

            Recipe recipe = new Recipe(id, section.getBoolean("enabled"), result, section.getInt("amount"), ingredients);
            if (recipe.enabled() && !enabledSignatures.add(signature(recipe.ingredients()))) {
                throw invalid(id + ".ingredients");
            }
            recipes.put(id, recipe);
        }

        return Map.copyOf(recipes);
    }

    /** 生成与材料顺序无关的签名：材料转为带前缀的 ID 后排序，再用 NUL 字符拼接，避免 ID 之间产生歧义。 */
    static String signature(List<Ingredient> ingredients) {
        return ingredients.stream()
                .map(i -> i.farming() ? "farm:" + i.farmingId() : "vanilla:" + i.vanilla().name())
                .sorted()
                .collect(Collectors.joining("\u0000"));
    }

    private static IllegalArgumentException invalid(String path) {
        return new IllegalArgumentException("error.farming:recipes." + path);
    }

    /** 单个配方材料：{@code farmingId} 与 {@code vanilla} 二选一，前者非空表示自定义农业物品。 */
    record Ingredient(String farmingId, Material vanilla) {
        boolean farming() {
            return this.farmingId != null;
        }
    }

    /**
     * 已解析的合成配方；{@code ingredients} 为不可变列表，启用配方之间按 {@link #signature(List)} 去重。
     */
    record Recipe(String id, boolean enabled, String result, int amount, List<Ingredient> ingredients) {
        Recipe {
            ingredients = List.copyOf(ingredients);
        }

        /** 四个材料全部相同，可在指南中按 2x2 方形配方展示。 */
        boolean square() {
            return this.ingredients.size() == 4
                    && this.ingredients.stream().allMatch(this.ingredients.getFirst()::equals);
        }
    }
}
