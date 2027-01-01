package kinkin.aeternum.farming;

import java.io.File;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.random.RandomGenerator;
import kinkin.aeternum.calendar.Season;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * 农业模块的配置快照：解析 {@code farming.yml} 的 {@code farming} 段，并在加载时完成全部校验。
 *
 * <p>植物、战利品池和视觉设置都在构造时固化为不可变集合，运行期由各服务只读访问；
 * 校验失败统一抛出消息为 {@code error.farming:<path>} 的 {@link IllegalArgumentException}。
 */
final class FarmingSettings {
    /** 按来源（{@code village}/{@code dungeon}）索引的战利品种子池，已过滤掉禁用物种。 */
    final Map<String, SeedPool> loot;

    /** 视觉展示配置，控制物品模型展示实体的开关与数量上限。 */
    private final Visuals visuals;

    /** 农业模块总开关。 */
    private final boolean enabled;

    /** 是否允许自然生成野生植物。 */
    private final boolean naturalEnabled;

    /** 生长服务每次轮询的间隔（tick）。 */
    private final int intervalTicks;

    /** 每轮最多推进的植物数。 */
    private final int plantsPerInterval;

    /** 每轮最多处理的区块数。 */
    private final int chunksPerInterval;

    /** 每个区块每轮的生成尝试次数。 */
    private final int attemptsPerChunk;

    /** 允许自然生成的区块最大 InhabitedTime（tick）；超过后不再向该区块生成植物。 */
    private final int maxInhabitedTicks;

    /** 非苹果树种成熟时的默认果实数量。 */
    private final int fruitsPerTree;

    /** 苹果树成熟时的果实数量区间，按随机数掷出。 */
    private final FarmingYield.Range appleFruits;

    /** 已禁用农业功能的世界名，统一以小写保存。 */
    private final Set<String> disabledWorlds;

    /** 植物 ID 到定义的不变映射；校验通过后不再修改。 */
    private final Map<String, Plant> plants;

    /**
     * 构建战利品种子池。
     *
     * <p>仅在来源段存在且启用时才读取概率、数量和物种，使未启用段中的缺失键不会触发校验失败；
     * 未知或禁用的物种会被忽略，概率为 0 或过滤后没有可用物种时不注册该池。
     */
    private static Map<String, SeedPool> pools(ConfigurationSection root, Map<String, Plant> plants) {
        Map<String, SeedPool> result = new LinkedHashMap<>();

        for (String source : List.of("village", "dungeon")) {
            String base = "loot." + source + ".";
            if (!root.contains("loot." + source) || !bool(root, base + "enabled")) {
                continue;
            }

            double chance = decimal(root, base + "chance");
            int min = number(root, base + "min", 1, 64);
            int max = number(root, base + "max", min, 64);
            List<Plant> species = requiredList(root, base + "species").stream()
                    .distinct()
                    .map(plants::get)
                    .filter(Objects::nonNull)
                    .filter(Plant::enabled)
                    .toList();
            if (chance > 0.0 && !species.isEmpty()) {
                result.put(source, new SeedPool(chance, min, max, species));
            }
        }

        return Collections.unmodifiableMap(result);
    }

    Visuals visuals() {
        return this.visuals;
    }

    private FarmingSettings(Visuals visuals, boolean enabled, boolean naturalEnabled, int intervalTicks, int plantsPerInterval, int chunksPerInterval, int attemptsPerChunk, int maxInhabitedTicks, int fruitsPerTree, FarmingYield.Range appleFruits, Set<String> disabledWorlds, Map<String, Plant> plants, Map<String, SeedPool> loot) {
        this.loot = loot;
        this.appleFruits = appleFruits;
        this.visuals = visuals;
        this.enabled = enabled;
        this.naturalEnabled = naturalEnabled;
        this.intervalTicks = intervalTicks;
        this.plantsPerInterval = plantsPerInterval;
        this.chunksPerInterval = chunksPerInterval;
        this.attemptsPerChunk = attemptsPerChunk;
        this.disabledWorlds = Set.copyOf(disabledWorlds);
        this.maxInhabitedTicks = maxInhabitedTicks;
        this.fruitsPerTree = fruitsPerTree;
        this.plants = Map.copyOf(plants);
    }

