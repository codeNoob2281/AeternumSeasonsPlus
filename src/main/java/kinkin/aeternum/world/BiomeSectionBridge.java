package kinkin.aeternum.world;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Biome;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;
import java.util.stream.LongStream;

/**
 * Paper 26.4+ 区块段群系存储桥接。
 *
 * <p>26.4 起每个 16×16×16 区块段保存 4096 个按方块的群系单元（PalettedContainer），
 * 而 Bukkit 的 {@code World#setBiome} 一次只能写一个方块单元，逐格写入一个区块约 9.8 万次调用，
 * 会拖垮主线程。本类通过反射直接读写 {@code LevelChunkSection#biomes} 的调色板容器：
 * 读取走 {@code PalettedContainer#pack}，写入走 {@code PalettedContainer#unpack}；
 * 整段同色时为零位单值容器，写入开销与段大小无关。</p>
 *
 * <p>反射目标属于 NMS 内部 API，随版本可能变形。{@link #isSupported()} 首次调用时会做能力探测，
 * 关键签名带候选回退；若探测失败，所有读写会自动退回逐格 {@code World#setBiome} /
 * {@code World#getBiome} 的降级路径（慢但可用），并在启动时通过 {@link #logCapability(Logger)} 显式告警。</p>
 */
public final class BiomeSectionBridge {
    /**
     * 批量写入的结果：已写入 / 无需修改 / 写入失败（调用方据此决定是否记录“已应用”状态）。
     */
    public enum WriteResult {
        WRITTEN,
        UNCHANGED,
        FAILED
    }

    private static final Object LOCK = new Object();
    private static volatile boolean initialized;
    private static volatile boolean supported;
    private static volatile String failureDetail = "";
    private static boolean warnedFailure;

    private static Class<?> levelChunkClass;
    private static Method bukkitToHolder;
    private static Method holderToBukkit;
    private static Field strategyField;
    private static Method packMethod;
    private static Method unpackMethod;
    private static boolean unpackWithPresets;
    private static Constructor<?> packedDataConstructor;
    private static boolean packedDataWithBits;
    private static Method paletteEntriesMethod;
    private static Method storageMethod;
    private static Method bitsPerEntryMethod;
    private static Field biomesField;
    private static Method getSectionsMethod;
    private static Method markUnsavedMethod;
    private static Method dataResultGetOrThrow;
    private static final Map<Class<?>, Method> WORLD_HANDLE_METHODS = new HashMap<>();
    private static final Map<Class<?>, Method> CHUNK_ACCESSOR_METHODS = new HashMap<>();

    private BiomeSectionBridge() {
    }

    public static boolean isSupported() {
        ensureInitialized();
        return supported;
    }

    /**
     * 启动时做一次显式能力探测并把结论打到日志：可用（整段读写）或不可用（逐格降级）。
     */
    public static void logCapability(Logger logger) {
        ensureInitialized();
        if (supported) {
            logger.info("[BiomeSpoof] Biome section bridge ready (PalettedContainer bulk read/write)");
        } else {
            logger.warning("[BiomeSpoof] Biome section bridge unavailable (" + failureDetail
                    + "); biome spoof will fall back to per-block World#setBiome (slow)");
        }
    }

