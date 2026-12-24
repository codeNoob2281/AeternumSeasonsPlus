package kinkin.aeternum.world;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;

/**
 * 生物群系备份载荷编解码器。
 *
 * <p>v2 载荷按 16×16×16 区块段保存调色板（群系名）与位压缩数据；v1 载荷是旧版
 * 4×4×4 采样网格，解码时展开为按方块的区块段快照。群系名与群系对象的互转由调用方注入
 * （编码用 {@code namer}，解码用 {@code resolver}），便于单元测试脱离服务端注册表运行。</p>
 */
final class BiomeBackupCodec {
    static final int MAGIC = -1364129008;
    static final int VERSION_LEGACY = 1;
    static final int VERSION_SECTIONS = 2;

    private BiomeBackupCodec() {
    }

    /**
     * 把区块段群系快照编码为 v2 二进制载荷：
     * 魔数、版本 2、高度范围、区块段数量，以及每个区块段的调色板（群系名）与位压缩数据。
     */
    static <T> byte[] encode(ChunkBiomeBackup<T> backup, Function<T, String> namer) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(Math.max(256, backup.sectionCount() * 128));
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(bytes))) {
            out.writeInt(MAGIC);
            out.writeByte(VERSION_SECTIONS);
            out.writeInt(backup.minY());
            out.writeInt(backup.maxY());
            out.writeInt(backup.sectionCount());
            for (int i = 0; i < backup.sectionCount(); i++) {
                BiomeSectionData<T> section = backup.section(i);
                if (section == null) {
                    out.writeInt(0);
                    continue;
                }
                out.writeInt(section.paletteSize());
                for (int j = 0; j < section.paletteSize(); j++) {
                    byte[] name = namer.apply(section.paletteEntry(j)).getBytes(StandardCharsets.UTF_8);
                    if (name.length > 65535) {
                        throw new IOException("Biome name too long");
                    }
                    out.writeShort(name.length);
                    out.write(name);
                }
                out.writeByte(section.bits());
                if (section.bits() > 0) {
                    long[] storage = section.storageCopy();
                    out.writeInt(storage.length);
                    for (long value : storage) {
                        out.writeLong(value);
                    }
                }
            }
        }
        return bytes.toByteArray();
    }

    /**
     * 把二进制载荷解析为区块群系快照（支持旧版 v1 与按区块段的 v2）。
     */
    static <T> ChunkBiomeBackup<T> decode(byte[] payload, Function<String, T> biomeResolver) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new ByteArrayInputStream(payload)))) {
            int magic = in.readInt();
            if (magic != MAGIC) {
                throw new IOException("Bad backup magic");
            }
            int version = in.readUnsignedByte();
            if (version == VERSION_LEGACY) {
                return decodeLegacyV1(in, biomeResolver);
            }
            if (version == VERSION_SECTIONS) {
                return decodeSectionsV2(in, biomeResolver);
            }
            throw new IOException("Bad backup version " + version);
        }
    }

    /**
     * 解析旧版 v1 载荷（4×4×4 采样网格），展开为按方块 16×16×16 的区块段快照。
     */
    private static <T> ChunkBiomeBackup<T> decodeLegacyV1(DataInputStream in, Function<String, T> biomeResolver) throws IOException {
        int stepXZ = in.readUnsignedByte();
        int stepY = in.readUnsignedByte();
        int minY = in.readInt();
        int maxY = in.readInt();
        if (stepXZ <= 0 || stepY <= 0 || maxY <= minY || ((maxY - minY) % 16) != 0) {
            throw new IOException("Rangos inválidos");
        }
        int paletteSize = in.readInt();
        if (paletteSize <= 0 || paletteSize > 65535) {
            throw new IOException("Paleta inválida");
        }
        T[] palette = readPalette(in, paletteSize, biomeResolver);
        int count = in.readInt();
        if (count < 0 || count > 1000000) {
            throw new IOException("Grid inválido: " + count);
        }
        boolean useByte = in.readBoolean();
        int[] indices = new int[count];
        if (useByte) {
            for (int i = 0; i < count; ++i) {
                indices[i] = in.readUnsignedByte();
            }
        } else {
            for (int i = 0; i < count; ++i) {
                indices[i] = in.readUnsignedShort();
            }
        }
        int countX = (16 + stepXZ - 1) / stepXZ;
        int countY = (maxY - minY + stepY - 1) / stepY;
        if (count != countX * countX * countY) {
            throw new IOException("Legacy backup grid mismatch: " + count + " != " + countX * countX * countY);
        }
        int sectionCount = (maxY - minY) / 16;
        BiomeSectionData<T>[] sections = new BiomeSectionData[sectionCount];
        int[] cellIndices = new int[BiomeSectionData.CELL_COUNT];
        for (int s = 0; s < sectionCount; s++) {
            int baseY = minY + s * 16;
            for (int ly = 0; ly < 16; ly++) {
                int ySample = ((baseY + ly) - minY) / stepY;
                for (int lz = 0; lz < 16; lz++) {
                    int zSample = lz / stepXZ;
                    for (int lx = 0; lx < 16; lx++) {
                        int xSample = lx / stepXZ;
                        int sample = (xSample * countX + zSample) * countY + ySample;
                        int value = indices[sample];
                        if (value >= palette.length) {
                            throw new IOException("Invalid palette index in biome backup");
                        }
                        cellIndices[(ly << 8) | (lz << 4) | lx] = value;
                    }
                }
            }
            sections[s] = BiomeSectionData.of(palette, cellIndices);
        }
        return new ChunkBiomeBackup<>(minY, maxY, sections);
    }

    /**
     * 解析 v2 按区块段的群系快照载荷。
     */
    private static <T> ChunkBiomeBackup<T> decodeSectionsV2(DataInputStream in, Function<String, T> biomeResolver) throws IOException {
        int minY = in.readInt();
        int maxY = in.readInt();
        if (maxY <= minY || ((maxY - minY) % 16) != 0) {
            throw new IOException("Rangos inválidos");
        }
        int sectionCount = in.readInt();
        int expected = (maxY - minY) / 16;
        if (sectionCount != expected) {
            throw new IOException("Invalid section count " + sectionCount);
        }
        BiomeSectionData<T>[] sections = new BiomeSectionData[sectionCount];
        for (int s = 0; s < sectionCount; s++) {
            int paletteSize = in.readInt();
            if (paletteSize == 0) {
                sections[s] = null;
                continue;
            }
            if (paletteSize < 0 || paletteSize > 65535) {
                throw new IOException("Paleta inválida");
            }
            T[] palette = readPalette(in, paletteSize, biomeResolver);
            int bits = in.readUnsignedByte();
            long[] storage = null;
            if (bits > 0) {
                int longCount = in.readInt();
                if (longCount <= 0 || longCount > 100000) {
                    throw new IOException("Invalid biome storage length " + longCount);
                }
                storage = new long[longCount];
                for (int i = 0; i < longCount; i++) {
                    storage[i] = in.readLong();
                }
            }
            sections[s] = BiomeSectionData.fromRaw(palette, bits, storage);
        }
        return new ChunkBiomeBackup<>(minY, maxY, sections);
    }

    private static <T> T[] readPalette(DataInputStream in, int paletteSize, Function<String, T> biomeResolver) throws IOException {
        Object[] palette = new Object[paletteSize];
        for (int i = 0; i < paletteSize; ++i) {
            int length = in.readUnsignedShort();
            byte[] name = new byte[length];
            in.readFully(name);
            String biomeName = new String(name, StandardCharsets.UTF_8);
            T biome = biomeResolver.apply(biomeName);
            if (biome == null) {
                throw new IOException("Unknown biome in backup: " + biomeName);
            }
            palette[i] = biome;
        }
        @SuppressWarnings("unchecked")
        T[] typed = (T[]) palette;
        return typed;
    }
}
