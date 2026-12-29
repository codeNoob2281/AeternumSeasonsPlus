package kinkin.aeternum.farming;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.FoodComponent;

/**
 * 食物目录：解析 {@code farming.foods}，保存每种自定义食物的营养、饱和度、始终可食与状态效果配置。
 *
 * <p>由 {@link FarmingModule} 在启动时加载，{@link FarmingItemRegistry} 在生成物品时把对应属性写入
 * {@link FoodComponent}；{@link FarmingFoodService} 通过本类查询额外效果与腐败规则。加载失败统一抛出
 * 消息为 {@code error.farming:foods.<path>} 的 {@link IllegalArgumentException}。
 */
final class FarmingFoodCatalog {
    /** 允许在配置中出现的状态效果类型 ID（对应原版效果名的小写下划线形式）。 */
    private static final Set<String> EFFECTS = Set.of(
            "speed", "haste", "regeneration", "resistance", "absorption", "jump_boost", "water_breathing", "night_vision");

    /** 食物 ID 到属性的不变映射。 */
    private final Map<String, Food> foods;

    /** 食用带效果食物后的增益冷却（tick）；服务层按 1 tick = 50ms 换算。 */
    private final int bonusCooldownTicks;

    /** 番茄和香蕉每次被食用时的腐败概率。 */
    private final double spoilageChance;

    /** 腐败后施加的中毒时长（tick）。 */
    private final int poisonTicks;

    /**
     * 判断该食物是否腐败；仅番茄和香蕉会腐败，且随机数严格小于概率才命中。
     */
    boolean spoils(String id, double roll) {
        return ("tomato".equals(id) || "banana".equals(id)) && roll < this.spoilageChance;
    }

    int poisonTicks() {
        return this.poisonTicks;
    }

    private FarmingFoodCatalog(Map<String, Food> foods, int bonusCooldownTicks, double spoilageChance, int poisonTicks) {
        this.spoilageChance = spoilageChance;
        this.poisonTicks = poisonTicks;
        this.foods = Map.copyOf(foods);
        this.bonusCooldownTicks = bonusCooldownTicks;
    }

    static FarmingFoodCatalog empty() {
        return new FarmingFoodCatalog(Map.of(), 0, 0.0, 60);
    }

    /**
     * 加载并校验食物配置；缺少 {@code farming.foods} 段时返回空目录。
     *
     * <p>{@code bonus_cooldown_ticks} 必须存在且在 0..72000 内；营养 0..20、饱和度 0.0..2.0、
     * 效果时长 1..12000、效果增幅器（amplifier）0..1，任何已配置但越界的值都会立即报错。
     * 只有 {@code spoilage} 段存在时才要求提供合法的腐败概率与时长。
     */
    static FarmingFoodCatalog load(File file) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        ConfigurationSection root = yaml.getConfigurationSection("farming.foods");
        if (root == null) {
            return empty();
        }
        if (!root.isInt("bonus_cooldown_ticks")
                || root.getInt("bonus_cooldown_ticks") < 0
                || root.getInt("bonus_cooldown_ticks") > 72000) {
            throw invalid("bonus_cooldown_ticks");
        }

        ConfigurationSection definitions = root.getConfigurationSection("items");
        if (definitions == null) {
            throw invalid("items");
        }

        Map<String, Food> foods = new LinkedHashMap<>();
        for (String id : definitions.getKeys(false)) {
            ConfigurationSection entry = definitions.getConfigurationSection(id);
            if (entry == null
                    || !entry.isInt("nutrition")
                    || entry.getInt("nutrition") < 0
                    || entry.getInt("nutrition") > 20) {
                throw invalid("items." + id + ".nutrition");
            }

            if (!entry.isDouble("saturation") && !entry.isInt("saturation")) {
                throw invalid("items." + id + ".saturation");
            }

            double saturation = entry.getDouble("saturation");
            if (!Double.isFinite(saturation) || saturation < 0.0 || saturation > 2.0) {
                throw invalid("items." + id + ".saturation");
            }

            if (!entry.isBoolean("always_eat")) {
                throw invalid("items." + id + ".always_eat");
            }

            if (entry.contains("clear_freezing") && !entry.isBoolean("clear_freezing")) {
                throw invalid("items." + id + ".clear_freezing");
            }

            List<Effect> effects = new ArrayList<>(2);
            for (String key : List.of("effect", "secondary_effect")) {
                if (entry.contains(key)) {
                    effects.add(readEffect(entry.getConfigurationSection(key), "items." + id + "." + key));
                }
            }

            foods.put(id, new Food(
                    entry.getInt("nutrition"),
                    (float) saturation,
                    entry.getBoolean("always_eat"),
                    entry.getBoolean("clear_freezing"),
                    List.copyOf(effects)));
        }

        double chance = 0.0;
        int ticks = 60;
        if (root.contains("spoilage")) {
            Object rawChance = root.get("spoilage.chance");
            if (!(rawChance instanceof Number chanceValue)) {
                throw invalid("spoilage.chance");
            }
            if (!Double.isFinite(chanceValue.doubleValue())
                    || chanceValue.doubleValue() < 0.0
                    || chanceValue.doubleValue() > 1.0) {
                throw invalid("spoilage.chance");
            }

            chance = chanceValue.doubleValue();
            ticks = root.getInt("spoilage.duration_ticks");
            if (!root.isInt("spoilage.duration_ticks") || ticks < 1 || ticks > 1200) {
                throw invalid("spoilage.duration_ticks");
            }
        }

        return new FarmingFoodCatalog(foods, root.getInt("bonus_cooldown_ticks"), chance, ticks);
    }

    private static Effect readEffect(ConfigurationSection section, String path) {
        if (section == null || !section.isString("type") || !EFFECTS.contains(section.getString("type"))) {
            throw invalid(path + ".type");
        }
        int duration = section.getInt("duration_ticks");
        if (!section.isInt("duration_ticks") || duration < 1 || duration > 12000) {
            throw invalid(path + ".duration_ticks");
        }
        int amplifier = section.getInt("amplifier");
        if (!section.isInt("amplifier") || amplifier < 0 || amplifier > 1) {
            throw invalid(path + ".amplifier");
        }
        return new Effect(section.getString("type"), duration, amplifier);
    }

    void apply(String id, ItemMeta meta) {
        Food food = this.foods.get(id);
        if (food != null) {
            FoodComponent component = meta.getFood();
            component.setNutrition(food.nutrition());
            component.setSaturation(food.saturation());
            component.setCanAlwaysEat(food.alwaysEat());
            meta.setFood(component);
        }
    }

    Food get(String id) {
        return this.foods.get(id);
    }

    Set<String> ids() {
        return this.foods.keySet();
    }

    int bonusCooldownTicks() {
        return this.bonusCooldownTicks;
    }

    private static IllegalArgumentException invalid(String path) {
        return new IllegalArgumentException("error.farming:foods." + path);
    }

    /** 食用后附带的状态效果；{@code type} 为 EFFECTS 中的小写 ID，时长 1..12000，amplifier 0..1。 */
    record Effect(String type, int durationTicks, int amplifier) {
    }

    /** 单个食物的属性；解冻独立于定时增益，所有定时增益共用一次冷却。 */
    record Food(int nutrition, float saturation, boolean alwaysEat, boolean clearFreezing, List<Effect> effects) {
    }
}
