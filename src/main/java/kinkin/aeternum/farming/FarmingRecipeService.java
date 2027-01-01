package kinkin.aeternum.farming;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.lang.LanguageManager;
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

/**
 * 农业自定义合成配方的注册与注销服务。
 *
 * <p>遍历 {@link FarmingRecipeCatalog} 中启用的配方，用 {@link FarmingItemRegistry} 创建产物与原料物品，
 * 并按运行环境注册为有序（{@link ShapedRecipe}）或无序（{@link ShapelessRecipe}）配方。
 * 自定义原料使用 {@link RecipeChoice.ExactChoice}，其候选列表必须覆盖所有受支持语言下生成的物品变体
 * （本地化显示名属于物品元数据，会参与精确匹配），否则使用本地化名称物品的玩家无法合成。
 * 注册成功的配方键记录在 {@link #registered} 中，供 {@link FarmingGuide} 查询，并在 {@link #stop()} 时统一注销。</p>
 */
final class FarmingRecipeService {
    private final Plugin plugin;
    private final LangAdapter lang;
    private final FarmingItemRegistry items;
    private final Map<String, FarmingRecipeCatalog.Recipe> recipes;
    private final CropLoreService cropLore;
    private final Set<NamespacedKey> registered = ConcurrentHashMap.newKeySet();

    FarmingRecipeService(Plugin plugin, LangAdapter lang, FarmingItemRegistry items,
            Map<String, FarmingRecipeCatalog.Recipe> recipes, CropLoreService cropLore) {
        this.plugin = plugin;
        this.lang = lang;
        this.items = items;
        this.recipes = recipes;
        this.cropLore = cropLore;
    }

    boolean registered(String id) {
        return this.registered.contains(new NamespacedKey(this.plugin, "farming_food_" + id));
    }

    void start() {
        List<LangAdapter> languages = this.recipeLanguages();

        for (FarmingRecipeCatalog.Recipe definition : this.recipes.values()) {
            if (!definition.enabled()) {
                continue;
            }

            if (definition.amount() > this.items.maximumStack(definition.result())) {
                throw new IllegalArgumentException("error.farming:recipes." + definition.id() + ".amount");
            }

            NamespacedKey key = new NamespacedKey(this.plugin, "farming_food_" + definition.id());
            List<RecipeChoice> ingredients = new ArrayList<>();
            ItemStack result = this.items.create(definition.result(), definition.amount());
            this.localizeResultName(result, definition.result());

            for (FarmingRecipeCatalog.Ingredient ingredient : definition.ingredients()) {
                if (ingredient.farming()) {
                    List<ItemStack> choices = new ArrayList<>();
                    choices.add(this.items.create(ingredient.farmingId(), 1));

                    for (LangAdapter language : languages) {
                        if (!language.has(this.items.nameKey(ingredient.farmingId()))) {
                            continue;
                        }
                        ItemStack candidate = this.items.create(ingredient.farmingId(), 1, language);
                        if (choices.stream().noneMatch(candidate::isSimilar)) {
                            choices.add(candidate);
                        }
                    }

                    ingredients.add(RecipeChoice.exactChoice(choices));
                } else {
                    ItemStack plain = new ItemStack(ingredient.vanilla());
                    ingredients.add(this.cropLore.isSeed(ingredient.vanilla())
                            ? seedChoice(plain, this.cropLore::withoutOwnedLore)
                            : RecipeChoice.exactChoice(plain));
                }
            }

            Recipe recipe;
            if (!definition.square() && !ordered()) {
                ShapelessRecipe shapeless = new ShapelessRecipe(key, result);
                ingredients.forEach(shapeless::addIngredient);
                recipe = shapeless;
            } else {
                ShapedRecipe shaped = new ShapedRecipe(key, result);
                int width = definition.square() ? 2 : Math.min(3, ingredients.size());
                String[] rows = new String[(ingredients.size() + width - 1) / width];
                String pattern = "ABCDEFGHI".substring(0, ingredients.size()) + "  ";

                for (int i = 0; i < rows.length; i++) {
                    rows[i] = pattern.substring(i * width, i * width + width);
                }

                shaped.shape(rows);

                for (int i = 0; i < ingredients.size(); i++) {
                    shaped.setIngredient((char) (65 + i), ingredients.get(i));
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

    /**
     * 可可豆等原版种子在拾取后带有季节提示，不能只和裸物品比对。按标记剥离副本上的提示，
     * 不依赖提示的语言或当前配置；剩余元数据仍须与原版一致，避免误耗同底材的自定义物品。
     */
    static RecipeChoice seedChoice(ItemStack plain, UnaryOperator<ItemStack> withoutOwnedLore) {
        return RecipeChoice.predicateChoice(stack -> {
            if (stack.getType() != plain.getType()) {
                return false;
            }
            if (plain.isSimilar(stack)) {
                return true;
            }
            ItemStack stripped = withoutOwnedLore.apply(stack);
            return stripped != null && plain.isSimilar(stripped);
        }, plain);
    }

    /**
     * 检测服务端是否提供 Folia 的 {@code GlobalRegionScheduler}：存在时允许无序配方（返回 {@code false}），
     * 否则一律按有序配方注册（返回 {@code true}）。只捕获 {@link ClassNotFoundException}，保持原有探测语义。
     */
    static boolean ordered() {
        try {
            Class.forName("io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler");
            return false;
        } catch (ClassNotFoundException ignored) {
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
        for (NamespacedKey key : this.registered) {
            Bukkit.removeRecipe(key);
        }

        this.registered.clear();
    }

    /**
     * 加载配方需要覆盖的语言文件。
     *
     * <p>{@link RecipeChoice.ExactChoice} 按完整物品元数据（含本地化显示名）匹配，因此候选列表必须覆盖
     * 所有受支持语言（见 {@link LanguageManager#SUPPORTED_LANGUAGES}）生成的物品变体；否则其它语言的玩家手持本地化名称的物品将无法匹配配方。
     * 语言文件缺失或解析失败时只跳过该语言并记录警告，不阻止其它语言参与匹配。</p>
     */
    private List<LangAdapter> recipeLanguages() {
        List<LangAdapter> languages = new ArrayList<>();

        for (String locale : LanguageManager.SUPPORTED_LANGUAGES) {
            File file = new File(this.plugin.getDataFolder(), "lang/" + locale + ".yml");
            if (!file.isFile()) {
                continue;
            }
            try {
                languages.add(new LangAdapter(file));
            } catch (Exception error) {
                this.plugin.getLogger().warning(this.lang.text("farming.log.language_unavailable", Map.of("language", locale, "reason", String.valueOf(error.getMessage()))));
            }
        }

        return languages;
    }
}