    /**
     * 加载并校验 {@code farming} 配置。
     *
     * <p>植物 ID 仅允许小写字母、数字和下划线；{@code kind} 先转大写到枚举名，
     * 非法值、缺失值与非字符串值都归到 {@code plants.<id>.kind} 路径。数值字段均按闭区间校验，
     * 可选字段在未配置时才使用默认值；已配置但非法的值会立即报错，不会被默认值掩盖。
     */
    static FarmingSettings load(File file) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        ConfigurationSection root = yaml.getConfigurationSection("farming");
        if (root == null) {
            throw invalid("farming");
        }

        ConfigurationSection definitions = root.getConfigurationSection("plants");
        if (definitions == null || definitions.getKeys(false).isEmpty()) {
            throw invalid("plants");
        }

        Map<String, Plant> plants = new LinkedHashMap<>();
        for (String id : definitions.getKeys(false)) {
            if (!id.matches("[a-z0-9_]{1,128}")) {
                throw invalid("plants." + id);
            }

            String base = "plants." + id + ".";
            Kind kind;
            try {
                kind = Kind.valueOf(requiredString(root, base + "kind").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                // requiredString 的校验异常也在这里统一转成 kind 路径。
                throw invalid(base + "kind");
            }

            int stages = number(root, base + "stages", 1, 255);
            String seed = requiredString(root, base + "seed");
            String produce = requiredString(root, base + "produce");
            if (!seed.matches("[a-z0-9_]{1,128}") || !produce.matches("(?:vanilla:)?[a-z0-9_]{1,128}")) {
                throw invalid(base + "seed/produce");
            }

            Set<String> biomes = new LinkedHashSet<>();
            for (String biome : requiredList(root, base + "biomes")) {
                String normalized = biome.toLowerCase(Locale.ROOT);
                if (!normalized.matches("(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+")) {
                    throw invalid(base + "biomes");
                }
                biomes.add(normalized.contains(":") ? normalized : "minecraft:" + normalized);
            }

            // 参数求值顺序与旧实现保持一致，确保首个配置错误及读取顺序不变。
            plants.put(id, new Plant(
                    id,
                    bool(root, base + "enabled"),
                    kind,
                    seed,
                    produce,
                    stages,
                    number(root, base + "regrowth_stage", 0, stages - 1),
                    bool(root, base + "reusable"),
                    number(root, base + "growth_ticks", 1, 12096000),
                    seasons(root, base + "seasons"),
                    seasons(root, base + "fruit_seasons"),
                    biomes,
                    decimal(root, base + "natural_chance"),
                    number(root, base + "max_per_chunk", 0, 256),
                    number(root, base + "seed_drop", 1, 64),
                    harvest(root, base),
                    root.contains(base + "flower_seasons") ? seasons(root, base + "flower_seasons") : Set.of(),
                    rates(root, base + "growth_rates"),
                    root.contains(base + "minimum_light") ? number(root, base + "minimum_light", 0, 15) : 4));
        }

        Visuals visuals = new Visuals(
                !root.contains("visuals.item_models") || bool(root, "visuals.item_models"),
                !root.contains("visuals.viewers_only") || bool(root, "visuals.viewers_only"),
                root.contains("visuals.displays_per_chunk") ? number(root, "visuals.displays_per_chunk", 0, 1024) : 32,
                root.contains("visuals.displays_total") ? number(root, "visuals.displays_total", 0, 100000) : 512);

        String apples = "growth.apple_fruits_per_tree";
        int min = root.contains(apples) ? number(root, apples + ".min", 1, 12) : 1;
        int max = root.contains(apples) ? number(root, apples + ".max", min, 12) : 4;

        return new FarmingSettings(
                visuals,
                bool(root, "enabled"),
                bool(root, "natural_generation.enabled"),
                number(root, "growth.interval_ticks", 1, 72000),
                number(root, "growth.plants_per_interval", 1, 4096),
                number(root, "natural_generation.chunks_per_interval", 1, 64),
                number(root, "natural_generation.attempts_per_chunk", 1, 256),
                root.contains("natural_generation.max_inhabited_ticks")
                        ? number(root, "natural_generation.max_inhabited_ticks", 0, 12096000)
                        : 12000,
                root.contains("growth.fruits_per_tree") ? number(root, "growth.fruits_per_tree", 1, 12) : 2,
                new FarmingYield.Range(min, max),
                new HashSet<>(root.getStringList("worlds.disabled").stream()
                        .map(s -> s.toLowerCase(Locale.ROOT))
                        .toList()),
                plants,
                pools(root, plants));
    }

