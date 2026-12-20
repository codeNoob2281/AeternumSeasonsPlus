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
 */
public final class BiomeSectionBridge {
    private static final Object LOCK = new Object();
    private static volatile boolean initialized;
    private static volatile boolean supported;
    private static boolean warnedFailure;

    private static Class<?> levelChunkClass;
    private static Method bukkitToHolder;
    private static Method holderToBukkit;
    private static Field strategyField;
    private static Method packMethod;
    private static Method unpackMethod;
    private static Constructor<?> packedDataConstructor;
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
                unpackMethod = palettedContainer.getMethod("unpack", strategyClass, packedDataClass, Object.class, Object[].class);
                packedDataConstructor = packedDataClass.getConstructor(List.class, Optional.class, int.class);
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
                logFailure(error);
            } finally {
                initialized = true;
            }
        }
    }

    /**
     * 读取整个区块所有区块段的原始群系；桥接不可用或失败时返回 null。
     */
    public static ChunkBiomeBackup captureChunk(World world, int chunkX, int chunkZ) {
        ChunkSections handle = open(world, chunkX, chunkZ);
        if (handle == null) {
            return null;
        }
        try {
            BiomeSectionData[] sections = new BiomeSectionData[handle.sections.length];
            for (int i = 0; i < sections.length; i++) {
                sections[i] = readSection(handle.sections[i]);
            }
            return new ChunkBiomeBackup(world.getMinHeight(), world.getMaxHeight(), sections);
        } catch (Throwable error) {
            logFailure(error);
            return null;
        }
    }

    /**
     * 写入指定区块段；数组里为 null 的段保持不变。任一段写入成功都会标记区块未保存。
     */
    public static boolean writeSections(World world, int chunkX, int chunkZ, BiomeSectionData[] sections) {
        if (sections == null) {
            return false;
        }
        ChunkSections handle = open(world, chunkX, chunkZ);
        if (handle == null) {
            return false;
        }
        boolean any = false;
        try {
            int count = Math.min(sections.length, handle.sections.length);
            for (int i = 0; i < count; i++) {
                BiomeSectionData data = sections[i];
                if (data == null) {
                    continue;
                }
                writeSection(handle.sections[i], data);
                any = true;
            }
            if (any) {
                markUnsavedMethod.invoke(handle.chunk);
            }
            return any;
        } catch (Throwable error) {
            logFailure(error);
            if (any) {
                try {
                    markUnsavedMethod.invoke(handle.chunk);
                } catch (Throwable ignored) {
                }
            }
            return false;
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

    private static BiomeSectionData readSection(Object nmsSection) throws Exception {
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

    private static void writeSection(Object nmsSection, BiomeSectionData data) throws Exception {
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
        Object packedData = packedDataConstructor.newInstance(holders, storage, data.bits());
        Object result = unpackMethod.invoke(null, strategy, packedData, holders.get(0), null);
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
        logger.warning("[AeternumSeasons][BiomeBridge] 区块段群系存储读写失败，群系伪装不可用: "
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
