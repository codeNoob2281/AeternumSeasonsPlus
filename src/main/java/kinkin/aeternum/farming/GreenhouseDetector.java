package kinkin.aeternum.farming;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;

/**
 * 作物环境检测器。
 *
 * <p>负责判断作物处于 {@link CropEnvironment} 的哪种环境、是否位于温室屋顶之下，
 * 以及附近是否存在可供害虫栖身的花卉/树叶/原木（害虫避难所）。检测结果按
 * {@link CropPosition}（避难所按 4×4×4 区域）缓存并带过期时间，缓存超过
 * {@value #CACHE_LIMIT} 条时整体清空，避免长时间运行时无限增长。</p>
 *
 * <p>在 Folia 调度器下只扫描当前区块内的方块，避免跨区块访问触发线程安全检查。</p>
 */
final class GreenhouseDetector {
    private static final long ENVIRONMENT_TTL_NANOS = 5_000_000_000L;
    private static final long REFUGE_TTL_NANOS = 15_000_000_000L;
    private static final int CACHE_LIMIT = 8192;
    private final CropSettings settings;
    private final SchedulerAdapter scheduler;
    private final Map<CropPosition, Cached<CropEnvironment>> environments = new ConcurrentHashMap<>();
    private final Map<CropPosition, Cached<Boolean>> refuges = new ConcurrentHashMap<>();

    GreenhouseDetector(CropSettings settings, SchedulerAdapter scheduler) {
        this.settings = settings;
        this.scheduler = scheduler;
    }

    /**
     * 返回作物所处环境，带 5 秒缓存。
     */
    CropEnvironment environment(Block crop) {
        CropPosition key = CropPosition.of(crop);
        long now = System.nanoTime();
        Cached<CropEnvironment> cached = this.environments.get(key);
        if (cached != null && cached.expires() > now) {
            return cached.value();
        }

        CropEnvironment result;
        if (this.isGreenhouse(crop)) {
            result = CropEnvironment.GREENHOUSE;
        } else {
            World world = crop.getWorld();
            int highest = world.getHighestBlockYAt(crop.getX(), crop.getZ());
            if (highest <= crop.getY()) {
                result = CropEnvironment.OUTDOOR;
            } else {
                // 被非玻璃方块覆盖；若最高方块是树叶或原木，仍按露天处理（树冠不是屋顶）。
                Material roof = world.getBlockAt(crop.getX(), highest, crop.getZ()).getType();
                result = !Tag.LEAVES.isTagged(roof) && !Tag.LOGS.isTagged(roof) ? CropEnvironment.UNDERGROUND : CropEnvironment.OUTDOOR;
            }
        }

        boundedPut(this.environments, key, new Cached<>(result, now + ENVIRONMENT_TTL_NANOS));
        return result;
    }

    /**
     * 针对藤蔓/树果类作物，从棚架顶端所在位置判断温室归属。
     */
    boolean isGreenhouse(Block crop, FarmingSettings.Plant species) {
        if (species.kind() != FarmingSettings.Kind.VINE && species.kind() != FarmingSettings.Kind.TREE_FRUIT) {
            return this.isGreenhouse(crop);
        }

        Block support = crop.getRelative(BlockFace.UP);
        if (!FarmingWildCrop.trellis(support.getType())) {
            return this.isGreenhouse(crop);
        }

        // 棚架上的树叶可能向上延伸，最多追踪 12 格并受世界高度限制。
        for (int i = 0; i < 12 && support.getY() + 1 < crop.getWorld().getMaxHeight(); i++) {
            Block next = support.getRelative(BlockFace.UP);
            if (!next.getType().name().endsWith("_LEAVES")) {
                break;
            }
            support = next;
        }
        return this.isGreenhouse(support);
    }