    private static void ensureInitialized() {
        if (initialized) {
            return;
        }
        synchronized (LOCK) {
            if (initialized) {
                return;
            }
            try {
                Class<?> craftBiome = Class.forName("org.bukkit.craftbukkit.block.CraftBiome");
                Class<?> holderClass = Class.forName("net.minecraft.core.Holder");
                bukkitToHolder = craftBiome.getMethod("bukkitToMinecraftHolder", Biome.class);
                holderToBukkit = craftBiome.getMethod("minecraftHolderToBukkit", holderClass);
                levelChunkClass = Class.forName("net.minecraft.world.level.chunk.LevelChunk");
                Class<?> palettedContainer = Class.forName("net.minecraft.world.level.chunk.PalettedContainer");
                Class<?> strategyClass = Class.forName("net.minecraft.world.level.chunk.Strategy");
                Class<?> packedDataClass = Class.forName("net.minecraft.world.level.chunk.PalettedContainerRO$PackedData");
                Class<?> dataResultClass = Class.forName("com.mojang.serialization.DataResult");
                Class<?> sectionClass = Class.forName("net.minecraft.world.level.chunk.LevelChunkSection");
                Class<?> chunkAccessClass = Class.forName("net.minecraft.world.level.chunk.ChunkAccess");

                strategyField = palettedContainer.getField("strategy");
                packMethod = palettedContainer.getMethod("pack", strategyClass);
                // 26.4 为 4 参 unpack(Strategy, PackedData, Object, Object[])；更早的版本是 3 参，作为候选回退
                try {
                    unpackMethod = palettedContainer.getMethod("unpack", strategyClass, packedDataClass, Object.class, Object[].class);
                    unpackWithPresets = true;
                } catch (NoSuchMethodException withoutPresets) {
                    unpackMethod = palettedContainer.getMethod("unpack", strategyClass, packedDataClass, Object.class);
                    unpackWithPresets = false;
                }
                // 26.4 的 PackedData 带 bitsPerEntry；无 bits 的 2 参构造作为候选回退
                try {
                    packedDataConstructor = packedDataClass.getConstructor(List.class, Optional.class, int.class);
                    packedDataWithBits = true;
                } catch (NoSuchMethodException withoutBits) {
                    packedDataConstructor = packedDataClass.getConstructor(List.class, Optional.class);
                    packedDataWithBits = false;
                }
                paletteEntriesMethod = packedDataClass.getMethod("paletteEntries");
                storageMethod = packedDataClass.getMethod("storage");
                bitsPerEntryMethod = packedDataClass.getMethod("bitsPerEntry");
                biomesField = sectionClass.getDeclaredField("biomes");
                biomesField.setAccessible(true);
                getSectionsMethod = chunkAccessClass.getMethod("getSections");
                markUnsavedMethod = chunkAccessClass.getMethod("markUnsaved");
                dataResultGetOrThrow = dataResultClass.getMethod("getOrThrow");
                supported = true;
            } catch (Throwable error) {
                supported = false;
                failureDetail = error.getClass().getSimpleName() + ": " + error.getMessage();
                logFailure(error);
            } finally {
                initialized = true;
            }
        }
    }

    /**
     * 读取整个区块所有区块段的原始群系。桥接不可用或失败时自动退回逐格读取。
     */
    public static ChunkBiomeBackup<Biome> captureChunk(World world, int chunkX, int chunkZ) {
        ensureInitialized();
        if (supported) {
            ChunkSections handle = open(world, chunkX, chunkZ);
            if (handle != null) {
                try {
                    BiomeSectionData<Biome>[] sections = new BiomeSectionData[handle.sections.length];
                    for (int i = 0; i < sections.length; i++) {
                        sections[i] = readSection(handle.sections[i]);
                    }
                    return new ChunkBiomeBackup<>(world.getMinHeight(), world.getMaxHeight(), sections);
                } catch (Throwable error) {
                    logFailure(error);
                }
            }
        }
        return captureChunkByBlock(world, chunkX, chunkZ);
    }

