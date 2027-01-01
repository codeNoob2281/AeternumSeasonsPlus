package kinkin.aeternum.command;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * /season farming 子命令权限分类回归测试。
 */
class SeasonCommandTest {

    @Test
    void onlyWhitelistedReadOnlySubcommandsAllowInfoPermission() {
        for (String sub : new String[]{"stats", "info", "guide"}) {
            assertTrue(SeasonCommand.farmingSubcommandAllowsInfo(sub), sub);
        }
        for (String sub : new String[]{"give", "spawn", "generate", "stage", "mature", "", "unknown"}) {
            assertFalse(SeasonCommand.farmingSubcommandAllowsInfo(sub), sub);
        }
    }
}
