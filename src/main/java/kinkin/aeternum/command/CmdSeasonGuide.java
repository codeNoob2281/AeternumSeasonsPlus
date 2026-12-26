package kinkin.aeternum.command;

import kinkin.aeternum.AeternumSeasonsPlugin;
import kinkin.aeternum.calendar.Season;
import kinkin.aeternum.calendar.SeasonService;
import kinkin.aeternum.farming.FarmingModule;
import kinkin.aeternum.lang.LanguageManager;
import kinkin.aeternum.util.BookPaginator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 季节指南命令与首次入服引导。
 *
 * <p>负责 {@code /seasonguide}（及 {@code /guide}）命令：把当前季节、事件、作物、
 * 季节食材、食物、生物迁移、天气、马厩、合成配方、维度搭建等信息动态生成为一本成书（Written Book）
 * 交给玩家。另监听玩家首次加入，按配置自动发放指南；对霜冻世界还支持发放专用指南。</p>
 *
 * <p>依赖 {@link SeasonService} 读取当前季节、{@link LanguageManager} 做本地化、
 * {@link BookPaginator} 处理分页。</p>
 */
public final class CmdSeasonGuide implements CommandExecutor, TabCompleter, Listener {
    private final AeternumSeasonsPlugin plugin;
    private final LanguageManager lang;
    private final SeasonService seasonService;
    /**
     * 目录中章节的展示顺序；同时用于拼装 {@code guide.toc.<key>} 的标签。
     */
    private static final String[] TOC_SECTION_KEYS = new String[]{
            "events", "crops", "ingredients", "foods", "migration",
            "weather", "stables", "crafting", "dimensions"
    };

    /**
     * 目录条目：展示行文本（含颜色码）与点击后跳转的 1 起始页码。
     */
    record TocEntry(String line, int page) {
    }

    /**
     * 最终成书分页结果：页面文本、修正后的目录条目与封面（含目录）实际占用的页数。
     */
    record GuideLayout(List<String> pages, List<TocEntry> tocEntries, int coverPageCount) {
    }

    public CmdSeasonGuide(AeternumSeasonsPlugin plugin, LanguageManager lang, SeasonService seasonService) {
        super();
        this.plugin = plugin;
        this.lang = lang;
        this.seasonService = seasonService;
    }

    /**
     * 向 Bukkit 注册首次入服发书监听；由插件在启用/重载时调用，避免构造即注册导致重载后重复监听。
     */
    public void register() {
        Bukkit.getPluginManager().registerEvents(this, this.plugin);
    }

