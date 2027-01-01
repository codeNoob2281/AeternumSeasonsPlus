package kinkin.aeternum.farming;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 农业视觉配置与作物展示 custom_model_data 编号的纯函数测试。
 */
class FarmingVisualsTest {

    private static Path farmingYaml() throws URISyntaxException {
        return Path.of(FarmingVisualsTest.class.getClassLoader().getResource("farming.yml").toURI());
    }

    private static FarmingSettings loadWithItemModels(String replacement) throws Exception {
        String text = Files.readString(farmingYaml());
        Path temp = Files.createTempFile("farming-", ".yml");
        try {
            Files.writeString(temp, text.replaceAll("(?m)^    item_models: true\\r?\\n", replacement));
            return FarmingSettings.load(temp.toFile());
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Test
    void itemModelsDefaultEnabled() throws Exception {
        assertTrue(FarmingSettings.load(farmingYaml().toFile()).visuals().models());
    }

    @Test
    void missingItemModelsFallsBackToEnabled() throws Exception {
        assertTrue(loadWithItemModels("").visuals().models());
    }

    @Test
    void itemModelsCanBeDisabled() throws Exception {
        assertFalse(loadWithItemModels("    item_models: false\n").visuals().models());
    }

    @Test
    void displayModelsAreUniqueAndInPackRange() throws Exception {
        FarmingSettings settings = FarmingSettings.load(farmingYaml().toFile());
        Set<Integer> seen = new HashSet<>();
        for (FarmingSettings.Plant species : settings.plants().values()) {
            for (int stage = 0; stage <= species.stages(); stage++) {
                int model = FarmingItemRegistry.displayModel(species.id(), stage);
                assertTrue(model >= 20201 && model <= 20238, species.id() + " " + stage + " -> " + model);
                assertTrue(seen.add(model), "duplicate display model " + model);
            }
        }
        assertEquals(38, seen.size());
        assertEquals(20201, FarmingItemRegistry.displayModel("apple", 0));
        assertEquals(20238, FarmingItemRegistry.displayModel("herbs", 3));
        assertThrows(IllegalArgumentException.class, () -> FarmingItemRegistry.displayModel("unknown", 0));
    }
}
