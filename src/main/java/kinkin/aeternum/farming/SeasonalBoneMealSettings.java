package kinkin.aeternum.farming;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import kinkin.aeternum.calendar.Season;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * 季节性骨粉植被配置：控制骨粉催生草与花时的作用半径、尝试次数、概率、粒子数，以及按群系和地表匹配的调色板。
 *
 * <p>由插件从 {@code crops.yml} 的 {@code seasonal_bone_meal} 段加载，供 {@link SeasonalFloraService} 使用。
 * 调色板按“显式群系优先、空群系兜底”的稳定顺序排列，运行时通过 {@link #palette(String, Material)}
 * 选取第一个同时匹配群系与地表的条目。加载失败统一抛出消息为 {@code error.crops:<path>} 的
 * {@link IllegalArgumentException}。
 *
 * @param enabled 是否启用季节性骨粉效果
 * @param radius 以点击方块为中心的水平采样半径，1..8，默认 3
 * @param attempts 每次使用骨粉采样的候选位置数量，1..128，默认 24
 * @param placementChance 每个候选位置实际尝试放置的概率，0.0..1.0，默认 0.55
 * @param normalGrassChance 草方块上优先生成普通草的概率，0.0..1.0，默认 0.3
 * @param particleCount 骨粉粒子数量，0..100，默认 15
 * @param palettes 已按群系匹配优先级排序的调色板列表；{@link #load} 会传入不可变副本
 */
public record SeasonalBoneMealSettings(boolean enabled, int radius, int attempts, double placementChance, double normalGrassChance, int particleCount, List<Palette> palettes) {
    /**
     * 加载并校验骨粉植被配置。
     *
     * <p>没有解析出有效地表材质时会按调色板 ID 使用默认地表；仍为空则跳过该调色板，
     * 而不是把整个配置判为非法。{@code placement_chance} 越界时错误路径沿用段根路径
     * {@code seasonal_bone_meal}，其他错误按对应字段或调色板路径报告。
     */
    public static SeasonalBoneMealSettings load(File file) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        String root = "seasonal_bone_meal";
        if (!yaml.isBoolean(root + ".enabled")) {
            throw new IllegalArgumentException("error.crops:" + root + ".enabled");
        }

        int radius = integer(yaml, root + ".radius", 3, 1, 8);
        int attempts = integer(yaml, root + ".attempts", 24, 1, 128);
        double chance = yaml.getDouble(root + ".placement_chance", 0.55);
        if (!Double.isFinite(chance) || chance < 0.0 || chance > 1.0) {
            throw new IllegalArgumentException("error.crops:" + root);
        }

        double normalGrassChance = yaml.getDouble(root + ".normal_grass_chance", 0.3);
        if (!Double.isFinite(normalGrassChance) || normalGrassChance < 0.0 || normalGrassChance > 1.0) {
            throw new IllegalArgumentException("error.crops:" + root + ".normal_grass_chance");
        }

        int particleCount = integer(yaml, root + ".particle_count", 15, 0, 100);
        ConfigurationSection section = yaml.getConfigurationSection(root + ".palettes");
        if (section == null || section.getKeys(false).isEmpty()) {
            throw new IllegalArgumentException("error.crops:" + root + ".palettes");
        }

        List<Palette> palettes = new ArrayList<>();
        for (String id : section.getKeys(false)) {
            String path = root + ".palettes." + id;
            Set<String> biomes = new LinkedHashSet<>();
            for (String biome : yaml.getStringList(path + ".biomes")) {
                biomes.add(biome.trim().toLowerCase(Locale.ROOT));
            }

            Set<Material> ground = EnumSet.noneOf(Material.class);
            for (String value : yaml.getStringList(path + ".ground")) {
                Material material = Material.matchMaterial(value.trim());
                if (material != null) {
                    ground.add(material);
                }
            }
            if (ground.isEmpty()) {
                ground.addAll(fallbackGround(id));
            }
            if (ground.isEmpty()) {
                continue;
            }

            double cactus = yaml.getDouble(path + ".cactus_chance", 0.0);
            if (!Double.isFinite(cactus) || cactus < 0.0 || cactus > 1.0) {
                throw new IllegalArgumentException("error.crops:" + path);
            }

            Map<Season, List<Material>> plants = new EnumMap<>(Season.class);
            for (Season season : Season.values()) {
                List<Material> resolved = new ArrayList<>();
                for (String value : yaml.getStringList(path + ".seasons." + season.name())) {
                    Material material = Material.matchMaterial(value.trim());
                    if (material != null) {
                        resolved.add(material);
                    }
                }
                plants.put(season, List.copyOf(resolved));
            }

            palettes.add(new Palette(id, biomes, ground, cactus, plants));
        }

        palettes.sort(Comparator.comparingInt(palette -> palette.biomes().isEmpty() ? 1 : 0));
        return new SeasonalBoneMealSettings(
                yaml.getBoolean(root + ".enabled"),
                radius,
                attempts,
                chance,
                normalGrassChance,
                particleCount,
                List.copyOf(palettes));
    }

    /**
     * 配置的地表列表未解析出任何有效材质时，按调色板 ID 提供默认地表；
     * 未知 ID 返回空集，调用方会跳过该调色板。
     */
    private static Set<Material> fallbackGround(String paletteId) {
        return switch (paletteId.toUpperCase(Locale.ROOT)) {
            case "BEACH", "DESERT" -> EnumSet.of(Material.SAND, Material.RED_SAND);
            case "BADLANDS" -> EnumSet.of(Material.RED_SAND, Material.SAND);
            case "DEFAULT" -> EnumSet.of(Material.GRASS_BLOCK);
            default -> EnumSet.noneOf(Material.class);
        };
    }

    /** 返回第一个同时匹配地表与群系的调色板；没有匹配时返回 {@code null}。 */
    Palette palette(String biome, Material ground) {
        for (Palette palette : this.palettes) {
            if (palette.ground().contains(ground) && palette.matches(biome)) {
                return palette;
            }
        }
        return null;
    }

    boolean supportsGround(Material material) {
        return this.palettes.stream().anyMatch(palette -> palette.ground().contains(material));
    }

    /** 优先使用新版本命名为 SHORT_GRASS 的矮草，找不到时回退到旧名称 GRASS；两者都不存在时返回 {@code null}。 */
    Material normalGrass() {
        Material current = Material.matchMaterial("SHORT_GRASS");
        return current != null ? current : Material.matchMaterial("GRASS");
    }

    /**
     * 读取整数并校验闭区间，缺失时使用 {@code fallback}。
     * 与 {@code FarmingSettings.number} 不同，这里不要求节点显式为 int，沿用 {@link YamlConfiguration#getInt}
     * 的宽松取值方式。
     */
    private static int integer(YamlConfiguration yaml, String path, int fallback, int min, int max) {
        int value = yaml.getInt(path, fallback);
        if (value >= min && value <= max) {
            return value;
        }
        throw new IllegalArgumentException("error.crops:" + path);
    }

    /**
     * 单个骨粉调色板：按地表材质与群系筛选，空 {@code biomes} 表示匹配任意群系。
     * 群系、地表与各季节植物列表均为不可变快照；植物映射保留按 {@link Season} 枚举顺序的 {@link EnumMap}。
     */
    record Palette(String id, Set<String> biomes, Set<Material> ground, double cactusChance, Map<Season, List<Material>> plants) {
        Palette {
            biomes = Set.copyOf(biomes);
            ground = Set.copyOf(ground);
            EnumMap<Season, List<Material>> copy = new EnumMap<>(Season.class);
            plants.forEach((season, values) -> copy.put(season, List.copyOf(values)));
            plants = Collections.unmodifiableMap(copy);
        }

        /**
         * 判断群系是否命中；配置项可写成带命名空间的完整 ID，也可只写路径部分。
         * 例如 {@code minecraft:plains} 同时匹配配置中的 {@code minecraft:plains} 与 {@code plains}。
         */
        boolean matches(String biome) {
            if (this.biomes.isEmpty()) {
                return true;
            }

            String normalized = biome.toLowerCase(Locale.ROOT);
            int colon = normalized.indexOf(':');
            String path = colon >= 0 ? normalized.substring(colon + 1) : normalized;
            return this.biomes.contains(normalized) || this.biomes.contains(path);
        }
    }
}
