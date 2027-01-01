package kinkin.aeternum.farming;

import java.util.UUID;
import org.bukkit.block.Block;

/**
 * 作物所在的世界坐标（方块坐标）。
 *
 * <p>用作 {@link GreenhouseDetector} 缓存与 {@code FarmingGrowthService} 追踪表的键；
 * 世界以 UUID 标识，避免不同世界同坐标互相干扰。{@link #chunkX()} / {@link #chunkZ()}
 * 使用算术右移，对负坐标同样能得到所在区块编号。</p>
 */
record CropPosition(UUID world, int x, int y, int z) {
    static CropPosition of(Block block) {
        return new CropPosition(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    int chunkX() {
        return this.x >> 4;
    }

    int chunkZ() {
        return this.z >> 4;
    }
}
