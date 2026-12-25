package kinkin.aeternum.command;

import kinkin.aeternum.command.CmdSeasonGuide.GuideLayout;
import kinkin.aeternum.command.CmdSeasonGuide.TocEntry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 指南书最终分页与目录跳转页码的回归测试。
 */
class CmdSeasonGuideLayoutTest {

    @Test
    void singlePageCoverKeepsPageNumbers() {
        List<String> rawPages = new ArrayList<>(List.of("§0指南封面", "§0活动(1/1)", "§0正文"));
        List<TocEntry> entries = List.of(new TocEntry("§3活动", 2), new TocEntry("§3正文", 3));

        GuideLayout layout = CmdSeasonGuide.composeGuidePages(rawPages, "§0指南封面\n§0§l目录\n§3活动\n§3正文", "§7简介", entries);

        assertEquals(1, layout.coverPageCount());
        assertEquals(2, layout.tocEntries().get(0).page());
        assertEquals(3, layout.tocEntries().get(1).page());
        assertEquals(3, layout.pages().size());
    }

    @Test
    void coverOverflowShiftsTocPageNumbers() {
        List<String> rawPages = new ArrayList<>(List.of("§0指南封面", "§0活动(1/1)", "§0正文"));
        List<TocEntry> entries = new ArrayList<>();
        StringBuilder cover = new StringBuilder("§0指南封面\n§0§l目录");
        for (int i = 0; i < 20; i++) {
            entries.add(new TocEntry("§3项目" + i, i + 2));
            cover.append("\n§3项目").append(i);
        }

        GuideLayout layout = CmdSeasonGuide.composeGuidePages(rawPages, cover.toString(), "§7简介", entries);

        assertTrue(layout.coverPageCount() > 1, "封面应溢出为多页");
        int shift = layout.coverPageCount() - 1;
        for (int i = 0; i < entries.size(); i++) {
            assertEquals(entries.get(i).page() + shift, layout.tocEntries().get(i).page());
        }
        assertEquals(layout.coverPageCount() + 3, layout.pages().size(), "正文页数不应受封面溢出影响");
    }
}
