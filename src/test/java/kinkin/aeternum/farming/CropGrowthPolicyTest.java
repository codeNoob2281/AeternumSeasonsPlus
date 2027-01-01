package kinkin.aeternum.farming;

import java.nio.file.Path;
import kinkin.aeternum.calendar.Season;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 原版作物季节判定与骨粉规则回归测试。
 */
class CropGrowthPolicyTest {

    private static CropSettings settings() throws Exception {
        return CropSettings.load(Path.of(CropGrowthPolicyTest.class.getClassLoader().getResource("crops.yml").toURI()).toFile());
    }

    @Test
    void cocoaBoneMealWorksInSummerOutdoors() throws Exception {
        CropSettings settings = settings();
        CropRule cocoa = settings.crops().get(Material.COCOA);
        assertNotNull(cocoa);

        CropGrowthPolicy.Context context = new CropGrowthPolicy.Context(
                CropEnvironment.OUTDOOR, Season.SUMMER, true, 15, false, false, null, true);

        assertTrue(new CropGrowthPolicy(settings).boneMealAllowed(cocoa, context, 0.99));
    }

    @Test
    void cocoaBoneMealKeepsConfiguredOffSeasonChance() throws Exception {
        CropSettings settings = settings();
        CropRule cocoa = settings.crops().get(Material.COCOA);
        assertNotNull(cocoa);

        CropGrowthPolicy.Context context = new CropGrowthPolicy.Context(
                CropEnvironment.OUTDOOR, Season.WINTER, false, 15, false, false, null, true);
        CropGrowthPolicy policy = new CropGrowthPolicy(settings);

        assertTrue(policy.boneMealAllowed(cocoa, context, 0.0));
        assertFalse(policy.boneMealAllowed(cocoa, context, 1.0));
    }
}
