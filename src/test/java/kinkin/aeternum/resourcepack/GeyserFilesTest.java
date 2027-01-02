package kinkin.aeternum.resourcepack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Geyser 文件首装、一致跳过、补缺、冲突保护与失败回滚测试。
 */
class GeyserFilesTest {
    private static final byte[] MCPACK = "mcpack-content".getBytes(StandardCharsets.UTF_8);
    private static final byte[] MAPPING = "{\"mapping\":true}".getBytes(StandardCharsets.UTF_8);
    private static final String MCPACK_TARGET = "packs/AeternumSeasons-Farming.mcpack";
    private static final String MAPPING_TARGET = "custom_mappings/aeternumseasons-farming.json";

    @TempDir
    Path tempDir;

    @Test
    void firstInstallWritesBothFiles() throws IOException {
        GeyserFiles.Result result = GeyserFiles.install(this.tempDir, MCPACK, MAPPING);
        assertEquals(GeyserFiles.Outcome.INSTALLED, result.outcome());
        assertArrayEquals(MCPACK, Files.readAllBytes(this.tempDir.resolve(MCPACK_TARGET)));
        assertArrayEquals(MAPPING, Files.readAllBytes(this.tempDir.resolve(MAPPING_TARGET)));
    }

    @Test
    void identicalFilesAreSkippedWithoutRewrite() throws IOException, InterruptedException {
        assertEquals(GeyserFiles.Outcome.INSTALLED,
                GeyserFiles.install(this.tempDir, MCPACK, MAPPING).outcome());
        Path mcpack = this.tempDir.resolve(MCPACK_TARGET);
        Path mapping = this.tempDir.resolve(MAPPING_TARGET);
        long mcpackModified = Files.getLastModifiedTime(mcpack).toMillis();
        long mappingModified = Files.getLastModifiedTime(mapping).toMillis();
        Thread.sleep(30);
        GeyserFiles.Result second = GeyserFiles.install(this.tempDir, MCPACK, MAPPING);
        assertEquals(GeyserFiles.Outcome.UNCHANGED, second.outcome());
        assertEquals(mcpackModified, Files.getLastModifiedTime(mcpack).toMillis());
        assertEquals(mappingModified, Files.getLastModifiedTime(mapping).toMillis());
    }

    @Test
    void missingMemberIsFilledWhenExistingMemberMatches() throws IOException, InterruptedException {
        GeyserFiles.install(this.tempDir, MCPACK, MAPPING);
        Path mapping = this.tempDir.resolve(MAPPING_TARGET);
        Files.delete(mapping);
        Path mcpack = this.tempDir.resolve(MCPACK_TARGET);
        long mcpackModified = Files.getLastModifiedTime(mcpack).toMillis();
        Thread.sleep(30);
        GeyserFiles.Result result = GeyserFiles.install(this.tempDir, MCPACK, MAPPING);
        assertEquals(GeyserFiles.Outcome.FILLED_MISSING, result.outcome());
        assertArrayEquals(MAPPING, Files.readAllBytes(mapping));
        assertEquals(mcpackModified, Files.getLastModifiedTime(mcpack).toMillis());

        Files.delete(mcpack);
        GeyserFiles.Result packOnly = GeyserFiles.install(this.tempDir, MCPACK, MAPPING);
        assertEquals(GeyserFiles.Outcome.FILLED_MISSING, packOnly.outcome());
        assertArrayEquals(MCPACK, Files.readAllBytes(mcpack));
    }

    @Test
    void conflictingExistingFileLeavesWholeGroupUntouched() throws IOException {
        Files.createDirectories(this.tempDir.resolve("custom_mappings"));
        byte[] custom = "owner-custom".getBytes(StandardCharsets.UTF_8);
        Path mapping = this.tempDir.resolve(MAPPING_TARGET);
        Files.write(mapping, custom);
        GeyserFiles.Result result = GeyserFiles.install(this.tempDir, MCPACK, MAPPING);
        assertEquals(GeyserFiles.Outcome.CONFLICT, result.outcome());
        assertFalse(Files.exists(this.tempDir.resolve(MCPACK_TARGET)));
        assertArrayEquals(custom, Files.readAllBytes(mapping));
    }

    @Test
    void directoryAtTargetPathIsTreatedAsConflict() throws IOException {
        Files.createDirectories(this.tempDir.resolve(MAPPING_TARGET));
        GeyserFiles.Result result = GeyserFiles.install(this.tempDir, MCPACK, MAPPING);
        assertEquals(GeyserFiles.Outcome.CONFLICT, result.outcome());
        assertFalse(Files.exists(this.tempDir.resolve(MCPACK_TARGET)));
        assertTrue(Files.isDirectory(this.tempDir.resolve(MAPPING_TARGET)));
    }

    @Test
    void failedSecondWriteRollsBackCreatedFirstFile() throws IOException {
        // custom_mappings 是普通文件时，第二个目标无法创建父目录；此前写入的 mcpack 必须被清理。
        Path blocker = this.tempDir.resolve("custom_mappings");
        Files.writeString(blocker, "blocker", StandardCharsets.UTF_8);
        GeyserFiles.Result result = GeyserFiles.install(this.tempDir, MCPACK, MAPPING);
        assertEquals(GeyserFiles.Outcome.FAILED, result.outcome());
        assertFalse(Files.exists(this.tempDir.resolve(MCPACK_TARGET)));
        assertEquals("blocker", Files.readString(blocker, StandardCharsets.UTF_8));
    }

    @Test
    void emptySourceIsRejected() {
        assertEquals(GeyserFiles.Outcome.FAILED,
                GeyserFiles.install(this.tempDir, new byte[0], MAPPING).outcome());
        assertEquals(GeyserFiles.Outcome.FAILED,
                GeyserFiles.install(this.tempDir, MCPACK, new byte[0]).outcome());
        assertEquals(GeyserFiles.Outcome.FAILED,
                GeyserFiles.install(null, MCPACK, MAPPING).outcome());
    }
}
