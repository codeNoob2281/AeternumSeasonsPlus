package kinkin.aeternum.command;

import kinkin.aeternum.AeternumSeasonsPlugin;
import kinkin.aeternum.calendar.CalendarChannel;
import kinkin.aeternum.calendar.CalendarState;
import kinkin.aeternum.calendar.Season;
import kinkin.aeternum.calendar.SeasonService;
import kinkin.aeternum.hud.HudService;
import kinkin.aeternum.world.BiomeSpoofAdapter;
import org.bukkit.ChatColor;
import org.bukkit.block.Block;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.io.File;
import java.util.*;
import java.util.logging.Level;

/**
 * /season 命令执行器。
 *
 * <p>管理员用于控制季节时钟与生物群系伪装的综合命令，子命令包括：
 * {@code info}（查看当前季节/月份/天数/年份）、{@code set}（设置季节）、
 * {@code skipday}、{@code day|setday}、{@code year}、{@code month}（手动修正月份）、{@code reload}、
 * {@code hud}（切换玩家 HUD 显示模式）以及 {@code biomes}（开关/备份/恢复生物群系伪装）。</p>
 *
 * <p>各子命令按权限节点分别鉴权；发送者可能是玩家或控制台，因此本地化文本在
 * 无玩家上下文时会回退到英文或纯文本提示。</p>
 */
public final class SeasonCommand implements CommandExecutor, TabCompleter {
    /**
     * 允许仅凭 {@code aeternum.command.info}（默认所有玩家拥有）执行的只读子命令白名单。
     * 其余子命令一律需要 {@code aeternum.command.base}。
     */
    private static final List<String> FARMING_INFO_SUBCOMMANDS = List.of("stats", "info", "guide");

    private final AeternumSeasonsPlugin plugin;
    private final SeasonService seasons;
    private final HudService hud;
    private final BiomeSpoofAdapter biomeSpoof;

    public SeasonCommand(AeternumSeasonsPlugin plugin, SeasonService seasons, HudService hud, BiomeSpoofAdapter biomeSpoof) {
        super();
        this.plugin = plugin;
        this.seasons = seasons;
        this.hud = hud;
        this.biomeSpoof = biomeSpoof;
    }

    /**
     * 立即把内存中的 climate.yml 配置写盘，失败时记录日志并提示发送者。
     */
    private void saveClimateNow(CommandSender sender) {
        try {
            File f = new File(this.plugin.getDataFolder(), "climate.yml");
            this.plugin.cfg.climate.save(f);
        } catch (Exception exception) {
            this.plugin.getLogger().warning("[Season] No se pudo guardar climate.yml: " + exception.getMessage());
            sender.sendMessage("§c[Season] No pude guardar climate.yml (revisa consola).");
        }

    }

    /**
     * 返回季节的本地化显示名；若翻译缺失则回退到季节自身的显示名。
     */
    private String seasonName(CommandSender sender, Season season) {
        Player player = sender instanceof Player ? (Player) sender : null;
        String key = "season." + season.name();
        String val = this.plugin.lang.tr(player, key);
        return val != null && !val.isBlank() && !val.equalsIgnoreCase(key) ? val : season.display();
    }

    /**
     * 返回月份的本地化显示名：优先取语言包中的 {@code month.<id>}，缺失时回退到
     * 配置的月份 display_name（并转换其中的 {@code &} 颜色码）。
     */
    private String monthName(CommandSender sender, CalendarState state) {
        Player player = sender instanceof Player ? (Player) sender : null;
        String id = state.monthId;
        if (id != null && !id.isBlank()) {
            String key = "month." + id.toLowerCase(Locale.ROOT);
            String val = this.plugin.lang.tr(player, key);
            if (val != null && !val.isBlank() && !val.equalsIgnoreCase(key)) {
                return val;
            }
        }

        String display = state.monthDisplayName != null && !state.monthDisplayName.isBlank() ? state.monthDisplayName : id;
        return display != null ? ChatColor.translateAlternateColorCodes('&', display) : "";
    }

