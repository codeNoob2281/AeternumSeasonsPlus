package kinkin.aeternum.resourcepack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * resourcepack.yml 解析、来源隔离与字段校验测试。
 */
class ResourcePackSettingsTest {
    private static final String VALID_SHA1 = "0123456789abcdef0123456789abcdef01234567";

    @TempDir
    Path tempDir;

    @Test
    void defaultsParseWithExpectedValues() throws IOException {
        ResourcePackSettings.LoadResult result = load("");
        assertTrue(result.ok(), result.error());
        ResourcePackSettings settings = result.settings();
        assertTrue(settings.enabled());
        assertTrue(settings.autoSend());
        assertTrue(settings.required());
        assertTrue(settings.notifyAdmins());
        assertTrue(settings.installGeyser());
        assertEquals(20, settings.delayTicks());
        assertEquals(ResourcePackSettings.Source.GITHUB_RELEASE, settings.source());
        assertNull(settings.selfHosted());
        assertNull(settings.custom());
    }

    @Test
    void missingFileUsesDefaults() throws IOException {
        Path missing = this.tempDir.resolve("absent.yml");
        try (InputStream defaults = ResourcePackSettingsTest.class.getResourceAsStream("/resourcepack.yml")) {
            ResourcePackSettings.LoadResult result = ResourcePackSettings.load(missing.toFile(), defaults);
            assertTrue(result.ok(), result.error());
            assertEquals(ResourcePackSettings.Source.GITHUB_RELEASE, result.settings().source());
        }
    }

    @Test
    void unknownSourceIsValidationFailureNotParseFailure() throws IOException {
        ResourcePackSettings.LoadResult result = load("""
                resource_pack:
                  source: local
                """);
        assertFalse(result.ok());
        assertFalse(result.parseFailed());
        assertNotNull(result.error());
        assertTrue(result.error().contains("source"));
    }

    @Test
    void typeErrorsAreParseFailures() throws IOException {
        ResourcePackSettings.LoadResult boolType = load("""
                resource_pack:
                  enabled: "yes"
                """);
        assertFalse(boolType.ok());
        assertTrue(boolType.parseFailed());

        ResourcePackSettings.LoadResult intType = load("""
                resource_pack:
                  delay_ticks: "20"
                """);
        assertFalse(intType.ok());
        assertTrue(intType.parseFailed());

        ResourcePackSettings.LoadResult syntax = load("""
                resource_pack: [unclosed
                """);
        assertFalse(syntax.ok());
        assertTrue(syntax.parseFailed());
    }

    @Test
    void delayRangeIsValidated() throws IOException {
        assertFalse(load("resource_pack:\n  delay_ticks: 0\n").ok());
        assertFalse(load("resource_pack:\n  delay_ticks: 1201\n").ok());
        assertFalse(load("resource_pack:\n  delay_ticks: -1\n").ok());
        assertTrue(load("resource_pack:\n  delay_ticks: 1\n").ok());
        assertTrue(load("resource_pack:\n  delay_ticks: 1200\n").ok());
    }

    @Test
    void customSourceRequiresPairAndValidatesUrlAndSha1() throws IOException {
        ResourcePackSettings.LoadResult missing = load("resource_pack:\n  source: custom\n");
        assertFalse(missing.ok());
        assertFalse(missing.parseFailed());

        ResourcePackSettings.LoadResult valid = load("""
                resource_pack:
                  source: custom
                  custom:
                    url: "https://cdn.example.com/packs/farming.zip"
                    sha1: "0123456789ABCDEF0123456789ABCDEF01234567"
                """);
        assertTrue(valid.ok(), valid.error());
        assertEquals("https://cdn.example.com/packs/farming.zip", valid.settings().custom().url());
        assertEquals(VALID_SHA1, valid.settings().custom().sha1());

        assertFalse(load("""
                resource_pack:
                  source: custom
                  custom:
                    url: "http://cdn.example.com/packs/farming.zip"
                    sha1: "0123456789abcdef0123456789abcdef01234567"
                """).ok());
        assertFalse(load("""
                resource_pack:
                  source: custom
                  custom:
                    url: "https://user@cdn.example.com/packs/farming.zip"
                    sha1: "0123456789abcdef0123456789abcdef01234567"
                """).ok());
        assertFalse(load("""
                resource_pack:
                  source: custom
                  custom:
                    url: "https://cdn.example.com/"
                    sha1: "0123456789abcdef0123456789abcdef01234567"
                """).ok());
        assertFalse(load("""
                resource_pack:
                  source: custom
                  custom:
                    url: "https://cdn.example.com/packs/farming.zip"
                    sha1: "abc123"
                """).ok());
    }

