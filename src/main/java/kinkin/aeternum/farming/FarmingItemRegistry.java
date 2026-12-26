package kinkin.aeternum.farming;

import java.io.File;
import java.util.HashSet;
import java.util.LinkedHashMap;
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

/**
 * 自定义农业物品注册表：加载 {@code farming.items}（以及 {@code farming.foods.items}）定义，
 * 负责物品创建、展示模型切换与身份识别。
 *
 * <p>每个自定义物品都在 {@link ItemMeta} 的 PersistentDataContainer 中，以插件命名空间下的
 * {@code farming_item_v1} 键保存字符串物品 ID；{@link #matches(ItemStack, String)} 通过材质与该 ID
 * 判定归属，原版苹果 {@code vanilla:apple} 则没有身份标签。模型数字在同一材质内必须唯一，
 * 创建物品时写入 CustomModelData，由材质包现代物品定义的 range_dispatch 挑选模型。
 */
final class FarmingItemRegistry {
    /** 持久化身份键：PDC 中以字符串保存农业物品 ID，键名带版本号以隔离旧数据格式。 */
    private final NamespacedKey idKey;

    /** 物品 ID 到定义的不变映射，包含 {@code farming.items} 与 {@code farming.foods.items} 的合并结果。 */
    private final Map<String, Definition> items;

    /** 物品名称翻译使用的语言适配器。 */
    private final LangAdapter lang;

    /** 食物属性目录，创建物品时把对应属性写入 {@link ItemMeta}。 */
    private final FarmingFoodCatalog foods;

    /** 是否启用资源包物品模型（由配置的 visuals 开关设置）：关闭时物品不写模型数据，只显示底材。 */
    private boolean models;

    /** 物种 ID 到作物展示纸片 custom_model_data 起始值的映射；需与材质包 paper.json 的 threshold 一致。 */
    private static final Map<String, Integer> DISPLAY_MODEL_STARTS = Map.of(
            "apple", 20201,
            "banana", 20207,
            "grape", 20213,
            "tomato", 20219,
            "onion", 20225,
            "rice", 20230,
            "herbs", 20235);

    /** 切换模型展示；由 {@link FarmingModule} 在加载配置后调用。 */
    void models(boolean enabled) {
        this.models = enabled;
    }

    boolean models() {
        return this.models;
    }

    /** 返回作物展示纸片的 custom_model_data：物种起始值加阶段，对应材质包 paper.json 的分派。 */
    static int displayModel(String speciesId, int stage) {
        Integer start = DISPLAY_MODEL_STARTS.get(speciesId);
        if (start == null) {
            throw new IllegalArgumentException("Unknown display species: " + speciesId);
        }
        return start + stage;
    }

    /**
     * 生成作物展示用的物品：启用模型时返回写入 {@code custom_model_data} 的纸片，由材质包
     * {@code paper.json} 的 range_dispatch 挑选对应阶段模型；否则直接返回一个产物物品。
     */
    ItemStack visual(FarmingSettings.Plant species, int stage) {
        if (!this.models) {
            return this.create(species.produce(), 1);
        }

        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        meta.setCustomModelData(displayModel(species.id(), stage));
        item.setItemMeta(meta);
        return item;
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

    /**
     * 加载物品定义：先解析 {@code farming.items}，再把 {@code farming.foods.items} 追加进来；
     * 两段共用重复 ID 检查与模型唯一性集合，因此同名 ID 或同材质同模型数字都会报错。
     */
    static Map<String, Definition> load(File file, Predicate<Material> isItem) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        Map<String, Definition> result = new LinkedHashMap<>();
        Set<String> models = new HashSet<>();
        ConfigurationSection root = yaml.getConfigurationSection("farming.items");
        if (root == null || root.getKeys(false).isEmpty()) {
            throw invalid("items");
        }

        readDefinitions(root, "items", isItem, result, models);
        ConfigurationSection food = yaml.getConfigurationSection("farming.foods.items");
        if (food != null) {
            readDefinitions(food, "foods.items", isItem, result, models);
        }
        return Map.copyOf(result);
    }