    boolean enabled() {
        return this.enabled;
    }

    boolean naturalEnabled() {
        return this.naturalEnabled;
    }

    int fruitsPerTree(String species, RandomGenerator random) {
        return species.equals("apple") ? this.appleFruits.roll(random) : this.fruitsPerTree;
    }

    int intervalTicks() {
        return this.intervalTicks;
    }

    int plantsPerInterval() {
        return this.plantsPerInterval;
    }

    int chunksPerInterval() {
        return this.chunksPerInterval;
    }

    int attemptsPerChunk() {
        return this.attemptsPerChunk;
    }

    int maxInhabitedTicks() {
        return this.maxInhabitedTicks;
    }

    boolean allowsWorld(String name) {
        return !this.disabledWorlds.contains(name.toLowerCase(Locale.ROOT));
    }

    Map<String, Plant> plants() {
        return this.plants;
    }

    /**
     * 校验配置引用的种子与产物物品都存在；原版苹果产物不需要在自定义物品表中注册。
     * 发现缺失时按植物定义顺序抛出第一个错误的配置路径。
     */
    void validateItems(Map<String, ?> items) {
        for (Plant plant : this.plants.values()) {
            if (!items.containsKey(plant.seed())) {
                throw invalid("plants." + plant.id() + ".seed");
            }

            if (!plant.produce().equals("vanilla:apple") && !items.containsKey(plant.produce())) {
                throw invalid("plants." + plant.id() + ".produce");
            }
        }
    }

    /**
     * 读取季节倍率表；未配置该段时返回空映射（查询时按 1.0 处理）。
     * 键必须是 {@link Season} 枚举名，值必须在 0.0..10.0 内，否则统一报该段路径。
     */
    private static Map<Season, Double> rates(ConfigurationSection root, String path) {
        if (!root.contains(path)) {
            return Map.of();
        }

        ConfigurationSection section = root.getConfigurationSection(path);
        if (section == null) {
            throw invalid(path);
        }

        EnumMap<Season, Double> result = new EnumMap<>(Season.class);
        for (String key : section.getKeys(false)) {
            Season season;
            try {
                season = Season.valueOf(key);
            } catch (IllegalArgumentException ignored) {
                throw invalid(path);
            }

            double value = section.getDouble(key, Double.NaN);
            if (!Double.isFinite(value) || value < 0.0 || value > 10.0) {
                throw invalid(path);
            }
            result.put(season, value);
        }
        return result;
    }

