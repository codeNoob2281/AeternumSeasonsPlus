package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * 农业区块数据的读写入口。
 *
 * <p>把每个区块的 {@link FarmingChunkData} 以字节数组形式存于区块的持久化数据容器
 * （键 {@code farming_chunk_v1}），并在内存中缓存已加载区块及其脏标记。{@link #load}
 * 负责首次读取并解码，{@link #find} 在不加载空区块的前提下探测是否存在数据，
 * {@link #flush} 写回并仅在视觉版本变化时通知展示同步回调。</p>
 *
 * <p>另维护“确定没有数据”的区块键集合 {@code empty}，供 {@link #mayHaveData} 快速排除。</p>
 */
final class FarmingChunkStore {
    private final NamespacedKey key;
    private BiConsumer<Chunk, FarmingChunkData> onVisualChange;
    private Predicate<Block> displayed = (block) -> false;
    private final Map<Key, Entry> loaded = new ConcurrentHashMap<>();
    private final Set<Key> empty = ConcurrentHashMap.newKeySet();

    void displays(FarmingDisplays visuals) {
        this.displayed = visuals::displayed;
    }

    /**
     * 展示实体已接管该方块时，把小麦的展示年龄封顶为 2，避免展示模型与原版作物错位。
     */
    int carrierAge(Block block, int age) {
        return age > 2 && block.getType() == Material.WHEAT && this.displayed.test(block) ? 2 : age;
    }

    void onVisualChange(BiConsumer<Chunk, FarmingChunkData> callback) {
        this.onVisualChange = callback;
    }

    FarmingChunkStore(Plugin plugin) {
        this.key = new NamespacedKey(plugin, "farming_chunk_v1");
    }

    private Key key(Chunk chunk) {
        return new Key(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ());
    }

    /**
     * 读取区块数据；内存未命中时从持久化数据解码，无数据则创建空数据。
     * 并发加载同一区块时以先放入缓存的实例为准。
     */
    FarmingChunkData load(Chunk chunk) throws IOException {
        Key location = this.key(chunk);
        this.empty.remove(location);
        Entry entry = this.loaded.get(location);
        if (entry != null) {
            return entry.data;
        }

        byte[] bytes = chunk.getPersistentDataContainer().get(this.key, PersistentDataType.BYTE_ARRAY);
        FarmingChunkData data = bytes == null ? new FarmingChunkData() : FarmingChunkData.decode(bytes);
        Entry previous = this.loaded.putIfAbsent(location, new Entry(data));
        return previous == null ? data : previous.data;
    }

    /**
     * 只读查找区块数据：不创建也不加载空数据，未命中且无持久化数据时返回 {@code null}。
     */
    FarmingChunkData find(Chunk chunk) throws IOException {
        Key location = this.key(chunk);
        Entry entry = this.loaded.get(location);
        if (entry != null) {
            return entry.data;
        }
        if (this.empty.contains(location)) {
            return null;
        }
        if (!chunk.getPersistentDataContainer().has(this.key, PersistentDataType.BYTE_ARRAY)) {
            this.empty.add(location);
            return null;
        }
        return this.load(chunk);
    }

    void dirty(Chunk chunk) {
        Entry entry = this.loaded.get(this.key(chunk));
        if (entry == null) {
            throw new IllegalStateException("Chunk is not loaded in farming store");
        }
        entry.dirty = true;
    }

    /**
     * 将脏数据编码写回区块；若自上次刷新以来视觉版本变化，则触发展示同步回调。
     */
    void flush(Chunk chunk) throws IOException {
        Entry entry = this.loaded.get(this.key(chunk));
        if (entry != null && entry.dirty) {
            byte[] encoded = entry.data.encode();
            chunk.getPersistentDataContainer().set(this.key, PersistentDataType.BYTE_ARRAY, encoded);
            entry.dirty = false;
            if (entry.visualRevision != entry.data.visualRevision()) {
                entry.visualRevision = entry.data.visualRevision();
                if (this.onVisualChange != null) {
                    this.onVisualChange.accept(chunk, entry.data);
                }
            }
        }
    }

    void unload(Chunk chunk) throws IOException {
        this.flush(chunk);
        Key location = this.key(chunk);
        this.loaded.remove(location);
        this.empty.remove(location);
    }

    int loadedChunks() {
        return this.loaded.size();
    }

    boolean mayHaveData(UUID world, int chunkX, int chunkZ) {
        return !this.empty.contains(new Key(world, chunkX, chunkZ));
    }

    /**
     * 区块位置键（世界 UUID + 区块坐标）。
     */
    private record Key(UUID world, int x, int z) {
    }

    /**
     * 已加载区块的内存缓存条目。
     *
     * <p>{@code dirty} 表示有未写回的内容；{@code visualRevision} 记录上次刷新时的视觉版本，
     * 用于避免无视觉变化时重复触发同步回调。</p>
     */
    private static final class Entry {
        final FarmingChunkData data;
        boolean dirty;
        long visualRevision;

        Entry(FarmingChunkData data) {
            this.data = data;
        }
    }
}