    /**
     * 写入指定区块段；数组里为 null 的段保持不变。任一段写入成功都会标记区块未保存。
     *
     * @return {@link WriteResult#WRITTEN} 已写入；{@link WriteResult#UNCHANGED} 无需修改；
     *         {@link WriteResult#FAILED} 写入失败（调用方不得据此认为伪装已生效）
     */
    public static WriteResult writeSections(World world, int chunkX, int chunkZ, BiomeSectionData<Biome>[] sections) {
        if (sections == null) {
            return WriteResult.FAILED;
        }
        boolean any = false;
        for (BiomeSectionData<Biome> section : sections) {
            if (section != null) {
                any = true;
                break;
            }
        }
        if (!any) {
            return WriteResult.UNCHANGED;
        }
        ensureInitialized();
        if (!supported) {
            return writeSectionsByBlock(world, chunkX, chunkZ, sections);
        }
        ChunkSections handle = open(world, chunkX, chunkZ);
        if (handle == null) {
            return writeSectionsByBlock(world, chunkX, chunkZ, sections);
        }
        boolean anyWritten = false;
        try {
            int count = Math.min(sections.length, handle.sections.length);
            for (int i = 0; i < count; i++) {
                BiomeSectionData<Biome> data = sections[i];
                if (data == null) {
                    continue;
                }
                writeSection(handle.sections[i], data);
                anyWritten = true;
            }
            if (anyWritten) {
                markUnsavedMethod.invoke(handle.chunk);
            }
            return anyWritten ? WriteResult.WRITTEN : WriteResult.UNCHANGED;
        } catch (Throwable error) {
            logFailure(error);
            if (anyWritten) {
                try {
                    markUnsavedMethod.invoke(handle.chunk);
                } catch (Throwable ignored) {
                }
            }
            return writeSectionsByBlock(world, chunkX, chunkZ, sections);
        }
    }

