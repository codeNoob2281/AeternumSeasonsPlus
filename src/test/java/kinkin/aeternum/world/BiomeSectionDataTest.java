package kinkin.aeternum.world;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BiomeSectionDataTest {
    private final String plains = "plains";
    private final String forest = "forest";
    private final String ocean = "ocean";

    @Test
    void uniformKeepsSingleValueWithoutStorage() {
        BiomeSectionData<String> data = BiomeSectionData.uniform(plains);

        assertTrue(data.isUniform());
        assertEquals(0, data.bits());
        assertEquals(1, data.paletteSize());
        assertSame(plains, data.paletteEntry(0));
        assertEquals(1, data.countsByPaletteIndex().length);
        assertEquals(BiomeSectionData.CELL_COUNT, data.countsByPaletteIndex()[0]);
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    assertSame(plains, data.biomeAt(x, y, z));
                }
            }
        }
    }

    @Test
    void ofCellsRoundTripsAll4096Cells() {
        String[] cells = new String[BiomeSectionData.CELL_COUNT];
        for (int i = 0; i < cells.length; i++) {
            cells[i] = i % 3 == 0 ? plains : (i % 3 == 1 ? forest : ocean);
        }

        BiomeSectionData<String> data = BiomeSectionData.ofCells(cells);

        assertEquals(3, data.paletteSize());
        assertEquals(2, data.bits());
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    assertSame(cells[(y << 8) | (z << 4) | x], data.biomeAt(x, y, z));
                }
            }
        }
        int[] counts = data.countsByPaletteIndex();
        assertEquals(BiomeSectionData.CELL_COUNT, counts[0] + counts[1] + counts[2]);
    }

    @Test
    void cellIndexOrderIsXFastestThenZThenY() {
        String[] cells = new String[BiomeSectionData.CELL_COUNT];
        for (int i = 0; i < cells.length; i++) {
            cells[i] = i == (5 << 8 | 7 << 4 | 3) ? forest : plains;
        }

        BiomeSectionData<String> data = BiomeSectionData.ofCells(cells);

        assertSame(forest, data.biomeAt(3, 5, 7));
        assertSame(plains, data.biomeAt(7, 5, 3));
    }

    @Test
    void ofDropsUnusedPaletteEntries() {
        String[] palette = {plains, forest, ocean};
        int[] indices = new int[BiomeSectionData.CELL_COUNT];
        for (int i = 0; i < indices.length; i++) {
            indices[i] = i % 2 == 0 ? 0 : 2;
        }

        BiomeSectionData<String> data = BiomeSectionData.of(palette, indices);

        assertEquals(2, data.paletteSize());
        assertEquals(1, data.bits());
        assertSame(plains, data.biomeAt(0, 0, 0));
        assertSame(ocean, data.biomeAt(1, 0, 0));
    }

    @Test
    void fromRawAcceptsCanonicalStorage() {
        String[] cells = new String[BiomeSectionData.CELL_COUNT];
        for (int i = 0; i < cells.length; i++) {
            cells[i] = i % 2 == 0 ? plains : forest;
        }
        BiomeSectionData<String> source = BiomeSectionData.ofCells(cells);
        String[] palette = {source.paletteEntry(0), source.paletteEntry(1)};

        BiomeSectionData<String> copy = BiomeSectionData.fromRaw(palette, source.bits(), source.storageCopy());

        assertEquals(source, copy);
    }

    @Test
    void fromRawRepacksWhenBitsDoNotMatchPaletteSize() {
        int bits = 4;
        int valuesPerLong = 64 / bits;
        long[] storage = new long[(BiomeSectionData.CELL_COUNT + valuesPerLong - 1) / valuesPerLong];
        int[] indices = new int[BiomeSectionData.CELL_COUNT];
        for (int i = 0; i < indices.length; i++) {
            indices[i] = i % 2;
            storage[i / valuesPerLong] |= (long) indices[i] << ((i % valuesPerLong) * bits);
        }

        BiomeSectionData<String> data = BiomeSectionData.fromRaw(new String[]{plains, forest}, bits, storage);

        assertEquals(1, data.bits());
        assertSame(plains, data.biomeAt(0, 0, 0));
        assertSame(forest, data.biomeAt(1, 0, 0));
    }

    @Test
    void fromRawRejectsOutOfRangePaletteIndex() {
        long[] storage = new long[256];
        storage[0] = 3L; // bits=4, 第一个单元的值 3 超出 2 项调色板

        assertThrows(IllegalArgumentException.class,
                () -> BiomeSectionData.fromRaw(new String[]{plains, forest}, 4, storage));
    }

    @Test
    void invalidInputsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> BiomeSectionData.uniform(null));
        assertThrows(IllegalArgumentException.class, () -> BiomeSectionData.ofCells(new String[10]));
        assertThrows(IllegalArgumentException.class,
                () -> BiomeSectionData.of(new String[]{plains}, new int[10]));
        assertThrows(IllegalArgumentException.class,
                () -> BiomeSectionData.fromRaw(new String[]{plains, forest}, 4, new long[1]));
    }

    @Test
    void bitsScaleWithPaletteSize() {
        String[] pool = new String[33];
        for (int i = 0; i < pool.length; i++) {
            pool[i] = "b" + i;
        }
        int[] sizes = {1, 2, 3, 4, 5, 8, 9, 16, 17, 32};
        int[] expectedBits = {0, 1, 2, 2, 3, 3, 4, 4, 5, 5};
        for (int i = 0; i < sizes.length; i++) {
            String[] cells = new String[BiomeSectionData.CELL_COUNT];
            for (int c = 0; c < cells.length; c++) {
                cells[c] = pool[c % sizes[i]];
            }
            assertEquals(expectedBits[i], BiomeSectionData.ofCells(cells).bits(), "palette size " + sizes[i]);
        }
    }

    @Test
    void fillBiomesExpandsBackToCells() {
        String[] cells = new String[BiomeSectionData.CELL_COUNT];
        for (int i = 0; i < cells.length; i++) {
            cells[i] = i % 4 == 0 ? forest : plains;
        }
        BiomeSectionData<String> data = BiomeSectionData.ofCells(cells);
        String[] out = new String[BiomeSectionData.CELL_COUNT];

        data.fillBiomes(out);

        assertArrayEquals(cells, out);
    }

    @Test
    void equalityComparesPaletteAndStorage() {
        String[] allPlains = new String[BiomeSectionData.CELL_COUNT];
        Arrays.fill(allPlains, plains);
        BiomeSectionData<String> a = BiomeSectionData.ofCells(allPlains);
        BiomeSectionData<String> b = BiomeSectionData.uniform(plains);
        BiomeSectionData<String> c = BiomeSectionData.uniform(forest);

        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertNotEquals(b, c);
        assertFalse(b.equals(null));
    }
}