    /**
     * 处理 /seasonguide 命令：无子命令发放季节指南；{@code food}/{@code frost}/{@code heat}
     * 分别发放食物配方书、霜寒世界指南与炽热世界指南（任意世界均可领取）。
     */
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender instanceof Player player) {
            String sub = args.length >= 1 ? args[0].toLowerCase(Locale.ROOT) : "";
            if ("food".equals(sub)) {
                if (this.plugin.getFoodRecipeBookLoot() != null) {
                    this.plugin.getFoodRecipeBookLoot().giveGuideNow(player);
                }
            } else if ("frost".equals(sub)) {
                if (this.plugin.getFrostWorldGuide() != null) {
                    this.plugin.getFrostWorldGuide().giveGuideForce(player);
                }
            } else if ("heat".equals(sub)) {
                if (this.plugin.getHeatWorldGuide() != null) {
                    this.plugin.getHeatWorldGuide().giveGuideForce(player);
                }
            } else {
                this.giveGuide(player, true);
            }
            return true;
        } else {
            sender.sendMessage("Only players can use this command.");
            return true;
        }
    }

    /**
     * 补全 {@code food}/{@code frost}/{@code heat} 子命令。
     */
    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList();
            out.add("food");
            out.add("frost");
            out.add("heat");
            out.removeIf((candidate) -> !candidate.startsWith(prefix));
            return out;
        } else {
            return List.of();
        }
    }

    /**
     * 玩家首次加入时，按配置自动发放季节指南。
     */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (this.plugin.getConfig().getBoolean("season_guide.give_on_first_join", true)) {
            Player player = event.getPlayer();
            if (!player.hasPlayedBefore()) {
                this.giveGuide(player, false);
            }

        }
    }

    /**
     * 构建并发放季节指南成书。
     *
     * <p>逐页拼装第一页的目录与后续各章：事件列表、按季节分类的作物与季节食材、食物配方、
     * 迁移、天气、马厩、合成与维度说明，
     * 再用 {@link BookPaginator} 分页写入成书并交给玩家。{@code fromCommand}
     * 用于区分“命令主动索取”和“首次入服赠送”时不同的提示文案。</p>
     */
    private void giveGuide(Player player, boolean fromCommand) {
        Season current = this.seasonService.getStateCopy(player.getWorld()).season;
        ItemStack book = new ItemStack(Material.WRITTEN_BOOK);
        BookMeta meta = (BookMeta) book.getItemMeta();
        if (meta == null) {
            player.sendMessage("§cNo se pudo crear el libro de guía.");
        } else {
            meta.setTitle(this.lang.tr(player, "guide.book_title"));
            meta.setAuthor(this.lang.tr(player, "guide.book_author"));
            // 22001: 材质包中的季节指南书专用封面（其余成书保持原版外观）
            meta.setCustomModelData(22001);
            List<String> pages = new ArrayList();
            StringBuilder sb = new StringBuilder();
            String rawSeasonName = this.lang.tr(player, "season." + current.name());
            String seasonColorCode = this.seasonColor(current);
            String coloredSeason = seasonColorCode + rawSeasonName + "§7";
            sb.append("§0").append(this.lang.tr(player, "guide.title")).append("\n\n");
            sb.append(this.lang.trf(player, "guide.current", Map.of("season", coloredSeason)));
            pages.add(sb.toString());
            String[] eventIds = kinkin.aeternum.SeasonGuide.EVENT_IDS;
            int eventsPerPage = 3;
            int eventPages = (eventIds.length + eventsPerPage - 1) / eventsPerPage;
            for (int p = 0; p < eventPages; p++) {
                sb = new StringBuilder();
                sb.append("§0").append(this.lang.tr(player, "guide.section.events")).append(" §7(").append(p + 1).append("/").append(eventPages).append(")\n\n");
                for (int k = 0; k < eventsPerPage; k++) {
                    int idx = p * eventsPerPage + k;
                    if (idx >= eventIds.length) {
                        break;
                    }
                    sb.append("§7• ").append(this.lang.tr(player, "guide.events." + eventIds[idx]));
                    boolean moreOnPage = k < eventsPerPage - 1 && idx < eventIds.length - 1;
                    sb.append(moreOnPage ? "\n\n" : "\n");
                }
                pages.add(sb.toString());
            }
            for (int cropPage = 0; cropPage < 3; cropPage++) {
                sb = new StringBuilder();
                sb.append("§0").append(this.lang.tr(player, "guide.section.crops")).append(" §7(").append(cropPage + 1).append("/3)\n\n");
                if (cropPage == 0) {
                    this.appendCropSeasonLine(sb, player, Season.SPRING);
                } else if (cropPage == 1) {
                    this.appendCropSeasonLine(sb, player, Season.SUMMER);
                } else {
                    this.appendCropSeasonLine(sb, player, Season.AUTUMN);
                    this.appendCropSeasonLine(sb, player, Season.WINTER);
                    sb.append("§8").append(this.lang.tr(player, "guide.crops_note"));
                }
                pages.add(sb.toString());
            }
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.ingredients")).append("\n\n");
            FarmingModule farming = this.plugin.getFarming();
            for (String cropId : new String[]{"tomato", "onion", "rice"}) {
                sb.append("§7• ").append(this.lang.tr(player, "farming.item." + cropId)).append(" §7— §0");
                Set<Season> cropSeasons = farming == null ? Set.of() : farming.speciesSeasons(cropId);
                String seasonText = "";
                if (!cropSeasons.isEmpty()) {
                    List<String> seasonNames = new ArrayList();
                    for (Season cropSeason : cropSeasons) {
                        seasonNames.add(this.lang.tr(player, "season." + cropSeason.name()));
                    }
                    seasonText = String.join(", ", seasonNames);
                }
                sb.append(this.lang.trf(player, "items.food.grows_in", Map.of("seasons", seasonText))).append("\n");
            }
            sb.append("\n§7").append(this.lang.tr(player, "guide.ingredients.hint"));
            sb.append("\n").append(this.lang.tr(player, "guide.ingredients.note"));
            pages.add(sb.toString());
            for (int foodPage = 1; foodPage <= 4; foodPage++) {
                sb = new StringBuilder();
                sb.append("§0").append(this.lang.tr(player, "guide.section.foods")).append(" §7(").append(foodPage).append("/4)\n\n");
                sb.append(this.lang.tr(player, "guide.foods.page" + foodPage));
                pages.add(sb.toString());
            }
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.migration")).append(" §7(1/2)").append("\n\n");
            Season season = Season.SPRING;
            coloredSeason = this.seasonColor(season);
            sb.append(coloredSeason).append("• ").append(this.lang.tr(player, "season." + season.name())).append("§7: ").append(this.lang.tr(player, "guide.migration." + season.name())).append("\n\n");
            season = Season.SUMMER;
            coloredSeason = this.seasonColor(season);
            sb.append(coloredSeason).append("• ").append(this.lang.tr(player, "season." + season.name())).append("§7: ").append(this.lang.tr(player, "guide.migration." + season.name())).append("\n\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.migration")).append(" §7(2/2)").append("\n\n");
            season = Season.AUTUMN;
            coloredSeason = this.seasonColor(season);
            sb.append(coloredSeason).append("• ").append(this.lang.tr(player, "season." + season.name())).append("§7: ").append(this.lang.tr(player, "guide.migration." + season.name())).append("\n\n");
            season = Season.WINTER;
            coloredSeason = this.seasonColor(season);
            sb.append(coloredSeason).append("• ").append(this.lang.tr(player, "season." + season.name())).append("§7: ").append(this.lang.tr(player, "guide.migration." + season.name())).append("\n\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.weather")).append(" §7(1/2)").append("\n\n");
            sb.append(this.seasonColor(Season.SPRING)).append("• ").append(this.lang.tr(player, "season.SPRING")).append("§7: ").append(this.lang.tr(player, "guide.weather.SPRING")).append("\n\n");
            sb.append(this.seasonColor(Season.SUMMER)).append("• ").append(this.lang.tr(player, "season.SUMMER")).append("§7: ").append(this.lang.tr(player, "guide.weather.SUMMER")).append("\n\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.weather")).append(" §7(2/2)").append("\n\n");
            sb.append(this.seasonColor(Season.AUTUMN)).append("• ").append(this.lang.tr(player, "season.AUTUMN")).append("§7: ").append(this.lang.tr(player, "guide.weather.AUTUMN")).append("\n\n");
            sb.append(this.seasonColor(Season.WINTER)).append("• ").append(this.lang.tr(player, "season.WINTER")).append("§7: ").append(this.lang.tr(player, "guide.weather.WINTER")).append("\n\n");
            sb.append("§7").append(this.lang.tr(player, "guide.footer"));
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.stables")).append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.stables.winter")).append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.stables.breeding")).append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.stables.bonus_drops")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(1/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.advanced_composter")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(2/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.harvest_hoe")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(3/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.farmer_boots")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(4/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.lunar_lantern")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(5/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.solar_torch")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(6/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.spring_bell")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(7/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.spring_boots")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(8/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.snow_boots")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(9/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.woodcutter_axe")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(10/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.frost_core")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(11/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.guardian_core")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(12/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.fish_trap")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(13/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.creature_generator")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.crafting")).append(" §7(14/14)").append("\n\n");
            sb.append("§7• ").append(this.lang.tr(player, "guide.crafting.Clock")).append("\n");
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.dimensions")).append(" §7(1/2)").append("\n\n");
            sb.append("§4").append(this.lang.tr(player, "guide.dimensions.snowbound.title")).append("\n\n");
            sb.append("§7").append(this.lang.tr(player, "guide.dimensions.snowbound.build")).append("\n\n");
            sb.append("§2[G] [G] [G] [G]\n");
            sb.append("§2[G] [ ] [ ] [G]\n");
            sb.append("§2[G] [ ] [ ] [G]\n");
            sb.append("§2[G] [ ] [ ] [G]\n");
            sb.append("§2[G] [G] [G] [G]\n");
            sb.append("§1G = ").append(this.lang.tr(player, "guide.dimensions.snowbound.block")).append("\n");
            sb.append("§1").append(this.lang.tr(player, "guide.dimensions.snowbound.activate"));
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.dimensions")).append("\n\n");
            sb.append("§4").append(this.lang.tr(player, "guide.dimensions.snowbound.title"));
            sb.append("§1").append(this.lang.tr(player, "guide.dimensions.snowbound.warning_title")).append("\n\n");
            sb.append("§7").append(this.lang.tr(player, "guide.dimensions.snowbound.warning_1")).append("\n");
            sb.append("§7").append(this.lang.tr(player, "guide.dimensions.snowbound.warning_2")).append("\n");
            sb.append("§7").append(this.lang.tr(player, "guide.dimensions.snowbound.warning_3"));
            pages.add(sb.toString());
            sb = new StringBuilder();
            sb.append("§0").append(this.lang.tr(player, "guide.section.dimensions")).append(" §7(2/2)").append("\n\n");
            sb.append("§4").append(this.lang.tr(player, "guide.dimensions.emberbound.title"));
            sb.append("§7").append(this.lang.tr(player, "guide.dimensions.emberbound.build_glitched"));
            sb.append("§2[W] [W] [W] [?]\n");
            sb.append("§2[W] [ ] [ ] [W]\n");
            sb.append("§2[W] [ ]   [?]\n");
            sb.append("§2[?]   [ ]\n\n");
            sb.append("§KW = ").append(this.lang.tr(player, "guide.dimensions.emberbound.block"));
            sb.append("§4").append(this.lang.tr(player, "guide.dimensions.emberbound.glitch_warning"));
            pages.add(sb.toString());
            List<String> basePages = this.paginatePages(pages);
            List<TocEntry> tocEntries = this.buildTableOfContents(player, basePages);
            String cover = pages.get(0) + "\n" + this.tocText(player, tocEntries);
            String intro = "§7" + this.lang.tr(player, "guide.intro");
            GuideLayout layout = composeGuidePages(pages, cover, intro, tocEntries);
            List<String> finalPages = layout.pages();
            List<TocEntry> finalTocEntries = layout.tocEntries();
            int coverPageCount = layout.coverPageCount();
            List<Component> pageComponents = new ArrayList(finalPages.size());
            for (int i = 0; i < finalPages.size(); i++) {
                if (i < coverPageCount) {
                    pageComponents.add(this.buildCoverPageComponent(player, finalPages.get(i), finalTocEntries));
                } else {
                    pageComponents.add(LegacyComponentSerializer.legacySection().deserialize(finalPages.get(i)));
                }
            }
            meta.pages(pageComponents);
            book.setItemMeta(meta);
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(book);
            if (!leftover.isEmpty()) {
                player.getWorld().dropItemNaturally(player.getLocation(), book);
            }
            if (fromCommand) {
                String givenMessage = this.lang.tr(player, "guide.book_given");
                player.sendMessage("§2" + givenMessage);
            } else {
                String welcomeMessage = this.lang.tr(player, "guide.book_welcome");
                player.sendMessage("§2" + welcomeMessage);
            }

        }
    }

    /**
     * 返回某季节对应的颜色代码（春季绿、夏秋金、冬季青）。
     */
    private String seasonColor(Season season) {
        String color;
        switch (season) {
            case SPRING -> color = "§a";
            case SUMMER -> color = "§e";
            case AUTUMN -> color = "§6";
            case WINTER -> color = "§b";
            default -> throw new MatchException((String) null, (Throwable) null);
        }

        return color;
    }

    /**
     * 将一组原始页文本依次交给 {@link BookPaginator} 分页（每个原始页之间强制换页）。
     */
    private static List<String> paginatePages(List<String> pages) {
        BookPaginator paginator = new BookPaginator();
        boolean first = true;

        for (String rawPage : pages) {
            if (!first) {
                paginator.newPage();
            }

            first = false;
            paginator.addText(rawPage);
        }

        return paginator.build();
    }

    /**
     * 组合封面（标题 + 目录）、简介与正文的最终分页，并按封面实际占用的页数修正目录跳转页码。
     *
     * <p>目录或简介过长导致封面溢出时，正文页码整体后移；简介放不进封面时仍按原行为追加到全书末尾。
     * 返回的 {@code coverPageCount} 用于让调用方对所有封面页（而不只是第一页）绑定目录点击事件。</p>
     */
    static GuideLayout composeGuidePages(List<String> rawPages, String cover, String intro, List<TocEntry> tocEntries) {
        List<String> pages = new ArrayList(rawPages);
        String coverText = cover;
        if (paginatePages(List.of(coverText + "\n" + intro)).size() == 1) {
            coverText = coverText + "\n" + intro;
        } else {
            pages.add(intro);
        }

        int coverPageCount = paginatePages(List.of(coverText)).size();
        List<TocEntry> finalEntries = new ArrayList(tocEntries.size());
        for (TocEntry entry : tocEntries) {
            finalEntries.add(new TocEntry(entry.line(), entry.page() + coverPageCount - 1));
        }

        pages.set(0, coverText);
        return new GuideLayout(paginatePages(pages), finalEntries, coverPageCount);
    }

    /**
     * 根据已经分页好的正文（不含目录）生成目录条目：每条含展示行与跳转的 1 起始页码。
     *
     * <p>页码是在实际分页结果里查到的，因此随语言、换行差异自动适配。</p>
     */
    private List<TocEntry> buildTableOfContents(Player player, List<String> pages) {
        List<TocEntry> entries = new ArrayList();

        for (String key : TOC_SECTION_KEYS) {
            int page = this.findSectionStartPage(pages, this.lang.tr(player, "guide.section." + key));
            if (page > 0) {
                entries.add(new TocEntry("§3" + this.lang.tr(player, "guide.toc." + key), page));
            }
        }

        return entries;
    }

    /**
     * 把目录条目拼成第一页使用的目录文本（首行为标题）。
     */
    private String tocText(Player player, List<TocEntry> entries) {
        StringBuilder sb = new StringBuilder(this.lang.tr(player, "guide.toc.title"));
        for (TocEntry entry : entries) {
            sb.append('\n').append(entry.line());
        }
        if (this.plugin.getFarming() != null && this.plugin.getFarming().enabled()) {
            sb.append('\n').append(this.lang.tr(player, "guide.toc.farming"));
        }
        return sb.toString();
    }

    /**
     * 把第一页的目录行整行转为可点击组件：点击跳转到对应页码，悬停显示提示；不显示页码与下划线。
     */
    private Component buildCoverPageComponent(Player player, String pageText, List<TocEntry> tocEntries) {
        List<Component> lines = new ArrayList();

        for (String line : pageText.split("\n", -1)) {
            Component lineComponent = LegacyComponentSerializer.legacySection().deserialize(line);
            for (TocEntry entry : tocEntries) {
                if (line.equals(entry.line()) || normalizeForMatch(line).startsWith(normalizeForMatch(entry.line()))) {
                    lineComponent = lineComponent
                            .clickEvent(ClickEvent.changePage(entry.page()))
                            .hoverEvent(HoverEvent.showText(LegacyComponentSerializer.legacySection().deserialize(
                                    this.lang.trf(player, "guide.toc.jump", Map.of("page", entry.page())))));
                    break;
                }
            }
            if (normalizeForMatch(line).equals(normalizeForMatch(this.lang.tr(player, "guide.toc.farming")))) {
                lineComponent = lineComponent
                        .clickEvent(ClickEvent.runCommand("/season farming guide"))
                        .hoverEvent(HoverEvent.showText(LegacyComponentSerializer.legacySection().deserialize(
                                this.lang.tr(player, "guide.garden"))));
            }
            lines.add(lineComponent);
        }

        Component result = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                result = result.append(Component.newline());
            }
            result = result.append(lines.get(i));
        }
        return result;
    }

    /**
     * 在分页结果中查找某一章节的起始页码（1 起始）：比较去掉颜色码并压缩空白后的首页文本。
     */
    private int findSectionStartPage(List<String> pages, String sectionTitle) {
        String needle = normalizeForMatch(sectionTitle);
        if (needle.isEmpty()) {
            return -1;
        }

        for (int i = 1; i < pages.size(); i++) {
            if (normalizeForMatch(pages.get(i)).startsWith(needle)) {
                return i + 1;
            }
        }

        return -1;
    }

    /**
     * 去掉颜色代码并压缩空白，用于章节标题匹配。
     */
    private static String normalizeForMatch(String text) {
        return ChatColor.stripColor(text == null ? "" : text).replaceAll("\\s+", " ").trim();
    }

    /**
     * 追加某个季节的完整作物清单：季节颜色 + 季节名 + 数量 + 作物名列表。
     */
    private void appendCropSeasonLine(StringBuilder sb, Player player, Season season) {
        List<String> names = this.seasonalCropNames(player, season);
        sb.append(this.seasonColor(season)).append("• ").append(this.lang.tr(player, "season." + season.name()))
                .append("§7 (").append(names.size()).append("): §0")
                .append(String.join(" ", names)).append("\n\n");
    }

    /**
     * 从 crops.yml 的 {@code seasonal_crops.crops.*.allowed_seasons} 读取某季节的全部受管作物。
     */
    private List<String> seasonalCropNames(Player player, Season season) {
        List<String> names = new ArrayList();
        ConfigurationSection section = this.plugin.cfg.crops.getConfigurationSection("seasonal_crops.crops");
        if (section == null) {
            return names;
        }

        for (String cropId : section.getKeys(false)) {
            List<String> allowed = section.getStringList(cropId + ".allowed_seasons");
            for (String value : allowed) {
                if (value != null && value.trim().equalsIgnoreCase(season.name())) {
                    names.add(this.cropDisplayName(player, cropId));
                    break;
                }
            }
        }

        return names;
    }

    /**
     * 返回作物的本地化显示名；缺少翻译时退回 Material 名。
     */
    private String cropDisplayName(Player player, String cropId) {
        String key = "guide.crop_name." + cropId.toUpperCase(Locale.ROOT);
        String name = this.lang.tr(player, key);
        return name.equals(key) ? cropId : name;
    }
}
