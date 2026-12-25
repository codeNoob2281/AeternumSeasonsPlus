package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.Map;
import java.util.Objects;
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

final class FarmingChunkStore {
   private final NamespacedKey key;
   private BiConsumer<Chunk, FarmingChunkData> onVisualChange;
   private Predicate<Block> displayed = (block) -> false;
   private final Map<Key, Entry> loaded = new ConcurrentHashMap<>();
   private final Set<Key> empty = ConcurrentHashMap.newKeySet();

   void displays(FarmingDisplays visuals) {
      Objects.requireNonNull(visuals);
      this.displayed = visuals::displayed;
   }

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

   FarmingChunkData load(Chunk chunk) throws IOException {
      Key location = this.key(chunk);
      this.empty.remove(location);
      Entry entry = (Entry)this.loaded.get(location);
      if (entry != null) {
         return entry.data;
      } else {
         byte[] bytes = (byte[])chunk.getPersistentDataContainer().get(this.key, PersistentDataType.BYTE_ARRAY);
         FarmingChunkData data = bytes == null ? new FarmingChunkData() : FarmingChunkData.decode(bytes);
         Entry previous = (Entry)this.loaded.putIfAbsent(location, new Entry(data));
         return previous == null ? data : previous.data;
      }
   }

   FarmingChunkData find(Chunk chunk) throws IOException {
      Key location = this.key(chunk);
      Entry entry = (Entry)this.loaded.get(location);
      if (entry != null) {
         return entry.data;
      } else if (this.empty.contains(location)) {
         return null;
      } else if (!chunk.getPersistentDataContainer().has(this.key, PersistentDataType.BYTE_ARRAY)) {
         this.empty.add(location);
         return null;
      } else {
         return this.load(chunk);
      }
   }

   void dirty(Chunk chunk) {
      Entry entry = (Entry)this.loaded.get(this.key(chunk));
      if (entry == null) {
         throw new IllegalStateException("Chunk is not loaded in farming store");
      } else {
         entry.dirty = true;
      }
   }

   void flush(Chunk chunk) throws IOException {
      Entry entry = (Entry)this.loaded.get(this.key(chunk));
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

   private static record Key(UUID world, int x, int z) {
   }

   private static final class Entry {
      final FarmingChunkData data;
      boolean dirty;
      long visualRevision;

      Entry(FarmingChunkData data) {
         this.data = data;
      }
   }
}
