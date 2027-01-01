package kinkin.aeternum.farming;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 资源包 Java 物品定义（range_dispatch）与 farming.yml 模型编号的一致性测试。
 */
class FarmingResourcePackModelsTest {
    private static final Pattern ENTRY = Pattern.compile(
            "\"threshold\"\\s*:\\s*(\\d+)\\s*,\\s*\"model\"\\s*:\\s*\\{\\s*\"type\"\\s*:\\s*\"minecraft:model\"\\s*,\\s*\"model\"\\s*:\\s*\"([^\"]+)\"\\s*\\}");
    private static final String PACK_ITEMS_DIR = "resource-packs/farming-java/assets/minecraft/items";

    @Test
    void farmingItemModelsResolveToTheirPackModels() throws Exception {
        // 单测无服务端 RegistryAccess，这里跳过 Material#isItem 的服务端校验，只验证 farming.yml 中的模型定义。
        Map<String, FarmingItemRegistry.Definition> definitions = FarmingItemRegistry.load(farmingYaml().toFile(), material -> true);
        assertTrue(definitions.size() >= 34, "farming.yml 物品定义数量异常: " + definitions.size());
        Map<Path, Map<Integer, String>> cache = new HashMap<>();
        for (FarmingItemRegistry.Definition definition : definitions.values()) {
            Path file = Path.of(PACK_ITEMS_DIR, definition.material().name().toLowerCase(Locale.ROOT) + ".json");
            assertTrue(Files.isRegularFile(file), "缺少物品定义: " + file);
            Map<Integer, String> entries = cache.computeIfAbsent(file, key -> {
                try {
                    return readEntries(key);
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            });
            String resolved = entries.get(definition.model());
            assertNotNull(resolved, definition.id() + " 模型 " + definition.model() + " 未在 " + file.getFileName() + " 中定义");
            assertEquals("aeternumseasons:item/farming/" + definition.id(), resolved, definition.id());
        }
    }

    @Test
    void displayModelsResolveToPlantStageModels() throws Exception {
        FarmingSettings settings = FarmingSettings.load(farmingYaml().toFile());
        Map<Integer, String> entries = readEntries(Path.of(PACK_ITEMS_DIR, "paper.json"));
        for (FarmingSettings.Plant species : settings.plants().values()) {
            for (int stage = 0; stage <= species.stages(); stage++) {
                int model = FarmingItemRegistry.displayModel(species.id(), stage);
                assertEquals("aeternumseasons:item/farming/plants/" + species.id() + "_" + stage,
                        entries.get(model), species.id() + " " + stage);
            }
        }
    }

    private static Path farmingYaml() throws URISyntaxException {
        return Path.of(FarmingResourcePackModelsTest.class.getClassLoader().getResource("farming.yml").toURI());
    }

    /**
     * 读取 range_dispatch 的阈值到模型映射，并校验阈值严格升序且无重复。
     */
    private static Map<Integer, String> readEntries(Path file) throws IOException {
        String text = Files.readString(file);
        Map<Integer, String> entries = new TreeMap<>();
        Matcher matcher = ENTRY.matcher(text);
        int last = Integer.MIN_VALUE;
        while (matcher.find()) {
            int threshold = Integer.parseInt(matcher.group(1));
            assertTrue(threshold > last, file.getFileName() + " 阈值未严格升序: " + threshold);
            last = threshold;
            assertTrue(entries.put(threshold, matcher.group(2)) == null, file.getFileName() + " 阈值重复: " + threshold);
        }
        assertFalse(entries.isEmpty(), file.getFileName() + " 未找到 range_dispatch 条目");
        return entries;
    }
}
