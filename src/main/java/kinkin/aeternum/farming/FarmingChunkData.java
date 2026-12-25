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

final class FarmingChunkData {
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
      return (Plant)this.plants.get(position);
   }

   Plant remove(Position position) {
      Plant old = (Plant)this.plants.remove(position);
      if (old != null) {
         ++this.visualRevision;
      }

      return old;
   }

   void put(Position position, Plant plant) {
      Objects.requireNonNull(position);
      Objects.requireNonNull(plant);
      if (!this.plants.containsKey(position) && this.plants.size() >= 65536) {
         throw new IllegalStateException("Too many plants");
      } else {
         Plant old = (Plant)this.plants.put(position, plant);
         if (old == null || !old.species().equals(plant.species()) || old.stage() != plant.stage()) {
            ++this.visualRevision;
         }

      }
   }

   boolean markGenerated(String species) {
      if (!validId(species)) {
         throw new IllegalArgumentException("Invalid species id");
      } else if (!this.generatedSpecies.contains(species) && this.generatedSpecies.size() >= 1024) {
         throw new IllegalStateException("Too many species");
      } else {
         return this.generatedSpecies.add(species);
      }
   }

   byte[] encode() throws IOException {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      DataOutputStream out = new DataOutputStream(bytes);

      try {
         out.writeInt(1095127089);
         out.writeByte(2);
         out.writeInt(this.generatedSpecies.size());

         for(String species : this.generatedSpecies) {
            writeId(out, species);
         }

         out.writeInt(this.plants.size());

         for(Map.Entry<Position, Plant> entry : this.plants.entrySet()) {
            Position p = (Position)entry.getKey();
            Plant plant = (Plant)entry.getValue();
            out.writeByte(p.x());
            out.writeShort(p.y());
            out.writeByte(p.z());
            writeId(out, plant.species());
            out.writeByte(plant.stage());
            out.writeLong(plant.progressTicks());
            out.writeBoolean(plant.natural());
            out.writeBoolean(plant.sapling());
         }
      } catch (Throwable var8) {
         try {
            out.close();
         } catch (Throwable var7) {
            var8.addSuppressed(var7);
         }

         throw var8;
      }

      out.close();
      return bytes.toByteArray();
   }

   static FarmingChunkData decode(byte[] bytes) throws IOException {
      Objects.requireNonNull(bytes);
      FarmingChunkData data = new FarmingChunkData();

      try {
         DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));

         try {
            int magic = in.readInt();
            int version = in.readUnsignedByte();
            if (magic != 1095127089 || version < 1 || version > 2) {
               throw new IOException("Unsupported farming data");
            }

            int count = bounded(in.readInt(), 1024);

            for(int i = 0; i < count; ++i) {
               if (!data.markGenerated(readId(in))) {
                  throw new IOException("Duplicate generation marker");
               }
            }

            count = bounded(in.readInt(), 65536);

            for(int i = 0; i < count; ++i) {
               Position pos = new Position(in.readUnsignedByte(), in.readShort(), in.readUnsignedByte());
               Plant plant = new Plant(readId(in), in.readUnsignedByte(), in.readLong(), in.readBoolean(), version >= 2 && in.readBoolean());
               if (data.plants.putIfAbsent(pos, plant) != null) {
                  throw new IOException("Duplicate plant position");
               }
            }

            if (in.read() != -1) {
               throw new IOException("Trailing farming data");
            }
         } catch (Throwable var10) {
            try {
               in.close();
            } catch (Throwable var9) {
               var10.addSuppressed(var9);
            }

            throw var10;
         }

         in.close();
         return data;
      } catch (IllegalStateException | IllegalArgumentException ex) {
         throw new IOException("Invalid farming data", ex);
      }
   }

   private static int bounded(int value, int max) throws IOException {
      if (value >= 0 && value <= max) {
         return value;
      } else {
         throw new IOException("Invalid farming record count");
      }
   }

   private static boolean validId(String id) {
      return id != null && id.matches("[a-z0-9_]{1,128}");
   }

   private static void writeId(DataOutputStream out, String id) throws IOException {
      byte[] raw = id.getBytes(StandardCharsets.UTF_8);
      out.writeByte(raw.length);
      out.write(raw);
   }

   private static String readId(DataInputStream in) throws IOException {
      int length = in.readUnsignedByte();
      if (length >= 1 && length <= 128) {
         byte[] raw = in.readNBytes(length);
         if (raw.length != length) {
            throw new EOFException("Truncated species id");
         } else {
            return new String(raw, StandardCharsets.UTF_8);
         }
      } else {
         throw new IOException("Invalid species id length");
      }
   }

   static record Position(int x, int y, int z) {
      Position(int x, int y, int z) {
         if (x >= 0 && x <= 15 && z >= 0 && z <= 15 && y >= -2048 && y <= 2047) {
            this.x = x;
            this.y = y;
            this.z = z;
         } else {
            throw new IllegalArgumentException("Invalid local plant position");
         }
      }
   }

   static record Plant(String species, int stage, long progressTicks, boolean natural, boolean sapling) {
      Plant(String species, int stage, long progressTicks, boolean natural) {
         this(species, stage, progressTicks, natural, false);
      }

      Plant(String species, int stage, long progressTicks, boolean natural, boolean sapling) {
         if (FarmingChunkData.validId(species) && stage >= 0 && stage <= 255 && progressTicks >= 0L) {
            this.species = species;
            this.stage = stage;
            this.progressTicks = progressTicks;
            this.natural = natural;
            this.sapling = sapling;
         } else {
            throw new IllegalArgumentException("Invalid plant data");
         }
      }
   }
}
