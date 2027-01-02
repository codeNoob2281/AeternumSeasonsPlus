package kinkin.aeternum.lang;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 内置语言文件的键集一致性与关键文案回归测试。
 */
class LanguageFilesTest {

    @Test
    void builtInLanguagesShareTheSameKeySet() {
        Set<String> en = keys("en_US");
        Set<String> zh = keys("zh_CN");

        Set<String> onlyEn = new TreeSet<>(en);
        onlyEn.removeAll(zh);
        Set<String> onlyZh = new TreeSet<>(zh);
        onlyZh.removeAll(en);

        assertTrue(onlyEn.isEmpty(), "Keys only in en_US: " + onlyEn);
        assertTrue(onlyZh.isEmpty(), "Keys only in zh_CN: " + onlyZh);
    }

    @Test
    void requiredCommandAndGuideMessagesExist() {
        for (String locale : LanguageManager.SUPPORTED_LANGUAGES) {
            YamlConfiguration yaml = load(locale);
            for (String key : new String[]{
                    "cmd.season.hud.mode.off",
                    "cmd.season.hud.set.off",
                    "guide.book_welcome",
                    "cmd.seasonfood.migrate.confirm",
                    "legacy.exchange.item_unavailable",
                    "resourcepack.prompt",
                    "resourcepack.status.successfully_loaded",
                    "resourcepack.status.declined",
                    "resourcepack.status.failed_download",
                    "resourcepack.status.invalid_url",
                    "resourcepack.status.failed_reload",
                    "resourcepack.status.discarded",
                    "resourcepack.status.accepted",
                    "resourcepack.status.downloaded"}) {
                assertTrue(yaml.isString(key) && !yaml.getString(key, "").isBlank(), locale + " missing key: " + key);
            }
        }
    }

    private static Set<String> keys(String locale) {
        Set<String> keys = new TreeSet<>();
        collect(load(locale), "", keys);
        return keys;
    }

    private static void collect(ConfigurationSection section, String prefix, Set<String> keys) {
        for (String key : section.getKeys(false)) {
            String path = prefix.isEmpty() ? key : prefix + "." + key;
            if (section.isConfigurationSection(key)) {
                collect(section.getConfigurationSection(key), path, keys);
            } else {
                keys.add(path);
            }
        }
    }

    private static YamlConfiguration load(String locale) {
        InputStream stream = LanguageFilesTest.class.getResourceAsStream("/lang/" + locale + ".yml");
        assertNotNull(stream, "Missing language file: " + locale);
        try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        } catch (IOException error) {
            throw new AssertionError(error);
        }
    }
}
