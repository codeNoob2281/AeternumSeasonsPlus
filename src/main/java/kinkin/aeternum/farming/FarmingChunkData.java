package kinkin.aeternum.farming;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 单个区块内持久化植物数据的二进制模型。
 *
 * <p>保存区块内自定义植物（按区块内局部坐标 {@link Position} 索引）、已标记为自然生成的
 * 物种集合，以及用于展示同步的 {@code visualRevision}。数据以紧凑的二进制格式写入区块
 * 持久化数据容器（见 {@link FarmingChunkStore}）：大端序、物种 id 为 1 字节长度前缀的
 * UTF-8 字符串，版本 2 起追加 {@code sapling} 标记。</p>
 *
 * <p>解码时对数量、id 长度与坐标范围做严格校验，避免损坏或恶意的数据导致异常内存分配。
 * 任何新增/删除/外观变化都会递增 {@code visualRevision}，供 {@link FarmingDisplays} 判断是否需要同步。</p>
 */
final class FarmingChunkData {
    /** 文件头魔数（大端序写入后即 ASCII "APF1"），用于快速识别非法数据。 */
    private static final int MAGIC = 1095127089;
    private static final int VERSION = 2;
    private static final int MAX_PLANTS = 65536;
    private static final int MAX_SPECIES = 1024;
    private static final int MAX_ID_BYTES = 128;
    private long visualRevision;
    private final Map<Position, Plant> plants = new LinkedHashMap<>();
    private final Set<String> generatedSpecies = new LinkedHashSet<>();

    long visualRevision() {
        return this.visualRevision;
    }

    Map<Position, Plant> plants() {
        return Collections.unmodifiableMap(this.plants);
    }

    Set<String> generatedSpecies() {
        return Collections.unmodifiableSet(this.generatedSpecies);
    }

    Plant get(Position position) {
        return this.plants.get(position);
    }

    Plant remove(Position position) {
        Plant old = this.plants.remove(position);
        if (old != null) {
            ++this.visualRevision;
        }
        return old;
    }

    void put(Position position, Plant plant) {
        Objects.requireNonNull(position);
        Objects.requireNonNull(plant);
        if (!this.plants.containsKey(position) && this.plants.size() >= MAX_PLANTS) {
            throw new IllegalStateException("Too many plants");
        }

        Plant old = this.plants.put(position, plant);
        // 只有新位置或物种/阶段变化才影响展示，进度 tick 的变化不需要刷新视觉。
        if (old == null || !old.species().equals(plant.species()) || old.stage() != plant.stage()) {
            ++this.visualRevision;
        }
    }

    boolean markGenerated(String species) {
        if (!validId(species)) {
            throw new IllegalArgumentException("Invalid species id");
        }
        if (!this.generatedSpecies.contains(species) && this.generatedSpecies.size() >= MAX_SPECIES) {
            throw new IllegalStateException("Too many species");
        }
        return this.generatedSpecies.add(species);
    }

    byte[] encode() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeByte(VERSION);
            out.writeInt(this.generatedSpecies.size());
            for (String species : this.generatedSpecies) {
                writeId(out, species);
            }

            out.writeInt(this.plants.size());
            for (Map.Entry<Position, Plant> entry : this.plants.entrySet()) {
                Position p = entry.getKey();
                Plant plant = entry.getValue();
                out.writeByte(p.x());
                out.writeShort(p.y());
                out.writeByte(p.z());
                writeId(out, plant.species());
                out.writeByte(plant.stage());
                out.writeLong(plant.progressTicks());
                out.writeBoolean(plant.natural());
                out.writeBoolean(plant.sapling());
            }
        }
        return bytes.toByteArray();
    }

    static FarmingChunkData decode(byte[] bytes) throws IOException {
        Objects.requireNonNull(bytes);
        FarmingChunkData data = new FarmingChunkData();

        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            int magic = in.readInt();
            int version = in.readUnsignedByte();
            if (magic != MAGIC || version < 1 || version > VERSION) {
                throw new IOException("Unsupported farming data");
            }

            int count = bounded(in.readInt(), MAX_SPECIES);
            for (int i = 0; i < count; i++) {
                if (!data.markGenerated(readId(in))) {
                    throw new IOException("Duplicate generation marker");
                }
            }

            count = bounded(in.readInt(), MAX_PLANTS);
            for (int i = 0; i < count; i++) {
                Position pos = new Position(in.readUnsignedByte(), in.readShort(), in.readUnsignedByte());
                Plant plant = new Plant(readId(in), in.readUnsignedByte(), in.readLong(), in.readBoolean(), version >= 2 && in.readBoolean());
                if (data.plants.putIfAbsent(pos, plant) != null) {
                    throw new IOException("Duplicate plant position");
                }
            }

            if (in.read() != -1) {
                throw new IOException("Trailing farming data");
            }
            return data;
        } catch (IllegalStateException | IllegalArgumentException ex) {
            // 记录数量超限、id 非法或坐标越界统一视为数据损坏。
            throw new IOException("Invalid farming data", ex);
        }
    }

    private static int bounded(int value, int max) throws IOException {
        if (value < 0 || value > max) {
            throw new IOException("Invalid farming record count");
        }
        return value;
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[a-z0-9_]{1," + MAX_ID_BYTES + "}");
    }

    private static void writeId(DataOutputStream out, String id) throws IOException {
        byte[] raw = id.getBytes(StandardCharsets.UTF_8);
        out.writeByte(raw.length);
        out.write(raw);
    }

    private static String readId(DataInputStream in) throws IOException {
        int length = in.readUnsignedByte();
        if (length < 1 || length > MAX_ID_BYTES) {
            throw new IOException("Invalid species id length");
        }
        byte[] raw = in.readNBytes(length);
        if (raw.length != length) {
            throw new EOFException("Truncated species id");
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    /**
     * 区块内局部坐标（x/z 为 0–15，y 为世界高度范围内的绝对坐标）。
     */
    record Position(int x, int y, int z) {
        Position {
            if (x < 0 || x > 15 || z < 0 || z > 15 || y < -2048 || y > 2047) {
                throw new IllegalArgumentException("Invalid local plant position");
            }
        }
    }

    /**
     * 单株植物的持久化状态。
     *
     * @param species       物种 id，需匹配 {@code [a-z0-9_]{1,128}}
     * @param stage         当前年龄阶段（0–255）
     * @param progressTicks 当前阶段已累积的生长 tick，不可为负
     * @param natural       是否自然生成（野生）植物
     * @param sapling       是否为树苗（版本 2 起持久化）
     */
    record Plant(String species, int stage, long progressTicks, boolean natural, boolean sapling) {
        Plant {
            if (!FarmingChunkData.validId(species) || stage < 0 || stage > 255 || progressTicks < 0L) {
                throw new IllegalArgumentException("Invalid plant data");
            }
        }

        Plant(String species, int stage, long progressTicks, boolean natural) {
            this(species, stage, progressTicks, natural, false);
        }
    }
}