    /**
     * 便捷方法：按发送者类型（玩家/控制台）获取本地化文本。
     */
    private String tr(CommandSender sender, String key) {
        Player player = sender instanceof Player ? (Player) sender : null;
        return this.plugin.lang.tr(player, key);
    }

    /**
     * 便捷方法：带占位符变量的本地化文本。
     */
    private String trf(CommandSender sender, String key, Map<String, Object> vars) {
        Player player = sender instanceof Player ? (Player) sender : null;
        return this.plugin.lang.trf(player, key, vars);
    }

    /**
     * 处理 /season 命令：解析子命令并按权限分派到对应分支。
     */
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length != 0 && !"info".equalsIgnoreCase(args[0])) {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "set":
                    if (!sender.hasPermission("aeternum.command.set")) {
                        return this.deny(sender);
                    } else if (args.length < 2) {
                        Map<String, Object> vars = Collections.singletonMap("label", label);
                        sender.sendMessage(this.trf(sender, "cmd.season.set.usage", vars));
                        return true;
                    } else {
                        Season target;
                        try {
                            target = Season.valueOf(args[1].toUpperCase(Locale.ROOT));
                        } catch (IllegalArgumentException exception) {
                            sender.sendMessage(this.tr(sender, "cmd.season.set.invalid"));
                            return true;
                        }

                        this.seasons.setSeason(target);
                        Map<String, Object> vars = Collections.singletonMap("season", this.seasonName(sender, target));
                        sender.sendMessage(this.trf(sender, "cmd.season.set.success", vars));
                        return true;
                    }
                case "skipday":
                    if (!sender.hasPermission("aeternum.command.skip")) {
                        return this.deny(sender);
                    }

                    this.seasons.nextDay();
                    sender.sendMessage(this.tr(sender, "cmd.season.skipday.done"));
                    return true;
                case "day":
                case "setday":
                    if (!sender.hasPermission("aeternum.command.day")) {
                        return this.deny(sender);
                    } else if (args.length < 2) {
                        Map<String, Object> vars = new HashMap();
                        vars.put("label", label);
                        vars.put("max", this.seasons.getDaysPerSeason());
                        sender.sendMessage(this.trf(sender, "cmd.season.day.usage", vars));
                        return true;
                    } else {
                        int day;
                        try {
                            day = Integer.parseInt(args[1]);
                        } catch (NumberFormatException exception) {
                            sender.sendMessage(this.tr(sender, "cmd.season.day.invalid_number"));
                            return true;
                        }

                        this.seasons.setDay(day);
                        Map<String, Object> vars = Collections.singletonMap("day", day);
                        sender.sendMessage(this.trf(sender, "cmd.season.day.success", vars));
                        return true;
                    }
                case "year":
                    if (!sender.hasPermission("aeternum.command.year") && !sender.hasPermission("aeternum.command.base")) {
                        return this.deny(sender);
                    } else if (args.length < 2) {
                        Map<String, Object> vars = Collections.singletonMap("label", label);
                        sender.sendMessage(this.trf(sender, "cmd.season.year.usage", vars));
                        return true;
                    } else {
                        int year;
                        try {
                            year = Integer.parseInt(args[1]);
                        } catch (NumberFormatException exception) {
                            sender.sendMessage(this.tr(sender, "cmd.season.year.invalid_number"));
                            return true;
                        }

                        this.seasons.setYear(year);
                        Map<String, Object> vars = Collections.singletonMap("year", year);
                        sender.sendMessage(this.trf(sender, "cmd.season.year.success", vars));
                        return true;
                    }
                case "month":
                    if (!sender.hasPermission("aeternum.command.month") && !sender.hasPermission("aeternum.command.base")) {
                        return this.deny(sender);
                    } else if (!this.seasons.isMonthsEnabled(CalendarChannel.OVERWORLD)) {
                        sender.sendMessage(this.tr(sender, "cmd.season.month.disabled"));
                        return true;
                    } else {
                        List<String> ids = this.seasons.getMonthIds();
                        StringBuilder numbered = new StringBuilder();
                        for (int i = 0; i < ids.size(); ++i) {
                            if (i > 0) {
                                numbered.append(", ");
                            }

                            numbered.append(i + 1).append('=').append(ids.get(i));
                        }

                        String monthList = numbered.toString();
                        if (args.length < 2) {
                            Map<String, Object> vars = new HashMap();
                            vars.put("label", label);
                            vars.put("months", monthList);
                            sender.sendMessage(this.trf(sender, "cmd.season.month.usage", vars));
                            return true;
                        }

                        String arg = args[1].trim();
                        String monthId = null;
                        if (!arg.isEmpty() && arg.chars().allMatch(Character::isDigit)) {
                            try {
                                int number = Integer.parseInt(arg);
                                if (number >= 1 && number <= ids.size()) {
                                    monthId = (String) ids.get(number - 1);
                                }
                            } catch (NumberFormatException exception) {
                                monthId = null;
                            }
                        } else if (!arg.isEmpty()) {
                            monthId = arg;
                        }

                        if (monthId == null || !this.seasons.setMonth(monthId)) {
                            Map<String, Object> vars = Collections.singletonMap("months", monthList);
                            sender.sendMessage(this.trf(sender, "cmd.season.month.invalid", vars));
                            return true;
                        }

                        String monthName = this.monthName(sender, this.seasons.getStateCopy());
                        Map<String, Object> vars = Collections.singletonMap("month", monthName);
                        sender.sendMessage(this.trf(sender, "cmd.season.month.success", vars));
                        return true;
                    }
                case "reload":
                    if (!sender.hasPermission("aeternum.command.reload")) {
                        return this.deny(sender);
                    }

                    sender.sendMessage("§e[Season] Reloading plugin...");

                    try {
                        this.plugin.reloadEverything();
                        sender.sendMessage(this.tr(sender, "cmd.season.reload.done"));
                    } catch (Throwable error) {
                        this.plugin.getLogger().log(Level.SEVERE, "[Season] Reload failed", error);
                        sender.sendMessage("§c[Season] Reload failed. Check console.");
                    }

                    return true;
                case "hud":
                    if (!sender.hasPermission("aeternum.command.base") && !sender.hasPermission("aeternum.command.hud")) {
                        return this.deny(sender);
                    } else {
                        if (sender instanceof Player) {
                            Player player = (Player) sender;
                            if (args.length < 2) {
                                HudService.HudMode current = this.hud.getPlayerMode(player);
                                String modeNameRaw = current.name();
                                String modeKey = "cmd.season.hud.mode." + modeNameRaw.toLowerCase(Locale.ROOT);
                                String modeName = this.plugin.lang.tr(player, modeKey);
                                Map<String, Object> varsUsage = Collections.singletonMap("label", label);
                                player.sendMessage(this.plugin.lang.trf(player, "cmd.season.hud.usage", varsUsage));
                                Map<String, Object> varsCurrent = Collections.singletonMap("mode", modeName);
                                player.sendMessage(this.plugin.lang.trf(player, "cmd.season.hud.current", varsCurrent));
                                return true;
                            }

                            HudService.HudMode mode;
                            switch (args[1].toLowerCase(Locale.ROOT)) {
                                case "fixed":
                                case "fijo":
                                    mode = HudService.HudMode.FIXED;
                                    break;
                                case "variable":
                                case "var":
                                    mode = HudService.HudMode.VARIABLE;
                                    break;
                                case "off":
                                case "apagado":
                                case "disable":
                                case "disabled":
                                    mode = HudService.HudMode.OFF;
                                    break;
                                default:
                                    player.sendMessage(this.tr(player, "cmd.season.hud.invalid"));
                                    return true;
                            }

                            this.hud.setPlayerMode(player, mode);
                            switch (mode) {
                                case FIXED -> player.sendMessage(this.tr(player, "cmd.season.hud.set.fixed"));
                                case VARIABLE -> player.sendMessage(this.tr(player, "cmd.season.hud.set.variable"));
                                case OFF -> player.sendMessage(this.tr(player, "cmd.season.hud.set.off"));
                            }

                            return true;
                        }

                        sender.sendMessage(this.tr(sender, "cmd.season.hud.player_only"));
                        return true;
                    }
                case "biomes":
                    if (!sender.hasPermission("aeternum.command.biomes") && !sender.hasPermission("aeternum.command.base")) {
                        return this.deny(sender);
                    } else if (args.length < 2) {
                        sender.sendMessage("§eUso: /season biomes <on|off|restore|backup>");
                        return true;
                    } else {
                        switch (args[1].toLowerCase(Locale.ROOT)) {
                            case "off":
                                this.biomeSpoof.setEnabled(false);
                                this.plugin.cfg.climate.set("biome_spoof.enabled", false);

                                try {
                                    this.plugin.cfg.saveAll();
                                } catch (Throwable error) {
                                    this.plugin.getLogger().warning("[Season] cfg.saveAll() falló: " + error.getMessage());
                                }

                                this.saveClimateNow(sender);
                                sender.sendMessage("§a[Season] Biome painting OFF");
                                break;
                            case "on":
                                this.biomeSpoof.setEnabled(true);
                                this.plugin.cfg.climate.set("biome_spoof.enabled", true);

                                try {
                                    this.plugin.cfg.saveAll();
                                } catch (Throwable error) {
                                    this.plugin.getLogger().warning("[Season] cfg.saveAll() falló: " + error.getMessage());
                                }

                                this.saveClimateNow(sender);
                                sender.sendMessage("§a[Season] Biome painting ON");
                                break;
                            case "backup":
                                if (args.length < 3) {
                                    sender.sendMessage("§eUso: /season biomes backup <on|off>");
                                    return true;
                                }

                                String value = args[2].toLowerCase(Locale.ROOT);
                                boolean enable;
                                if (!"on".equals(value) && !"true".equals(value) && !"enable".equals(value)) {
                                    if (!"off".equals(value) && !"false".equals(value) && !"disable".equals(value)) {
                                        sender.sendMessage("§eUso: /season biomes backup <on|off>");
                                        return true;
                                    }

                                    enable = false;
                                } else {
                                    enable = true;
                                }

                                this.biomeSpoof.setDiskBackupEnabled(enable);
                                this.plugin.cfg.climate.set("biome_spoof.disk_backup.enabled", enable);

                                try {
                                    this.plugin.cfg.saveAll();
                                } catch (Throwable error) {
                                    this.plugin.getLogger().warning("[Season] cfg.saveAll() falló: " + error.getMessage());
                                }

                                this.saveClimateNow(sender);
                                sender.sendMessage(enable ? "§a[Season] Biome backups DISK ON" : "§a[Season] Biome backups DISK OFF");
                                break;
                            case "restore":
                                this.biomeSpoof.setEnabled(false);
                                this.plugin.cfg.climate.set("biome_spoof.enabled", false);

                                try {
                                    this.plugin.cfg.saveAll();
                                } catch (Throwable error) {
                                    this.plugin.getLogger().warning("[Season] cfg.saveAll() falló: " + error.getMessage());
                                }

                                this.saveClimateNow(sender);
                                int budget = Math.max(1, this.plugin.cfg.climate.getInt("biome_spoof.restore_budget_chunks_per_tick", 6));
                                this.biomeSpoof.getDiskBackups().startRestoreAll(sender, budget);
                                sender.sendMessage("§a[Season] Restaurando biomas con budget " + budget + "/tick.");
                                break;
                            default:
                                sender.sendMessage("§eUso: /season biomes <on|off|restore|backup>");
                        }

                        return true;
                    }
                case "farming":
                    this.handleFarming(sender, args);
                    return true;
                default:
                    Map<String, Object> vars = Collections.singletonMap("label", label);
                    sender.sendMessage(this.trf(sender, "cmd.season.help", vars));
                    return true;
            }
        } else if (!sender.hasPermission("aeternum.command.info") && !sender.hasPermission("aeternum.command.base")) {
            return this.deny(sender);
        } else {
            CalendarState st = this.seasons.getStateCopy();
            Map<String, Object> vars = new HashMap();
            vars.put("season", this.seasonName(sender, st.season));
            vars.put("day", st.day);
            vars.put("max", this.seasons.getDaysPerSeason());
            vars.put("year", st.year);
            String month = null;
            if (st.monthsEnabled) {
                String localized = this.monthName(sender, st);
                if (localized != null && !localized.isBlank()) {
                    month = localized;
                }
            }

            if (month != null) {
                vars.put("month", month);
                sender.sendMessage(this.trf(sender, "cmd.season.info.line_month", vars));
            } else {
                sender.sendMessage(this.trf(sender, "cmd.season.info.line", vars));
            }
            return true;
        }
    }

    /**
     * 发送无权限提示并返回 true（供命令处理器直接返回）。
     */
    private boolean deny(CommandSender sender) {
        sender.sendMessage(this.tr(sender, "cmd.season.no_permission"));
        return true;
    }

    /**
     * 按子命令与权限补全参数。
     */
    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length != 1) {
            if (args.length >= 2 && "farming".equalsIgnoreCase(args[0])) {
                return this.farmingTabComplete(sender, args);
            } else if (args.length == 2 && "set".equalsIgnoreCase(args[0])) {
                return !sender.hasPermission("aeternum.command.set") && !sender.hasPermission("aeternum.command.base") ? Collections.emptyList() : Arrays.asList("SPRING", "SUMMER", "AUTUMN", "WINTER");
            } else if (args.length == 2 && "hud".equalsIgnoreCase(args[0])) {
                return !sender.hasPermission("aeternum.command.hud") && !sender.hasPermission("aeternum.command.base") ? Collections.emptyList() : Arrays.asList("fixed", "variable", "off");
            } else if (args.length == 2 && "biomes".equalsIgnoreCase(args[0])) {
                return !sender.hasPermission("aeternum.command.biomes") && !sender.hasPermission("aeternum.command.base") ? Collections.emptyList() : Arrays.asList("on", "off", "restore", "backup");
            } else if (args.length == 3 && "biomes".equalsIgnoreCase(args[0]) && "backup".equalsIgnoreCase(args[1])) {
                return !sender.hasPermission("aeternum.command.biomes") && !sender.hasPermission("aeternum.command.base") ? Collections.emptyList() : Arrays.asList("on", "off");
            } else if (args.length == 2 && "month".equalsIgnoreCase(args[0])) {
                if (!sender.hasPermission("aeternum.command.month") && !sender.hasPermission("aeternum.command.base")) {
                    return Collections.emptyList();
                }

                int size = this.seasons.getMonthIds().size();
                List<String> numbers = new ArrayList(size);
                for (int i = 1; i <= size; ++i) {
                    numbers.add(String.valueOf(i));
                }

                String typed = args[1];
                if (!typed.isEmpty()) {
                    numbers.removeIf((num) -> !num.startsWith(typed));
                }

                return numbers;
            } else {
                return Collections.emptyList();
            }
        } else {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList();
            if (sender.hasPermission("aeternum.command.info") || sender.hasPermission("aeternum.command.base")) {
                out.add("info");
            }

            if (sender.hasPermission("aeternum.command.hud") || sender.hasPermission("aeternum.command.base")) {
                out.add("hud");
            }

            if (sender.hasPermission("aeternum.command.set") || sender.hasPermission("aeternum.command.base")) {
                out.add("set");
            }

            if (sender.hasPermission("aeternum.command.skip") || sender.hasPermission("aeternum.command.base")) {
                out.add("skipday");
            }

            if (sender.hasPermission("aeternum.command.day") || sender.hasPermission("aeternum.command.base")) {
                out.add("day");
            }

            if (sender.hasPermission("aeternum.command.reload") || sender.hasPermission("aeternum.command.base")) {
                out.add("reload");
            }

            if (sender.hasPermission("aeternum.command.biomes") || sender.hasPermission("aeternum.command.base")) {
                out.add("biomes");
            }

            if (sender.hasPermission("aeternum.command.year") || sender.hasPermission("aeternum.command.base")) {
                out.add("year");
            }

            if (sender.hasPermission("aeternum.command.month") || sender.hasPermission("aeternum.command.base")) {
                out.add("month");
            }

            if (sender.hasPermission("aeternum.command.base") || sender.hasPermission("aeternum.command.info")) {
                out.add("farming");
            }

            out.removeIf((sub) -> !sub.startsWith(prefix));
            return out;
        }
    }

    /**
     * /season farming … 的 Tab 补全：子命令、物种 ID、在线玩家、物品 ID 与 give 数量。
     */
    private List<String> farmingTabComplete(CommandSender sender, String[] args) {
        if (!sender.hasPermission("aeternum.command.base") && !sender.hasPermission("aeternum.command.info")) {
            return Collections.emptyList();
        }

        kinkin.aeternum.farming.FarmingModule farming = this.plugin.getFarming();
        if (farming == null) {
            return Collections.emptyList();
        }

        boolean admin = sender.hasPermission("aeternum.command.base");
        if (args.length == 2) {
            List<String> subcommands = admin
                    ? List.of("stats", "info", "give", "spawn", "generate", "stage", "mature", "guide")
                    : FARMING_INFO_SUBCOMMANDS;
            return filterPrefix(subcommands, args[1]);
        }

        String sub = args[1].toLowerCase(Locale.ROOT);
        if (!admin && !farmingSubcommandAllowsInfo(sub)) {
            return Collections.emptyList();
        }
        if (args.length == 3) {
            if ("info".equals(sub) || "spawn".equals(sub)) {
                List<String> species = new ArrayList<>(farming.speciesIds());
                species.sort(String::compareTo);
                return filterPrefix(species, args[2]);
            }
            if ("give".equals(sub)) {
                List<String> names = new ArrayList<>();
                for (Player player : Bukkit.getOnlinePlayers()) {
                    names.add(player.getName());
                }
                return filterPrefix(names, args[2]);
            }
            return Collections.emptyList();
        }
        if (args.length == 4 && "give".equals(sub)) {
            List<String> items = new ArrayList<>(farming.itemIds());
            items.sort(String::compareTo);
            return filterPrefix(items, args[3]);
        }
        if (args.length == 5 && "give".equals(sub)) {
            return filterPrefix(List.of("1", "16", "64"), args[4]);
        }
        return Collections.emptyList();
    }

    /**
     * 判断 /season farming 子命令是否在只读白名单内，可仅凭 {@code aeternum.command.info} 执行；
     * 未列入白名单的子命令（包括新增或未知子命令）默认需要 {@code aeternum.command.base}。
     */
    static boolean farmingSubcommandAllowsInfo(String sub) {
        return FARMING_INFO_SUBCOMMANDS.contains(sub);
    }

    /**
     * 按输入前缀过滤候选子命令（忽略大小写）。
     */
    private static List<String> filterPrefix(List<String> candidates, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String candidate : candidates) {
            if (candidate.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(candidate);
            }
        }
        return out;
    }

    /**
     * /season farming …：新农业模块（FarmingModule）的管理子命令。
     *
     * <p>支持 stats / info &lt;species&gt; / give &lt;player&gt; &lt;id&gt; [amount] /
     * spawn &lt;species&gt; / generate / stage &lt;x&gt; &lt;y&gt; &lt;z&gt; &lt;stage&gt; /
     * mature &lt;x&gt; &lt;y&gt; &lt;z&gt; / guide。</p>
     *
     * <p>权限采用默认拒绝策略：只有白名单内的只读子命令 stats / info / guide 允许
     * {@code aeternum.command.info} 或 {@code aeternum.command.base}；其余子命令一律需要
     * {@code aeternum.command.base}。</p>
     */
    private void handleFarming(CommandSender sender, String[] args) {
        if (sender instanceof Player viewer) {
            kinkin.aeternum.farming.adapter.LangAdapter.withViewer(viewer, () -> this.handleFarming0(sender, args));
            return;
        }
        this.handleFarming0(sender, args);
    }

    private void handleFarming0(CommandSender sender, String[] args) {
        if (!sender.hasPermission("aeternum.command.base") && !sender.hasPermission("aeternum.command.info")) {
            this.deny(sender);
            return;
        }

        kinkin.aeternum.farming.FarmingModule farming = this.plugin.getFarming();
        if (farming == null) {
            sender.sendMessage("§c[Season] Farming module is not available.");
            return;
        }

        String sub = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        if (!sender.hasPermission("aeternum.command.base") && !farmingSubcommandAllowsInfo(sub)) {
            this.deny(sender);
            return;
        }
        switch (sub) {
            case "stats":
                sender.sendMessage(farming.stats());
                return;
            case "info":
                if (args.length < 3) {
                    sender.sendMessage("§eUso: /season farming info <species>");
                    return;
                }
                for (String line : farming.info(args[2])) {
                    sender.sendMessage(line);
                }
                return;
            case "give":
                if (args.length < 4) {
                    sender.sendMessage("§eUso: /season farming give <player> <id> [amount]");
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    sender.sendMessage("§c[Season] Player not found: " + args[2]);
                    return;
                }
                int amount = 1;
                if (args.length >= 5) {
                    try {
                        amount = Math.max(1, Integer.parseInt(args[4]));
                    } catch (NumberFormatException ignored) {
                        amount = 1;
                    }
                }
                try {
                    target.getInventory().addItem(farming.createItem(args[3], amount));
                } catch (RuntimeException error) {
                    sender.sendMessage("§c[Season] Invalid farming item: " + args[3]);
                }
                return;
            case "spawn":
                if (!(sender instanceof Player spawner) || args.length < 3) {
                    sender.sendMessage("§eUso: /season farming spawn <species>");
                    return;
                }
                sender.sendMessage(farming.spawn(spawner, args[2]) ? "§a[Season] Spawned." : "§c[Season] Could not spawn.");
                return;
            case "generate":
                if (!(sender instanceof Player generator)) {
                    sender.sendMessage("§c[Season] Player only.");
                    return;
                }
                sender.sendMessage(farming.generate(generator.getLocation().getChunk()));
                return;
            case "stage":
                if (args.length < 6 || !(sender instanceof Player)) {
                    sender.sendMessage("§eUso: /season farming stage <x> <y> <z> <stage>");
                    return;
                }
                try {
                    Block block = ((Player) sender).getWorld().getBlockAt(Integer.parseInt(args[2]), Integer.parseInt(args[3]), Integer.parseInt(args[4]));
                    sender.sendMessage("§a[Season] " + farming.setStage(block, Integer.parseInt(args[5])).name());
                } catch (NumberFormatException error) {
                    sender.sendMessage("§c[Season] Invalid number.");
                }
                return;
            case "mature":
                if (args.length < 5 || !(sender instanceof Player)) {
                    sender.sendMessage("§eUso: /season farming mature <x> <y> <z>");
                    return;
                }
                try {
                    Block block = ((Player) sender).getWorld().getBlockAt(Integer.parseInt(args[2]), Integer.parseInt(args[3]), Integer.parseInt(args[4]));
                    sender.sendMessage("§a[Season] " + farming.setStage(block, -1).name());
                } catch (NumberFormatException error) {
                    sender.sendMessage("§c[Season] Invalid number.");
                }
                return;
            case "guide":
                if (sender instanceof Player guidePlayer) {
                    farming.openGuide(guidePlayer, () -> guidePlayer.performCommand("seasonguide"));
                } else {
                    sender.sendMessage("§c[Season] Player only.");
                }
                return;
            default:
                sender.sendMessage("§eUso: /season farming <stats|info|give|spawn|generate|stage|mature|guide>");
        }
    }
}
