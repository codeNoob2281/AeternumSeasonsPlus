package kinkin.aeternum.world;

/**
 * 单个区块的原始群系备份：按 16×16×16 区块段保存 4096 个按方块的群系单元。
 *
 * <p>{@code sections[0]} 对应世界最低的区块段（{@code minY >> 4}）。
 * 类型参数 {@code T} 在正式代码里是 {@code org.bukkit.block.Biome}，测试可用字符串等值对象。</p>
 */
public final class ChunkBiomeBackup<T> {
    private final int minY;
    private final int maxY;
    private final BiomeSectionData<T>[] sections;

    public ChunkBiomeBackup(int minY, int maxY, BiomeSectionData<T>[] sections) {
        if (maxY <= minY || ((maxY - minY) % 16) != 0) {
            throw new IllegalArgumentException("invalid height range " + minY + ".." + maxY);
        }
        int expected = (maxY - minY) / 16;
        if (sections == null || sections.length != expected) {
            throw new IllegalArgumentException("section count mismatch, expected " + expected);
        }
        this.minY = minY;
        this.maxY = maxY;
        this.sections = sections.clone();
    }

    public int minY() {
        return minY;
    }

    public int maxY() {
        return maxY;
    }

    public int minSectionY() {
        return minY >> 4;
    }

    public int sectionCount() {
        return sections.length;
    }

    public BiomeSectionData<T> section(int index) {
        return index >= 0 && index < sections.length ? sections[index] : null;
    }

    /**
     * 按世界坐标读取原始群系；超出备份高度或该段缺失时返回 null。
     */
    public T biomeAt(int worldX, int worldY, int worldZ) {
        if (worldY < minY || worldY >= maxY) {
            return null;
        }
        int index = (worldY >> 4) - (minY >> 4);
        if (index < 0 || index >= sections.length) {
            return null;
        }
        BiomeSectionData<T> section = sections[index];
        return section == null ? null : section.biomeAt(worldX & 15, worldY & 15, worldZ & 15);
    }

    /**
     * 取最高区块段调色板的第一个群系作为代表群系（通常是地表群系）。
     */
    public T representativeBiome() {
        for (int i = sections.length - 1; i >= 0; i--) {
            BiomeSectionData<T> section = sections[i];
            if (section != null && section.paletteSize() > 0) {
                return section.paletteEntry(0);
            }
        }
        return null;
    }
}
