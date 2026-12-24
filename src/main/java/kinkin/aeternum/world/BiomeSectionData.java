package kinkin.aeternum.world;

import java.util.Arrays;
import java.util.Objects;

/**
 * 单个 16×16×16 区块段的群系快照。
 *
 * <p>26.4 起区块段群系按方块存储（4096 个单元，索引顺序 {@code x + z*16 + y*256}），
 * 本类用“调色板 + 位压缩长数组”保存：单色段 {@code bits=0} 且不占存储，多色段按
 * {@code ceil(log2(paletteSize))} 位打包，可精确备份/还原原始群系。</p>
 *
 * <p>类型参数 {@code T} 在正式代码里是 {@code org.bukkit.block.Biome}，单元测试可用普通
 * 字符串等值对象替代，不需要初始化服务端注册表。</p>
 */
public final class BiomeSectionData<T> {
    public static final int CELL_COUNT = 4096;

    private final T[] palette;
    private final int bits;
    private final long[] storage;
    private final int valuesPerLong;
    private final int mask;

    private BiomeSectionData(T[] palette, int bits, long[] storage) {
        this.palette = palette;
        this.bits = bits;
        this.storage = storage;
        this.valuesPerLong = bits == 0 ? 0 : 64 / bits;
        this.mask = bits == 0 ? 0 : (1 << bits) - 1;
    }

    /**
     * 整段同色（零位单值调色板）。
     */
    public static <T> BiomeSectionData<T> uniform(T biome) {
        if (biome == null) {
            throw new IllegalArgumentException("biome must not be null");
        }
        return new BiomeSectionData<>(newArray(biome), 0, null);
    }

    @SuppressWarnings("unchecked")
    private static <T> T[] newArray(T biome) {
        T[] array = (T[]) java.lang.reflect.Array.newInstance(biome.getClass(), 1);
        array[0] = biome;
        return array;
    }

    /**
     * 从调色板与原始位压缩数据构造；位宽或调色板未收缩时自动规范化重打包。
     */
    public static <T> BiomeSectionData<T> fromRaw(T[] palette, int bits, long[] storage) {
        if (palette == null || palette.length == 0) {
            throw new IllegalArgumentException("empty biome palette");
        }
        T[] copy = palette.clone();
        for (T biome : copy) {
            if (biome == null) {
                throw new IllegalArgumentException("null biome in palette");
            }
        }
        if (copy.length == 1) {
            return new BiomeSectionData<>(copy, 0, null);
        }
        int canonicalBits = bitsForPalette(copy.length);
        if (bits == canonicalBits && storage != null && storage.length == expectedLongCount(canonicalBits)) {
            return new BiomeSectionData<>(copy, canonicalBits, storage.clone());
        }
        if (bits <= 0 || bits > 16 || storage == null) {
            throw new IllegalArgumentException("invalid biome storage bits=" + bits);
        }
        int vpl = 64 / bits;
        if (storage.length < (CELL_COUNT + vpl - 1) / vpl) {
            throw new IllegalArgumentException("biome storage too short");
        }
        int rawMask = (1 << bits) - 1;
        int[] indices = new int[CELL_COUNT];
        for (int i = 0; i < CELL_COUNT; i++) {
            int value = (int) ((storage[i / vpl] >>> ((i % vpl) * bits)) & rawMask);
            if (value >= copy.length) {
                throw new IllegalArgumentException("palette index out of range: " + value);
            }
            indices[i] = value;
        }
        return of(copy, indices);
    }

    /**
     * 由 4096 个单元的调色板索引构造，自动剔除未使用的调色板项。
     */
    public static <T> BiomeSectionData<T> of(T[] palette, int[] indices) {
        if (palette == null || palette.length == 0) {
            throw new IllegalArgumentException("empty biome palette");
        }
        if (indices == null || indices.length != CELL_COUNT) {
            throw new IllegalArgumentException("indices must have " + CELL_COUNT + " entries");
        }
        int[] remap = new int[palette.length];
        Arrays.fill(remap, -1);
        T[] usedPalette = palette.clone();
        int usedCount = 0;
        int[] remappedIndices = new int[CELL_COUNT];
        for (int i = 0; i < CELL_COUNT; i++) {
            int index = indices[i];
            if (index < 0 || index >= palette.length) {
                throw new IllegalArgumentException("palette index out of range: " + index);
            }
            int mapped = remap[index];
            if (mapped < 0) {
                T biome = palette[index];
                if (biome == null) {
                    throw new IllegalArgumentException("null biome in palette");
                }
                mapped = usedCount;
                remap[index] = mapped;
                usedPalette[usedCount++] = biome;
            }
            remappedIndices[i] = mapped;
        }
        return pack(Arrays.copyOf(usedPalette, usedCount), remappedIndices);
    }

