package kinkin.aeternum.world;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BiomeBackupCodecTest {
    private final String plains = "plains";
    private final String forest = "forest";
    private final String ocean = "ocean";
    private final Map<String, String> registry = Map.of(plains, plains, forest, forest, ocean, ocean);

    private BiomeSectionData<String> mixedSection() {
        String[] cells = new String[BiomeSectionData.CELL_COUNT];
        for (int i = 0; i < cells.length; i++) {
            cells[i] = i % 5 == 0 ? forest : (i % 17 == 0 ? ocean : plains);
        }
        return BiomeSectionData.ofCells(cells);
    }

    private ChunkBiomeBackup<String> sampleBackup() {
        return new ChunkBiomeBackup<>(0, 32,
                new BiomeSectionData[]{mixedSection(), BiomeSectionData.uniform(plains)});
    }

    private static void assertSameCells(ChunkBiomeBackup<String> expected, ChunkBiomeBackup<String> actual) {
        assertEquals(expected.minY(), actual.minY());
        assertEquals(expected.maxY(), actual.maxY());
        assertEquals(expected.sectionCount(), actual.sectionCount());
        for (int s = 0; s < expected.sectionCount(); s++) {
            BiomeSectionData<String> e = expected.section(s);
            BiomeSectionData<String> a = actual.section(s);
            if (e == null) {
                assertNull(a);
                continue;
            }
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        assertSame(e.biomeAt(x, y, z), a.biomeAt(x, y, z),
                                "cell " + x + "," + y + "," + z + " in section " + s);
                    }
                }
            }
        }
    }

    @Test
    void v2RoundTripKeepsAllCells() throws IOException {
        ChunkBiomeBackup<String> original = sampleBackup();

        byte[] payload = BiomeBackupCodec.encode(original, s -> s);
        ChunkBiomeBackup<String> decoded = BiomeBackupCodec.decode(payload, registry::get);

        assertSameCells(original, decoded);
    }

    @Test
    void v2RoundTripKeepsNullSections() throws IOException {
        ChunkBiomeBackup<String> original = new ChunkBiomeBackup<>(0, 32,
                new BiomeSectionData[]{null, BiomeSectionData.uniform(forest)});

        ChunkBiomeBackup<String> decoded = BiomeBackupCodec.decode(
                BiomeBackupCodec.encode(original, s -> s), registry::get);

        assertNull(decoded.section(0));
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    assertSame(forest, decoded.biomeAt(x, 16 + y, z));
                }
            }
        }
    }

    @Test
    void decodeRejectsBadMagicOrVersion() throws IOException {
        assertThrows(IOException.class, () -> BiomeBackupCodec.decode(header(0, BiomeBackupCodec.VERSION_SECTIONS), registry::get));
        assertThrows(IOException.class, () -> BiomeBackupCodec.decode(header(BiomeBackupCodec.MAGIC, 99), registry::get));
    }

    @Test
    void decodeRejectsUnknownBiomeName() throws IOException {
        ChunkBiomeBackup<String> backup = new ChunkBiomeBackup<>(0, 16,
                new BiomeSectionData[]{BiomeSectionData.uniform(plains)});
        byte[] payload = BiomeBackupCodec.encode(backup, s -> s);
        assertThrows(IOException.class, () -> BiomeBackupCodec.decode(payload, name -> null));
    }

    @Test
    void legacyV1ByteIndicesExpandToBlockCells() throws IOException {
        int stepXZ = 4;
        int stepY = 4;
        int minY = 0;
        int maxY = 32;
        String[] names = {"plains", "forest"};
        int countX = (16 + stepXZ - 1) / stepXZ;
        int countY = (maxY - minY + stepY - 1) / stepY;
        int count = countX * countX * countY;
        int[] indices = new int[count];
        for (int i = 0; i < count; i++) {
            indices[i] = (i * 7 + 3) % 2;
        }

        byte[] payload = legacyPayload(stepXZ, stepY, minY, maxY, names, true, indices);
        ChunkBiomeBackup<String> decoded = BiomeBackupCodec.decode(payload, registry::get);

        assertEquals(minY, decoded.minY());
        assertEquals(maxY, decoded.maxY());
        assertEquals(2, decoded.sectionCount());
        for (int s = 0; s < 2; s++) {
            for (int ly = 0; ly < 16; ly++) {
                int ySample = (s * 16 + ly - minY) / stepY;
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        int sample = ((lx / stepXZ) * countX + (lz / stepXZ)) * countY + ySample;
                        String expected = indices[sample] == 0 ? plains : forest;
                        assertSame(expected, decoded.biomeAt(lx, ly, lz));
                    }
                }
            }
        }
    }

    @Test
    void legacyV1ShortIndicesAreSupported() throws IOException {
        int stepXZ = 4;
        int stepY = 8;
        int minY = 0;
        int maxY = 32;
        String[] names = {"plains", "forest", "ocean"};
        int countX = (16 + stepXZ - 1) / stepXZ;
        int countY = (maxY - minY + stepY - 1) / stepY;
        int count = countX * countX * countY;
        int[] indices = new int[count];
        for (int i = 0; i < count; i++) {
            indices[i] = i % 3;
        }

        ChunkBiomeBackup<String> decoded = BiomeBackupCodec.decode(
                legacyPayload(stepXZ, stepY, minY, maxY, names, false, indices), registry::get);

        assertEquals(2, decoded.sectionCount());
        assertSame(plains, decoded.biomeAt(0, 0, 0));
        assertSame(forest, decoded.biomeAt(4, 0, 0));
        assertSame(ocean, decoded.biomeAt(8, 0, 0));
    }

    @Test
    void legacyV1RejectsGridSizeMismatch() throws IOException {
        int[] wrong = new int[10];
        byte[] payload = legacyPayload(4, 4, 0, 32, new String[]{"plains"}, true, wrong);
        assertThrows(IOException.class, () -> BiomeBackupCodec.decode(payload, registry::get));
    }

    private static byte[] legacyPayload(int stepXZ, int stepY, int minY, int maxY, String[] names,
                                        boolean useByte, int[] indices) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(BiomeBackupCodec.MAGIC);
            out.writeByte(BiomeBackupCodec.VERSION_LEGACY);
            out.writeByte(stepXZ);
            out.writeByte(stepY);
            out.writeInt(minY);
            out.writeInt(maxY);
            out.writeInt(names.length);
            for (String name : names) {
                byte[] raw = name.getBytes(StandardCharsets.UTF_8);
                out.writeShort(raw.length);
                out.write(raw);
            }
            out.writeInt(indices.length);
            out.writeBoolean(useByte);
            for (int index : indices) {
                if (useByte) {
                    out.writeByte(index);
                } else {
                    out.writeShort(index);
                }
            }
        }
        return bytes.toByteArray();
    }

    private static byte[] header(int magic, int version) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(magic);
            out.writeByte(version);
        }
        return bytes.toByteArray();
    }
}