    @Test
    void customSourceIgnoresSelfHostedFieldsAndViceVersa() throws IOException {
        ResourcePackSettings.LoadResult custom = load("""
                resource_pack:
                  source: custom
                  custom:
                    url: "https://cdn.example.com/packs/farming.zip"
                    sha1: "0123456789abcdef0123456789abcdef01234567"
                  self_hosted:
                    port: "not-an-int"
                    public_url: "ftp://bad"
                """);
        assertTrue(custom.ok(), custom.error());
        assertNull(custom.settings().selfHosted());

        ResourcePackSettings.LoadResult selfHosted = load("""
                resource_pack:
                  source: self_hosted
                  self_hosted:
                    port: 9000
                    public_url: "https://packs.example.com/"
                  custom:
                    url: "not-https"
                    sha1: "bad"
                """);
        assertTrue(selfHosted.ok(), selfHosted.error());
        ResourcePackSettings.SelfHosted config = selfHosted.settings().selfHosted();
        assertNotNull(config);
        assertEquals("127.0.0.1", config.bindAddress());
        assertEquals(9000, config.port());
        assertEquals("https://packs.example.com", config.publicUrl());
        assertEquals(4, config.workerThreads());
        assertEquals(16, config.maxConcurrentDownloads());
        assertEquals(64, config.maxPendingRequests());
        assertEquals("/packs/" + VALID_SHA1 + ".zip", config.downloadPath(VALID_SHA1));
        assertEquals("https://packs.example.com/packs/" + VALID_SHA1 + ".zip",
                config.downloadUrl(VALID_SHA1));
        assertNull(selfHosted.settings().custom());
    }

    @Test
    void selfHostedValidatesAddressLimitsAndThreads() throws IOException {
        assertTrue(load(selfHostedYaml("https://packs.example.com", 1, 1)).ok());
        assertTrue(load(selfHostedYaml("http://127.0.0.1:8765/", 4, 16)).ok());
        assertFalse(load(selfHostedYaml("ftp://packs.example.com", 4, 16)).ok());
        assertFalse(load(selfHostedYaml("https://packs.example.com/path", 4, 16)).ok());
        assertFalse(load(selfHostedYaml("https://packs.example.com?x=1", 4, 16)).ok());
        assertFalse(load(selfHostedYaml("https://user@pack.example.com", 4, 16)).ok());
        assertFalse(load(selfHostedYaml("http://0.0.0.0:8765", 4, 16)).ok());
        assertFalse(load(selfHostedYaml("https://packs.example.com", 0, 16)).ok());
        assertFalse(load(selfHostedYaml("https://packs.example.com", 8, 4)).ok());
    }

    @Test
    void parseSwitchesOnlyReadsTwoSwitches() throws IOException {
        Path file = this.tempDir.resolve("resourcepack.yml");
        Files.writeString(file, """
                resource_pack:
                  enabled: false
                  install_geyser: false
                  delay_ticks: "ignored-for-switch-parse"
                """, StandardCharsets.UTF_8);
        try (InputStream defaults = ResourcePackSettingsTest.class.getResourceAsStream("/resourcepack.yml")) {
            ResourcePackSettings.SwitchState state = ResourcePackSettings.parseSwitches(file.toFile(), defaults);
            assertTrue(state.ok(), state.error());
            assertFalse(state.enabled());
            assertFalse(state.installGeyser());
        }
    }

    @Test
    void parseSwitchesUsesDefaultsAndFailsOnBadTypeOrSyntax() throws IOException {
        Path missing = this.tempDir.resolve("missing-switches.yml");
        try (InputStream defaults = ResourcePackSettingsTest.class.getResourceAsStream("/resourcepack.yml")) {
            ResourcePackSettings.SwitchState state = ResourcePackSettings.parseSwitches(missing.toFile(), defaults);
            assertTrue(state.ok(), state.error());
            assertTrue(state.enabled());
            assertTrue(state.installGeyser());
        }
        Path badType = this.tempDir.resolve("bad-switch.yml");
        Files.writeString(badType, "resource_pack:\n  install_geyser: 1\n", StandardCharsets.UTF_8);
        try (InputStream defaults = ResourcePackSettingsTest.class.getResourceAsStream("/resourcepack.yml")) {
            assertFalse(ResourcePackSettings.parseSwitches(badType.toFile(), defaults).ok());
        }
        Path badSyntax = this.tempDir.resolve("bad-syntax.yml");
        Files.writeString(badSyntax, "resource_pack: [\n", StandardCharsets.UTF_8);
        try (InputStream defaults = ResourcePackSettingsTest.class.getResourceAsStream("/resourcepack.yml")) {
            assertFalse(ResourcePackSettings.parseSwitches(badSyntax.toFile(), defaults).ok());
        }
    }

    private String selfHostedYaml(String publicUrl, int workers, int maxConcurrent) throws IOException {
        return """
                resource_pack:
                  source: self_hosted
                  self_hosted:
                    bind_address: "127.0.0.1"
                    port: 8765
                    public_url: "%s"
                    worker_threads: %d
                    max_concurrent_downloads: %d
                    max_pending_requests: 8
                """.formatted(publicUrl, workers, maxConcurrent);
    }

    private ResourcePackSettings.LoadResult load(String yaml) throws IOException {
        Path file = this.tempDir.resolve("resourcepack.yml");
        Files.writeString(file, yaml, StandardCharsets.UTF_8);
        try (InputStream defaults = ResourcePackSettingsTest.class.getResourceAsStream("/resourcepack.yml")) {
            assertNotNull(defaults, "resourcepack.yml is missing from test classpath");
            return ResourcePackSettings.load(file.toFile(), defaults);
        }
    }
}