    /**
     * 由 4096 个单元的实际群系构造（自动建立调色板）。
     */
    public static <T> BiomeSectionData<T> ofCells(T[] cells) {
        if (cells == null || cells.length != CELL_COUNT) {
            throw new IllegalArgumentException("cells must have " + CELL_COUNT + " entries");
        }
        T[] palette = cells.clone();
        int paletteSize = 0;
        int[] indices = new int[CELL_COUNT];
        for (int i = 0; i < CELL_COUNT; i++) {
            T biome = cells[i];
            if (biome == null) {
                throw new IllegalArgumentException("null biome cell");
            }
            int index = -1;
            for (int k = 0; k < paletteSize; k++) {
                if (palette[k] == biome) {
                    index = k;
                    break;
                }
            }
            if (index < 0) {
                palette[paletteSize] = biome;
                index = paletteSize++;
            }
            indices[i] = index;
        }
        return pack(Arrays.copyOf(palette, paletteSize), indices);
    }

    private static <T> BiomeSectionData<T> pack(T[] palette, int[] indices) {
        if (palette.length == 1) {
            return uniform(palette[0]);
        }
        int bits = bitsForPalette(palette.length);
        int vpl = 64 / bits;
        long[] storage = new long[(CELL_COUNT + vpl - 1) / vpl];
        for (int i = 0; i < CELL_COUNT; i++) {
            storage[i / vpl] |= (long) indices[i] << ((i % vpl) * bits);
        }
        return new BiomeSectionData<>(palette, bits, storage);
    }

    private static int bitsForPalette(int size) {
        return size <= 1 ? 0 : 32 - Integer.numberOfLeadingZeros(size - 1);
    }

    private static int expectedLongCount(int bits) {
        int vpl = 64 / bits;
        return (CELL_COUNT + vpl - 1) / vpl;
    }

    public int paletteSize() {
        return palette.length;
    }

    public T paletteEntry(int index) {
        return palette[index];
    }

    public int bits() {
        return bits;
    }

    public boolean isUniform() {
        return palette.length == 1;
    }

    public long[] storageCopy() {
        return storage == null ? null : storage.clone();
    }

    /**
     * 按线性索引（{@code x + z*16 + y*256}）读取调色板索引。
     */
    public int paletteIndexAt(int linearIndex) {
        if (bits == 0) {
            return 0;
        }
        return (int) ((storage[linearIndex / valuesPerLong] >>> ((linearIndex % valuesPerLong) * bits)) & mask);
    }

    /**
     * 按段内局部坐标（0..15）读取群系。
     */
    public T biomeAt(int localX, int localY, int localZ) {
        return palette[paletteIndexAt((localY << 8) | ((localZ & 15) << 4) | (localX & 15))];
    }

    /**
     * 统计调色板每一项的单元数量。
     */
    public int[] countsByPaletteIndex() {
        int[] counts = new int[palette.length];
        if (bits == 0) {
            counts[0] = CELL_COUNT;
            return counts;
        }
        for (int i = 0; i < CELL_COUNT; i++) {
            counts[paletteIndexAt(i)]++;
        }
        return counts;
    }

    /**
     * 展开 4096 个单元的实际群系。
     */
    public void fillBiomes(T[] out) {
        if (out == null || out.length != CELL_COUNT) {
            throw new IllegalArgumentException("out must have " + CELL_COUNT + " entries");
        }
        if (bits == 0) {
            Arrays.fill(out, palette[0]);
            return;
        }
        for (int i = 0; i < CELL_COUNT; i++) {
            out[i] = palette[paletteIndexAt(i)];
        }
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof BiomeSectionData<?> data)) {
            return false;
        }
        return this.bits == data.bits
                && Arrays.equals(this.palette, data.palette)
                && Arrays.equals(this.storage, data.storage);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(bits);
        result = 31 * result + Arrays.hashCode(palette);
        result = 31 * result + Arrays.hashCode(storage);
        return result;
    }

    @Override
    public String toString() {
        return "BiomeSectionData{palette=" + Arrays.toString(palette) + ", bits=" + bits + "}";
    }
}