    /**
     * 判断方块上方是否存在符合配置的玻璃屋顶。
     *
     * <p>作物上方 {@code roofClearance} 格内必须全部为空气；随后从净空顶部向上扫描，
     * 先遇到配置的玻璃材质则判定为温室，遇到其他非空气方块则失败。</p>
     */
    boolean isGreenhouse(Block crop) {
        CropSettings.Greenhouse greenhouse = this.settings.greenhouse();
        if (!greenhouse.enabled()) {
            return false;
        }

        int minimumRoofY = crop.getY() + greenhouse.roofClearance() + 1;
        if (minimumRoofY >= crop.getWorld().getMaxHeight()) {
            return false;
        }

        for (int y = crop.getY() + 1; y < minimumRoofY; y++) {
            Material between = crop.getWorld().getBlockAt(crop.getX(), y, crop.getZ()).getType();
            if (!air(between)) {
                return false;
            }
        }

        int highest = crop.getWorld().getHighestBlockYAt(crop.getX(), crop.getZ());
        for (int y = minimumRoofY; y <= highest; y++) {
            Material material = crop.getWorld().getBlockAt(crop.getX(), y, crop.getZ()).getType();
            if (greenhouse.glass().contains(material)) {
                return true;
            }
            if (!air(material)) {
                return false;
            }
        }
        return false;
    }

    private static boolean air(Material material) {
        return material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR;
    }

    /**
     * 作物正上方是否没有遮挡（最高方块不高于作物自身）。
     */
    boolean seesSky(Block crop) {
        return crop.getWorld().getHighestBlockYAt(crop.getX(), crop.getZ()) <= crop.getY();
    }

    /**
     * 判断害虫搜寻半径内是否存在花卉、树叶或原木作为避难所，结果按 4×4×4 区域缓存 15 秒。
     */
    boolean hasPestRefuge(Block crop) {
        CropPosition key = new CropPosition(crop.getWorld().getUID(), crop.getX() >> 2, crop.getY() >> 2, crop.getZ() >> 2);
        long now = System.nanoTime();
        Cached<Boolean> cached = this.refuges.get(key);
        if (cached != null && cached.expires() > now) {
            return cached.value();
        }

        int radius = this.settings.pests().radius();
        int minX = crop.getX() - radius;
        int maxX = crop.getX() + radius;
        int minZ = crop.getZ() - radius;
        int maxZ = crop.getZ() + radius;
        if (this.scheduler.isFolia()) {
            // Folia 下限制在当前区块范围内，防止读取未拥有区块的方块。
            minX = Math.max(minX, crop.getChunk().getX() << 4);
            maxX = Math.min(maxX, (crop.getChunk().getX() << 4) + 15);
            minZ = Math.max(minZ, crop.getChunk().getZ() << 4);
            maxZ = Math.min(maxZ, (crop.getChunk().getZ() << 4) + 15);
        }

        int minY = Math.max(crop.getWorld().getMinHeight(), crop.getY() - 2);
        int maxY = Math.min(crop.getWorld().getMaxHeight() - 1, crop.getY() + 3);

        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int y = minY; y <= maxY; y++) {
                    if (this.scheduler.isFolia() || crop.getWorld().isChunkLoaded(x >> 4, z >> 4)) {
                        Material material = crop.getWorld().getBlockAt(x, y, z).getType();
                        if (Tag.FLOWERS.isTagged(material) || Tag.LEAVES.isTagged(material) || Tag.LOGS.isTagged(material)) {
                            boundedPut(this.refuges, key, new Cached<>(true, now + REFUGE_TTL_NANOS));
                            return true;
                        }
                    }
                }
            }
        }

        boundedPut(this.refuges, key, new Cached<>(false, now + REFUGE_TTL_NANOS));
        return false;
    }

    private static <T> void boundedPut(Map<CropPosition, Cached<T>> cache, CropPosition key, Cached<T> value) {
        if (cache.size() >= CACHE_LIMIT) {
            cache.clear();
        }
        cache.put(key, value);
    }

    /**
     * 带过期时间戳（{@link System#nanoTime()}）的缓存项。
     */
    private record Cached<T>(T value, long expires) {
    }
}