    private static Set<Season> seasons(ConfigurationSection c, String path) {
        EnumSet<Season> out = EnumSet.noneOf(Season.class);

        for (String value : requiredList(c, path)) {
            try {
                out.add(Season.valueOf(value.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
                throw invalid(path);
            }
        }

        return out;
    }

    /** 读取非空字符串列表：路径必须是列表，且所有元素都是非空白的字符串。 */
    private static List<String> requiredList(ConfigurationSection c, String path) {
        if (!c.isList(path)) {
            throw invalid(path);
        }

        List<?> values = c.getList(path);
        if (values == null || values.isEmpty()
                || values.stream().anyMatch(v -> !(v instanceof String s) || s.isBlank())) {
            throw invalid(path);
        }
        return c.getStringList(path);
    }

    private static String requiredString(ConfigurationSection c, String path) {
        String value = c.getString(path);
        if (c.isString(path) && value != null && !value.isBlank()) {
            return value;
        }
        throw invalid(path);
    }

    private static boolean bool(ConfigurationSection c, String path) {
        if (!c.isBoolean(path)) {
            throw invalid(path);
        }
        return c.getBoolean(path);
    }

    /**
     * 读取收获规则；未配置 {@code harvest} 段时沿用旧字段 {@code mature_drop}，
     * 把早收、非应季与所有区间都视为固定产量，确保旧配置继续生效。
     */
    private static FarmingYield.Rules harvest(ConfigurationSection root, String base) {
        if (!root.contains(base + "harvest")) {
            int old = number(root, base + "mature_drop", 0, 64);
            FarmingYield.Range fixed = new FarmingYield.Range(old, old);
            return new FarmingYield.Rules(0, old, fixed, fixed);
        }

        String path = base + "harvest.";
        return new FarmingYield.Rules(
                number(root, path + "early", 0, 64),
                number(root, path + "off_season", 0, 64),
                range(root, path + "optimal."),
                range(root, path + "greenhouse."));
    }

    private static FarmingYield.Range range(ConfigurationSection root, String path) {
        int min = number(root, path + "min", 0, 64);
        return new FarmingYield.Range(min, number(root, path + "max", min, 64));
    }

    private static int number(ConfigurationSection c, String path, int min, int max) {
        if (c.isInt(path) && c.getInt(path) >= min && c.getInt(path) <= max) {
            return c.getInt(path);
        }
        throw invalid(path);
    }

    /**
     * 读取 0.0..1.0 的有限小数；整数节点也接受（YAML 解析器会把无小数点的数字读成 int）。
     */
    private static double decimal(ConfigurationSection c, String path) {
        if (!c.isDouble(path) && !c.isInt(path)) {
            throw invalid(path);
        }

        double value = c.getDouble(path);
        if (Double.isFinite(value) && value >= 0.0 && value <= 1.0) {
            return value;
        }
        throw invalid(path);
    }

    private static IllegalArgumentException invalid(String path) {
        return new IllegalArgumentException("error.farming:" + path);
    }

    /** 植物生长介质分类，决定放置位置校验以及生长、收获流程的分支。 */
    enum Kind {
        /** 果树：果实挂在树叶下方。 */
        TREE_FRUIT,
        /** 藤蔓类：植株附着在棚架下方。 */
        VINE,
        /** 普通耕地作物。 */
        FARMLAND,
        /** 需要同一区块内有水体的耕地作物。 */
        WET_FARMLAND;
    }

    /**
     * 单个植物种类的不可变定义，由 {@link FarmingSettings#load(File)} 校验后创建。
     *
     * @param id 植物 ID，匹配 {@code [a-z0-9_]{1,128}}
     * @param enabled 是否启用该植物
     * @param kind 生长介质分类
     * @param seed 种子物品 ID，匹配 {@code [a-z0-9_]{1,128}}
     * @param produce 产物 ID，匹配 {@code (?:vanilla:)?[a-z0-9_]{1,128}}
     * @param stages 生长阶段数，1..255
     * @param regrowthStage 可重复收获植物的回退阶段，0..stages-1
     * @param reusable 收获后是否保留植株
     * @param growthTicks 每阶段生长 tick，1..12096000
     * @param seasons 可生长季节
     * @param fruitSeasons 可结果季节
     * @param biomes 自然生成群系，带命名空间（缺省补 {@code minecraft:}）
     * @param naturalChance 自然生成概率，0.0..1.0
     * @param maxPerChunk 每区块自然生成上限，0..256
     * @param seedDrop 种子掉落数量，1..64
     * @param harvest 收获规则；旧配置由 {@code mature_drop} 推导固定区间
     * @param flowerSeasons 开花限制季节；空集表示不限制
     * @param growthRates 季节生长倍率，0.0..10.0；缺失季节按 1.0 处理
     * @param minimumLight 最低光照，0..15；未配置时默认 4
     */
    record Plant(String id, boolean enabled, Kind kind, String seed, String produce, int stages, int regrowthStage, boolean reusable, long growthTicks, Set<Season> seasons, Set<Season> fruitSeasons, Set<String> biomes, double naturalChance, int maxPerChunk, int seedDrop, FarmingYield.Rules harvest, Set<Season> flowerSeasons, Map<Season, Double> growthRates, int minimumLight) {
        Plant {
            // 复制顺序与原构造函数一致；先复制集合，避免调用方后续修改影响配置快照。
            flowerSeasons = Set.copyOf(flowerSeasons);
            growthRates = Map.copyOf(growthRates);
            seasons = Set.copyOf(seasons);
            fruitSeasons = Set.copyOf(fruitSeasons);
            biomes = Set.copyOf(biomes);
        }

        /**
         * 判断是否允许从上一阶段进入 {@code next} 阶段。
         *
         * <p>温室不受季节与倍率限制；非温室要求当前季节可生长且倍率非零。
         * 进入成熟阶段还要求当前季节在 {@code fruitSeasons} 内；若 {@code next == 2}
         * 且不是成熟阶段，则在配置了 {@code flowerSeasons} 时要求当前季节在开花季节内。
         */
        boolean allowsStage(int next, Season season, boolean greenhouse) {
            if (greenhouse) {
                return true;
            }
            if (!this.seasons.contains(season) || this.growthRates.getOrDefault(season, 1.0) == 0.0) {
                return false;
            }
            if (next == this.stages) {
                return this.fruitSeasons.contains(season);
            }
            return next != 2 || this.flowerSeasons.isEmpty() || this.flowerSeasons.contains(season);
        }

        /**
         * 计算一个调度间隔内实际计入的生长 tick。
         * 温室按完整 interval 推进；露天按季节倍率缩放并四舍五入，倍率为 0 时不生长，
         * 非零倍率至少推进 1 tick，避免低倍率下因取整而长期停滞。
         */
        long observedTicks(int interval, Season season, boolean greenhouse) {
            if (greenhouse) {
                return interval;
            }

            double rate = this.growthRates.getOrDefault(season, 1.0);
            return rate == 0.0 ? 0L : Math.max(1L, Math.round(interval * rate));
        }

        /**
         * 当前阶段是否允许早收：必须是成熟前一阶段且阶段大于 0、早收产量大于 0，
         * 并且植株不是可重复收获的，或当前阶段已经越过回退阶段。
         */
        boolean early(int stage) {
            return stage == this.stages - 1 && stage > 0 && this.harvest.early() > 0
                    && (!this.reusable || stage > this.regrowthStage);
        }

        /** 生成收获策略描述；传入的成熟阶段决定是否启用早收产量，非早收时为 0。 */
        FarmingHarvestPolicy.Species harvestPolicy(int amount) {
            return new FarmingHarvestPolicy.Species(
                    this.seed,
                    this.produce,
                    this.stages,
                    this.seedDrop,
                    amount,
                    this.reusable,
                    this.regrowthStage,
                    this.early(this.stages - 1) ? this.harvest.early() : 0);
        }
    }

    /** 作物展示实体的视觉设置：是否启用物品模型、是否只对查看者可见，以及每区块和全局的展示上限。 */
    record Visuals(boolean models, boolean viewersOnly, int perChunk, int total) {
    }

    /** 一个战利品来源的种子池；{@code chance} 为命中概率，命中后在 {@code species} 中等概率选取物种。 */
    record SeedPool(double chance, int min, int max, List<Plant> species) {
        /**
         * 先掷命中概率，命中后再掷物种下标；未命中返回 {@code null}。
         * 随机数消费顺序（先 {@code nextDouble}，命中后才 {@code nextInt}）必须保持不变。
         */
        Plant roll(RandomGenerator random) {
            return random.nextDouble() >= this.chance
                    ? null
                    : this.species.get(random.nextInt(this.species.size()));
        }
    }
}