    /**
     * 解析一个物品定义段。段内错误的路径保持旧行为：除 ID 非法或重复使用传入的 {@code path} 外，
     * 其余错误都固定报 {@code items.<id>...}（包括来自 {@code foods.items} 的定义）。
     */
    private static void readDefinitions(ConfigurationSection root, String path, Predicate<Material> isItem,
            Map<String, Definition> result, Set<String> models) {
        for (String id : root.getKeys(false)) {
            if (!id.matches("[a-z0-9_]{1,128}") || result.containsKey(id)) {
                throw invalid(path + "." + id);
            }

            ConfigurationSection section = root.getConfigurationSection(id);
            if (section == null) {
                throw invalid("items." + id);
            }

            String rawMaterial = section.getString("material");
            String name = section.getString("name_key");
            Material material = rawMaterial == null ? null : Material.matchMaterial(rawMaterial);
            if (material == null || !isItem.test(material)) {
                throw invalid("items." + id + ".material");
            }

            if (!section.isInt("model") || section.getInt("model") < 1) {
                throw invalid("items." + id + ".model");
            }
            int model = section.getInt("model");
            if (!models.add(material.name() + ":" + model)) {
                throw invalid("items." + id + ".model");
            }

            if (name == null || !name.matches("[a-z0-9_.]+")) {
                throw invalid("items." + id + ".name_key");
            }
            result.put(id, new Definition(id, material, model, name));
        }
    }

    ItemStack create(String id, int amount) {
        return this.create(id, amount, this.lang);
    }

    /**
     * 创建指定数量的农业物品。
     *
     * <p>先校验数量范围，原版苹果直接返回原版物品；其他物品依次写入展示名称、CustomModelData
     * （仅在启用 item_models 时）、PDC 身份标签与食物组件，最后一次性回写 ItemMeta。
     *
     * @throws IllegalArgumentException 数量不在 1..最大堆叠数内
     * @throws NullPointerException 物品 ID 未注册（沿用 {@code Unknown farming item} 消息）
     */
    ItemStack create(String id, int amount, LangAdapter displayLanguage) {
        if (amount < 1 || amount > this.maximumStack(id)) {
            throw new IllegalArgumentException("Invalid farming item amount");
        }
        if ("vanilla:apple".equals(id)) {
            return new ItemStack(Material.APPLE, amount);
        }

        Definition definition = Objects.requireNonNull(this.items.get(id), "Unknown farming item");
        ItemStack item = new ItemStack(definition.material(), amount);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(GuideMenu.plain(displayLanguage.text(definition.nameKey())));
        if (this.models) {
            meta.setCustomModelData(definition.model());
        }
        // 身份标签与 identity()/matches() 使用相同的 STRING 类型读取。
        meta.getPersistentDataContainer().set(this.idKey, PersistentDataType.STRING, id);
        this.foods.apply(id, meta);
        item.setItemMeta(meta);
        return item;
    }

    int maximumStack(String id) {
        Material material = "vanilla:apple".equals(id)
                ? Material.APPLE
                : Objects.requireNonNull(this.items.get(id), "Unknown farming item").material();
        return Math.max(1, material.getMaxStackSize());
    }

    /**
     * 判断物品是否匹配指定农业物品 ID。
     * 原版苹果要求材质为苹果且没有 PDC 身份标签；自定义物品要求材质一致且身份标签等于该 ID。
     */
    boolean matches(ItemStack item, String id) {
        if (item == null || item.getAmount() < 1) {
            return false;
        }
        if ("vanilla:apple".equals(id)) {
            return item.getType() == Material.APPLE && this.identity(item).isEmpty();
        }

        Definition definition = this.items.get(id);
        return definition != null
                && item.getType() == definition.material()
                && this.identity(item).filter(id::equals).isPresent();
    }

    /** 读取 PDC 中保存的农业物品 ID；物品为空、没有 ItemMeta 或没有标签时返回空。 */
    Optional<String> identity(ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return Optional.empty();
        }

        ItemMeta meta = item.getItemMeta();
        return meta == null
                ? Optional.empty()
                : Optional.ofNullable(meta.getPersistentDataContainer().get(this.idKey, PersistentDataType.STRING));
    }

    Set<String> ids() {
        return this.items.keySet();
    }

    String nameKey(String id) {
        return Objects.requireNonNull(this.items.get(id), "Unknown farming item").nameKey();
    }

    private static IllegalArgumentException invalid(String path) {
        return new IllegalArgumentException("error.farming:" + path);
    }

    /** 自定义农业物品定义：{@code model} 为 CustomModelData，{@code nameKey} 为语言文件中的名称键。 */
    record Definition(String id, Material material, int model, String nameKey) {
    }
}
