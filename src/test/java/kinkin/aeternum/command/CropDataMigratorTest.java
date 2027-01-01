package kinkin.aeternum.command;

import kinkin.aeternum.command.CropDataMigrator.LocationKey;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 旧版作物迁移器纯函数（坐标解析与阶段换算）的单元测试。
 */
class CropDataMigratorTest {

    @Test
    void parsesLegacyLocationKey() {
        LocationKey location = CropDataMigrator.parseLocation("world;12;64;-30");

        assertEquals("world", location.world());
        assertEquals(12, location.x());
        assertEquals(64, location.y());
        assertEquals(-30, location.z());
        assertEquals("world;12;64;-30", location.key());
        assertNull(CropDataMigrator.parseLocation("world;12;64"));
        assertNull(CropDataMigrator.parseLocation("world;x;64;0"));
        assertNull(CropDataMigrator.parseLocation(null));
    }

    @Test
    void mapsLegacyStagesWithoutRollingBackMatureCrops() {
        assertEquals(0, CropDataMigrator.mapLegacyStage(0, 5));
        assertEquals(1, CropDataMigrator.mapLegacyStage(1, 5));
        assertEquals(3, CropDataMigrator.mapLegacyStage(2, 5));
        assertEquals(5, CropDataMigrator.mapLegacyStage(3, 5), "旧成熟阶段应直接取新物种的最终阶段");
        assertEquals(4, CropDataMigrator.mapLegacyStage(3, 4));
        assertEquals(2, CropDataMigrator.mapLegacyStage(2, 4));
    }
}
