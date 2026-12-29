package kinkin.aeternum.legacy.food;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 旧版物品兑换表的覆盖、种子与热饮映射回归测试。
 */
class LegacyExchangeNpcTest {

    @Test
    void mapsLegacySeedsToNewSeedItems() {
        assertEquals("tomato_seed", LegacyExchangeNpc.newItemFor("tomato"));
        assertEquals("onion", LegacyExchangeNpc.newItemFor("onion"));
        assertEquals("rice_seed", LegacyExchangeNpc.newItemFor("rice"));
    }

    @Test
    void exchangesHotDrinksForTheirModernCounterparts() {
        assertEquals("coffee", LegacyExchangeNpc.newItemFor("coffee"));
        assertEquals("hot_chocolate", LegacyExchangeNpc.newItemFor("hot_chocolate"));
    }

    @Test
    void coversEveryLegacySeedAndDish() {
        for (String legacyId : new String[]{
                "tomato", "onion", "rice",
                "tomato_salad", "vegetable_bread", "meat_sandwich", "beef_rice_stew",
                "coffee", "herbal_tea", "energy_drink", "hot_chocolate"}) {
            assertNotNull(LegacyExchangeNpc.newItemFor(legacyId), legacyId);
        }
        assertNull(LegacyExchangeNpc.newItemFor("unknown"));
    }
}
