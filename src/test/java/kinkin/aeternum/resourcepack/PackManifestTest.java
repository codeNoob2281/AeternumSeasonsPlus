package kinkin.aeternum.resourcepack;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JAR 内清单解析与版本/哈希/发布坐标校验测试。
 */
class PackManifestTest {
    private static final String SHA1 = "0123456789abcdef0123456789abcdef01234567";
    private static final String RELEASE_URL =
            "https://github.com/codeNoob2281/AeternumSeasonsPlus/releases/download/v5.0.0-release/AeternumSeasons-Farming.zip";

    @Test
    void validDevelopmentManifestParses() throws Exception {
        PackManifest manifest = parse("""
                schema=1
                channel=development
                version=5.0.0
                java.sha1=%s
                java.size=1234
                """.formatted(SHA1));
        assertFalse(manifest.isRelease());
        assertEquals("development", manifest.channel());
        assertEquals("5.0.0", manifest.version());
        assertEquals(SHA1, manifest.javaSha1());
        assertEquals(1234, manifest.javaSize());
        assertNull(manifest.tag());
        assertNull(manifest.javaUrl());
    }

    @Test
    void validReleaseManifestParses() throws Exception {
        PackManifest manifest = parse("""
                schema=1
                channel=release
                version=5.0.0
                tag=v5.0.0-release
                java.url=%s
                java.sha1=%s
                java.size=1234
                """.formatted(RELEASE_URL, SHA1));
        assertTrue(manifest.isRelease());
        assertEquals("v5.0.0-release", manifest.tag());
        assertEquals(RELEASE_URL, manifest.javaUrl());
    }

    @Test
    void developmentManifestRejectsReleaseCoordinates() {
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=development
                version=5.0.0
                tag=v5.0.0-release
                java.sha1=%s
                java.size=1234
                """.formatted(SHA1)));
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=development
                version=5.0.0
                java.sha1=%s
                java.url=%s
                java.size=1234
                """.formatted(SHA1, RELEASE_URL)));
    }

    @Test
    void releaseManifestRequiresTagAndUrl() {
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=release
                version=5.0.0
                java.sha1=%s
                java.size=1234
                """.formatted(SHA1)));
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=release
                version=5.0.0
                tag=v5.0.0-release
                java.sha1=%s
                java.size=1234
                """.formatted(SHA1)));
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=release
                version=5.0.0
                tag=bad tag
                java.url=%s
                java.sha1=%s
                java.size=1234
                """.formatted(RELEASE_URL, SHA1)));
    }

    @Test
    void rejectsBadSchemaVersionHashSizeAndMissingFields() {
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=2
                channel=development
                version=5.0.0
                java.sha1=%s
                java.size=1234
                """.formatted(SHA1)));
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=beta
                version=5.0.0
                java.sha1=%s
                java.size=1234
                """.formatted(SHA1)));
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=development
                version=5.0.1
                java.sha1=%s
                java.size=1234
                """.formatted(SHA1)));
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=development
                version=5.0.0
                java.sha1=%s
                java.size=1234
                """.formatted(SHA1.toUpperCase())));
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=development
                version=5.0.0
                java.sha1=abc
                java.size=1234
                """));
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=development
                version=5.0.0
                java.sha1=%s
                java.size=0
                """.formatted(SHA1)));
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=development
                version=5.0.0
                java.sha1=%s
                java.size=abc
                """.formatted(SHA1)));
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=development
                version=5.0.0
                java.size=1234
                """));
        assertThrows(PackManifest.PackException.class, () -> PackManifest.parse(null, "5.0.0"));
    }

    @Test
    void rejectsUnsafeReleaseUrls() {
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=release
                version=5.0.0
                tag=v5.0.0-release
                java.url=ftp://example.com/a.zip
                java.sha1=%s
                java.size=1234
                """.formatted(SHA1)));
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=release
                version=5.0.0
                tag=v5.0.0-release
                java.url=https://user@example.com/a.zip
                java.sha1=%s
                java.size=1234
                """.formatted(SHA1)));
        assertThrows(PackManifest.PackException.class, () -> parse("""
                schema=1
                channel=release
                version=5.0.0
                tag=v5.0.0-release
                java.url=https://example.com/a/
                java.sha1=%s
                java.size=1234
                """.formatted(SHA1)));
    }

    @Test
    void sha1HelpersAreConsistent() {
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709",
                PackManifest.sha1Hex(new byte[0]));
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d",
                PackManifest.sha1Hex("abc".getBytes(StandardCharsets.US_ASCII)));
        byte[] bytes = PackManifest.hexToBytes(SHA1.toUpperCase());
        assertEquals(20, bytes.length);
        assertArrayEquals(bytes, PackManifest.hexToBytes(SHA1));
        assertThrows(IllegalArgumentException.class, () -> PackManifest.hexToBytes("xyz"));
    }

    private static PackManifest parse(String content) throws PackManifest.PackException {
        return PackManifest.parse(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), "5.0.0");
    }
}
