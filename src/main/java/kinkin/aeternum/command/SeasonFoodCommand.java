package kinkin.aeternum.command;

import kinkin.aeternum.AeternumSeasonsPlugin;
import kinkin.aeternum.legacy.food.SeasonFoods;
import kinkin.aeternum.lang.LanguageManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * /seasonfood 管理员命令：发放季节食物相关的收纳袋。
 *
 * <p>需要 {@code aeternum.command.seasonfood} 权限（默认仅 OP）：
 * <ul>
 *     <li>{@code /seasonfood give legacy_crop_buddle} —— 发放内含番茄、洋葱、稻米种子的“特殊作物包”；</li>
 *     <li>{@code /seasonfood give legacy_food_buddle} —— 发放内含全部季节菜肴的“季节食物包”。</li>
 * </ul>
 * 收纳袋优先放入玩家背包，放不下时掉落在玩家脚下。</p>
 */
public final class SeasonFoodCommand implements CommandExecutor, TabCompleter {
    private static final String PERMISSION = "aeternum.command.seasonfood";
    private static final String CROP_BUNDLE = "legacy_crop_buddle";
    private static final String FOOD_BUNDLE = "legacy_food_buddle";
    private static final List<String> BUNDLE_TYPES = List.of(CROP_BUNDLE, FOOD_BUNDLE);

    private final AeternumSeasonsPlugin plugin;
    private final LanguageManager lang;

    public SeasonFoodCommand(AeternumSeasonsPlugin plugin) {
        super();
        this.plugin = plugin;
        this.lang = plugin.lang;
    }

    /**
     * 处理 /seasonfood：校验权限与参数后构建对应收纳袋并交给玩家。
     */
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("[Aeternum] This command can only be used by a player.");
            return true;
        }

        if (!sender.hasPermission(PERMISSION)) {
            player.sendMessage(this.lang.tr(player, "cmd.seasonfood.no_permission"));
            return true;
        }

        if (args.length != 2 || !"give".equalsIgnoreCase(args[0])) {
            player.sendMessage(this.lang.trf(player, "cmd.seasonfood.usage", Map.of("label", label)));
            return true;
        }

        String bundleType = args[1].toLowerCase(Locale.ROOT);
        if (!BUNDLE_TYPES.contains(bundleType)) {
            player.sendMessage(this.lang.trf(player, "cmd.seasonfood.unknown_bundle", Map.of("type", args[1], "types", String.join(", ", BUNDLE_TYPES))));
            return true;
        }

        SeasonFoods foods = this.plugin.getSeasonFoods();
        if (foods == null || !this.plugin.isSeasonFoodEnabled()) {
            player.sendMessage(this.lang.tr(player, "cmd.seasonfood.disabled"));
            return true;
        }

        boolean cropBundle = CROP_BUNDLE.equals(bundleType);
        ItemStack bundle = cropBundle ? foods.createCropBundle(player) : foods.createFoodBundle(player);
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(bundle);
        if (!leftover.isEmpty()) {
            player.getWorld().dropItemNaturally(player.getLocation(), bundle);
        }

        String nameKey = cropBundle ? "items.bundle.crop_bundle.name" : "items.bundle.food_bundle.name";
        player.sendMessage(this.lang.trf(player, "cmd.seasonfood.given", Map.of("name", this.lang.tr(player, nameKey))));
        return true;
    }

    /**
     * 补全 {@code give} 子命令与两种收纳袋类型。
     */
    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            return List.of();
        }

        if (args.length == 1) {
            return filterPrefix(List.of("give"), args[0]);
        }

        if (args.length == 2 && "give".equalsIgnoreCase(args[0])) {
            return filterPrefix(BUNDLE_TYPES, args[1]);
        }

        return List.of();
    }

    /**
     * 按输入前缀过滤候选子命令（忽略大小写）。
     */
    private static List<String> filterPrefix(List<String> candidates, String prefix) {
        String lowerPrefix = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList();
        for (String candidate : candidates) {
            if (candidate.startsWith(lowerPrefix)) {
                out.add(candidate);
            }
        }

        return out;
    }
}