    /**
     * 逐格降级读取：用 {@code World#getBiome} 构建与桥接等价的全区块群系快照。
     */
    private static ChunkBiomeBackup<Biome> captureChunkByBlock(World world, int chunkX, int chunkZ) {
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight();
        int sectionCount = (maxY - minY) / 16;
        BiomeSectionData<Biome>[] sections = new BiomeSectionData[sectionCount];
        Biome[] cells = new Biome[BiomeSectionData.CELL_COUNT];
        int baseX = chunkX << 4;
        int baseZ = chunkZ << 4;
        for (int s = 0; s < sectionCount; s++) {
            int baseY = minY + s * 16;
            for (int ly = 0; ly < 16; ly++) {
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        cells[(ly << 8) | (lz << 4) | lx] = world.getBiome(baseX + lx, baseY + ly, baseZ + lz);
                    }
                }
            }
            sections[s] = BiomeSectionData.ofCells(cells);
        }
        return new ChunkBiomeBackup<>(minY, maxY, sections);
    }

    /**
     * 逐格降级写入：用 {@code World#setBiome} 写入与桥接等价的全区块群系快照。
     */
    private static WriteResult writeSectionsByBlock(World world, int chunkX, int chunkZ, BiomeSectionData<Biome>[] sections) {
        try {
            int baseX = chunkX << 4;
            int baseZ = chunkZ << 4;
            int minY = world.getMinHeight();
            int sectionCount = Math.min(sections.length, (world.getMaxHeight() - minY) / 16);
            boolean changed = false;
            for (int i = 0; i < sectionCount; i++) {
                BiomeSectionData<Biome> data = sections[i];
                if (data == null) {
                    continue;
                }
                int baseY = minY + i * 16;
                for (int ly = 0; ly < 16; ly++) {
                    for (int lz = 0; lz < 16; lz++) {
                        for (int lx = 0; lx < 16; lx++) {
                            int wx = baseX + lx;
                            int wy = baseY + ly;
                            int wz = baseZ + lz;
                            Biome biome = data.biomeAt(lx, ly, lz);
                            if (world.getBiome(wx, wy, wz) != biome) {
                                world.setBiome(wx, wy, wz, biome);
                                changed = true;
                            }
                        }
                    }
                }
            }
            return changed ? WriteResult.WRITTEN : WriteResult.UNCHANGED;
        } catch (Throwable error) {
            logFailure(error);
            return WriteResult.FAILED;
        }
    }

    private static ChunkSections open(World world, int chunkX, int chunkZ) {
        ensureInitialized();
        if (!supported) {
            return null;
        }
        try {
            Method handleMethod = WORLD_HANDLE_METHODS.computeIfAbsent(world.getClass(), cls -> {
                try {
                    Method method = cls.getMethod("getHandle");
                    method.trySetAccessible();
                    return method;
                } catch (NoSuchMethodException error) {
                    throw new IllegalStateException(error);
                }
            });
            Object level = handleMethod.invoke(world);
            Method chunkAccessor = CHUNK_ACCESSOR_METHODS.computeIfAbsent(level.getClass(), BiomeSectionBridge::findChunkAccessor);
            Object chunk = chunkAccessor.invoke(level, chunkX, chunkZ);
            Object[] sections = (Object[]) getSectionsMethod.invoke(chunk);
            return new ChunkSections(chunk, sections);
        } catch (Throwable error) {
            logFailure(error);
            return null;
        }
    }

    private static Method findChunkAccessor(Class<?> levelClass) {
        Method fallback = null;
        for (Method method : levelClass.getMethods()) {
            Class<?>[] parameters = method.getParameterTypes();
            if (parameters.length == 2
                    && parameters[0] == int.class
                    && parameters[1] == int.class
                    && levelChunkClass.isAssignableFrom(method.getReturnType())) {
                if ("getChunk".equals(method.getName())) {
                    method.trySetAccessible();
                    return method;
                }
                if (fallback == null) {
                    fallback = method;
                }
            }
        }
        if (fallback != null) {
            fallback.trySetAccessible();
            return fallback;
        }
        throw new IllegalStateException(levelClass.getName() + ".getChunk(int,int)");
    }

    private static BiomeSectionData<Biome> readSection(Object nmsSection) throws Exception {
        Object container = biomesField.get(nmsSection);
        if (container == null) {
            throw new IllegalStateException("section biome container missing");
        }
        Object strategy = strategyField.get(container);
        Object packed = packMethod.invoke(container, strategy);
        List<?> entries = (List<?>) paletteEntriesMethod.invoke(packed);
        if (entries == null || entries.isEmpty()) {
            throw new IllegalStateException("empty biome palette");
        }
        Biome[] palette = new Biome[entries.size()];
        for (int i = 0; i < palette.length; i++) {
            palette[i] = (Biome) holderToBukkit.invoke(null, entries.get(i));
        }
        Optional<?> storage = (Optional<?>) storageMethod.invoke(packed);
        long[] raw = storage != null && storage.isPresent() ? ((LongStream) storage.get()).toArray() : null;
        int bits = (Integer) bitsPerEntryMethod.invoke(packed);
        return BiomeSectionData.fromRaw(palette, bits, raw);
    }

    private static void writeSection(Object nmsSection, BiomeSectionData<Biome> data) throws Exception {
        Object container = biomesField.get(nmsSection);
        if (container == null) {
            throw new IllegalStateException("section biome container missing");
        }
        Object strategy = strategyField.get(container);
        List<Object> holders = new ArrayList<>(data.paletteSize());
        for (int i = 0; i < data.paletteSize(); i++) {
            holders.add(bukkitToHolder.invoke(null, data.paletteEntry(i)));
        }
        Optional<LongStream> storage = data.isUniform()
                ? Optional.empty()
                : Optional.of(LongStream.of(data.storageCopy()));
        Object packedData = packedDataWithBits
                ? packedDataConstructor.newInstance(holders, storage, data.bits())
                : packedDataConstructor.newInstance(holders, storage);
        Object result = unpackWithPresets
                ? unpackMethod.invoke(null, strategy, packedData, holders.get(0), null)
                : unpackMethod.invoke(null, strategy, packedData, holders.get(0));
        Object newContainer = dataResultGetOrThrow.invoke(result);
        biomesField.set(nmsSection, newContainer);
    }

    private static void logFailure(Throwable error) {
        synchronized (LOCK) {
            if (warnedFailure) {
                return;
            }
            warnedFailure = true;
        }
        Logger logger = Bukkit.getLogger();
        logger.warning("[AeternumSeasons][BiomeBridge] 区块段群系存储读写失败，已退回逐格 setBiome 降级路径: "
                + error.getClass().getSimpleName() + ": " + error.getMessage());
    }

    private static final class ChunkSections {
        private final Object chunk;
        private final Object[] sections;

        private ChunkSections(Object chunk, Object[] sections) {
            this.chunk = chunk;
            this.sections = sections;
        }
    }
}
