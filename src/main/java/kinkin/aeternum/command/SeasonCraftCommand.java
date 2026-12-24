package kinkin.aeternum.command;

import kinkin.aeternum.AeternumSeasonsPlugin;
import kinkin.aeternum.crafting.*;
import kinkin.aeternum.lang.LanguageManager;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * /seasoncraft 命令与物品开关 GUI。
 *
 * <player>面向拥有 {@code aeternum.seasoncraft} 权限的玩家，打开一个“合成/物品开关”容器界面，
 * 列出各个季节合成物（工具、靴子、灯笼、火把、铃铛、堆肥桶、傀儡核心等）：左键图标查看
 * 合成表详情，右键图标启用/禁用对应配方或物品逻辑。各条目的启用状态持久化在 config.yml 的
 * {@code seasoncraft.recipes.<id>}。</player>
 *
 * <player>构造时会把所有条目登记到 {@link #entries}，并确保配置默认值与启用状态同步。</player>
 */
public final class SeasonCraftCommand implements CommandExecutor, Listener {
    private static final String PERM = "aeternum.seasoncraft";
    private static final String CFG_ROOT = "seasoncraft";
    private static final String CFG_RECIPES = "seasoncraft.recipes";
    private static final int[] RECIPE_GRID_SLOTS = new int[]{1, 2, 3, 10, 11, 12, 19, 20, 21};
    private static final int WORKBENCH_SLOT = 14;
    private static final int RESULT_SLOT = 16;
    private final AeternumSeasonsPlugin plugin;
    private final LanguageManager lang;
    private final NamespacedKey pdcIdKey;
    private final List<Entry> entries = new ArrayList();
    private final Map<UUID, BukkitTask> recipeTasks = new HashMap();

    /**
     * 构造命令并登记所有可开关条目。
     *
     * <player>每条条目包含 id、名称语言键、图标材质，以及用于启用/禁用的 Runnable（通常重新注册/注销
     * 对应的配方或监听器）。</player>
     */
    public SeasonCraftCommand(AeternumSeasonsPlugin plugin, HarvestHoe harvestHoe, NaturalTreeAxe naturalTreeAxe, SnowStepBoots snowStepBoots, SpringStrideBoots springStrideBoots, LabradorBoots labradorBoots, SolarTorch solarTorch, LunarLantern lunarLantern, SpringBell springBell, AdvancedComposter advancedComposter, GolemUpgrades golemUpgrades) {
        super();
        this.plugin = plugin;
        this.lang = plugin.lang;
        this.pdcIdKey = new NamespacedKey(plugin, "seasoncraft_entry_id");
        List<Entry> entryList = this.entries;
        Material icon = Material.DIAMOND_HOE;
        Runnable enableAction = () -> {
            harvestHoe.unregister();
            harvestHoe.register();
        };
        Objects.requireNonNull(harvestHoe);
        entryList.add(new Entry("harvest_hoe", "item.harvest_hoe.name", icon, enableAction, harvestHoe::unregister));
        entryList = this.entries;
        icon = Material.DIAMOND_AXE;
        enableAction = () -> {
            naturalTreeAxe.unregister();
            naturalTreeAxe.register();
        };
        Objects.requireNonNull(naturalTreeAxe);
        entryList.add(new Entry("natural_tree_axe", "item.natural_tree_axe.name", icon, enableAction, naturalTreeAxe::unregister));
        entryList = this.entries;
        icon = Material.LEATHER_BOOTS;
        enableAction = () -> {
            snowStepBoots.unregister();
            snowStepBoots.register();
        };
        Objects.requireNonNull(snowStepBoots);
        entryList.add(new Entry("snow_step_boots", "item.snow_step_boots.name", icon, enableAction, snowStepBoots::unregister));
        entryList = this.entries;
        icon = Material.PINK_PETALS;
        enableAction = () -> {
            springStrideBoots.unregister();
            springStrideBoots.register();
        };
        Objects.requireNonNull(springStrideBoots);
        entryList.add(new Entry("spring_stride_boots", "item.spring_stride_boots.name", icon, enableAction, springStrideBoots::unregister));
        entryList = this.entries;
        icon = Material.WHEAT;
        enableAction = () -> {
            labradorBoots.unregister();
            labradorBoots.register();
        };
        Objects.requireNonNull(labradorBoots);
        entryList.add(new Entry("labrador_boots", "item.labrador_boots.name", icon, enableAction, labradorBoots::unregister));
        entryList = this.entries;
        icon = Material.TORCH;
        enableAction = () -> {
            solarTorch.unregister();
            solarTorch.register();
        };
        Objects.requireNonNull(solarTorch);
        entryList.add(new Entry("solar_torch", "item.solar_torch.name", icon, enableAction, solarTorch::unregister));
        entryList = this.entries;
        icon = Material.LANTERN;
        enableAction = () -> {
            lunarLantern.unregister();
            lunarLantern.register();
        };
        Objects.requireNonNull(lunarLantern);
        entryList.add(new Entry("lunar_lantern", "item.lunar_lantern.name", icon, enableAction, lunarLantern::unregister));
        entryList = this.entries;
        icon = Material.BELL;
        enableAction = () -> {
            springBell.unregister();
            springBell.register();
        };
        Objects.requireNonNull(springBell);
        entryList.add(new Entry("spring_bell", "item.spring_bell.name", icon, enableAction, springBell::unregister));
        entryList = this.entries;
        icon = Material.COMPOSTER;
        enableAction = () -> {
            advancedComposter.unregister();
            advancedComposter.register();
        };
        Objects.requireNonNull(advancedComposter);
        entryList.add(new Entry("advanced_composter", "item.advanced_composter.name", icon, enableAction, advancedComposter::unregister));
        entryList = this.entries;
        icon = Material.SNOWBALL;
        enableAction = () -> golemUpgrades.setFrostEnabled(true);
        Objects.requireNonNull(golemUpgrades);
        entryList.add(new Entry("frost_core", "item.frost_core.name", icon, enableAction, () -> golemUpgrades.setFrostEnabled(false)));
        entryList = this.entries;
        icon = Material.PRISMARINE_CRYSTALS;
        enableAction = () -> golemUpgrades.setGuardianEnabled(true);
        entryList.add(new Entry("guardian_core", "item.guardian_core.name", icon, enableAction, () -> golemUpgrades.setGuardianEnabled(false)));
        this.initRecipeDetails();
        this.ensureDefaultsAndApply();
    }

    /**
     * 为每个开关条目登记“合成表详情”视图：3×3 配方形状、每个符号的候选物品以及成品。
     */
    private void initRecipeDetails() {
        List<ItemStack> hoes = endingWith("_HOE");
        List<ItemStack> axes = endingWith("_AXE");
        List<ItemStack> boots = endingWith("_BOOTS");
        List<ItemStack> shovels = endingWith("_SHOVEL");
        List<ItemStack> leaves = stacks(
                Material.OAK_LEAVES, Material.BIRCH_LEAVES, Material.SPRUCE_LEAVES, Material.JUNGLE_LEAVES,
                Material.ACACIA_LEAVES, Material.DARK_OAK_LEAVES, Material.MANGROVE_LEAVES, Material.CHERRY_LEAVES,
                Material.AZALEA_LEAVES, Material.FLOWERING_AZALEA_LEAVES);
        List<ItemStack> naturals = stacks(
                Material.OAK_LOG, Material.BIRCH_LOG, Material.SPRUCE_LOG, Material.JUNGLE_LOG,
                Material.ACACIA_LOG, Material.DARK_OAK_LOG, Material.MANGROVE_LOG, Material.CHERRY_LOG,
                Material.MOSSY_COBBLESTONE, Material.HANGING_ROOTS);

        entry("harvest_hoe").recipes.add(new RecipeView(
                new String[]{"WWW", "EHE", "EEE"},
                Map.of('W', stacks(Material.WHEAT), 'H', hoes, 'E', stacks(Material.EMERALD)),
                Material.DIAMOND_HOE, "item.harvest_hoe.name"));
        entry("natural_tree_axe").recipes.add(new RecipeView(
                new String[]{"LAL", "S S", "L L"},
                Map.of('L', leaves, 'A', axes, 'S', naturals),
                Material.DIAMOND_AXE, "item.natural_tree_axe.name"));
        entry("snow_step_boots").recipes.add(new RecipeView(
                new String[]{" B ", " S ", " S "},
                Map.of('B', boots, 'S', stacks(Material.POWDER_SNOW_BUCKET)),
                Material.LEATHER_BOOTS, "item.snow_step_boots.name"));
        entry("spring_stride_boots").recipes.add(new RecipeView(
                new String[]{"PPP", "PBP", "PPP"},
                Map.of('P', stacks(Material.PINK_PETALS), 'B', boots),
                Material.LEATHER_BOOTS, "item.spring_stride_boots.name"));
        entry("labrador_boots").recipes.add(new RecipeView(
                new String[]{"WBW", "WSW", "WWW"},
                Map.of('W', stacks(Material.WHEAT), 'B', boots, 'S', shovels),
                Material.LEATHER_BOOTS, "item.labrador_boots.name"));
        entry("solar_torch").recipes.add(new RecipeView(
                new String[]{"BBB", " T ", " F "},
                Map.of('B', stacks(Material.BLAZE_POWDER), 'T', stacks(Material.TORCH), 'F', stacks(Material.SUNFLOWER)),
                Material.TORCH, "item.solar_torch.name"));
        entry("lunar_lantern").recipes.add(new RecipeView(
                new String[]{"RLR", "RER", "RLR"},
                Map.of('R', stacks(Material.REDSTONE), 'L', stacks(Material.LANTERN), 'E', stacks(Material.ENDER_PEARL)),
                Material.LANTERN, "item.lunar_lantern.name"));
        entry("spring_bell").recipes.add(new RecipeView(
                new String[]{"AFA", "FBF", "AFA"},
                Map.of('A', stacks(Material.AMETHYST_SHARD), 'F', stacks(Material.PINK_PETALS), 'B', stacks(Material.BELL)),
                Material.BELL, "item.spring_bell.name"));
        entry("advanced_composter").recipes.add(new RecipeView(
                new String[]{"LHL", "PCP", "LHL"},
                Map.of('L', leaves, 'H', stacks(Material.HOPPER), 'P', stacks(Material.PUMPKIN), 'C', stacks(Material.COMPOSTER)),
                Material.COMPOSTER, "item.advanced_composter.name"));
        entry("frost_core").recipes.add(new RecipeView(
                new String[]{"SIS", "IBI", "SIS"},
                Map.of('S', stacks(Material.SNOW_BLOCK), 'I', stacks(Material.PACKED_ICE), 'B', stacks(Material.HEART_OF_THE_SEA)),
                Material.SNOWBALL, "item.frost_core.name"));
        entry("guardian_core").recipes.add(new RecipeView(
                new String[]{"IBI", "BGB", "IBI"},
                Map.of('I', stacks(Material.IRON_BLOCK), 'B', stacks(Material.IRON_INGOT), 'G', stacks(Material.AMETHYST_SHARD)),
                Material.PRISMARINE_CRYSTALS, "item.guardian_core.name"));
    }

    /**
     * 按 id 查找开关条目。
     */
    private Entry entry(String id) {
        for (Entry entry : this.entries) {
            if (entry.id.equals(id)) {
                return entry;
            }
        }
        throw new IllegalArgumentException("Unknown seasoncraft entry: " + id);
    }

    /**
     * 把若干材质包装成同名物品列表（每个元素一个 ItemStack）。
     */
    private static List<ItemStack> stacks(Material... materials) {
        List<ItemStack> out = new ArrayList();
        for (Material material : materials) {
            out.add(new ItemStack(material));
        }
        return out;
    }

    /**
     * 收集所有以指定后缀结尾的可物品材质（用于“任意锄/斧/靴/铲”等候选）。
     */
    private static List<ItemStack> endingWith(String suffix) {
        List<ItemStack> out = new ArrayList();
        for (Material material : Material.values()) {
            if (material.isItem() && material.name().endsWith(suffix)) {
                out.add(new ItemStack(material));
            }
        }
        return out;
    }

    /**
     * 确保配置中存在默认开关项，并把当前配置状态应用到各条目。
     */
    private void ensureDefaultsAndApply() {
        FileConfiguration cfg = this.plugin.getConfig();
        if (!cfg.contains("seasoncraft.enabled")) {
            cfg.set("seasoncraft.enabled", true);
        }

        if (!cfg.contains("seasoncraft.gui_title")) {
            cfg.set("seasoncraft.gui_title", "&bSeasonCraft");
        }

        this.migrateLegacyGolemCoresSwitch(cfg);

        for (Entry entry : this.entries) {
            String path = "seasoncraft.recipes." + entry.id;
            if (!cfg.contains(path)) {
                cfg.set(path, true);
            }
        }

        this.plugin.saveConfig();

        for (Entry entry : this.entries) {
            this.setEntryEnabled(entry, this.isEnabled(entry.id));
        }

    }

    /**
     * 兼容旧版单一的 {@code seasoncraft.recipes.golem_cores} 开关：拆成两个核心条目后，
     * 把旧值继承给 {@code frost_core} 与 {@code guardian_core}，并移除旧键。
     */
    private void migrateLegacyGolemCoresSwitch(FileConfiguration cfg) {
        String legacyPath = "seasoncraft.recipes.golem_cores";
        if (!cfg.contains(legacyPath)) {
            return;
        }
        boolean legacyEnabled = cfg.getBoolean(legacyPath, true);
        if (!cfg.contains("seasoncraft.recipes.frost_core")) {
            cfg.set("seasoncraft.recipes.frost_core", legacyEnabled);
        }
        if (!cfg.contains("seasoncraft.recipes.guardian_core")) {
            cfg.set("seasoncraft.recipes.guardian_core", legacyEnabled);
        }
        cfg.set(legacyPath, null);
    }

    /**
     * 系统总开关（config: seasoncraft.enabled）。
     */
    private boolean isSystemEnabled() {
        return this.plugin.getConfig().getBoolean("seasoncraft.enabled", true);
    }

    /**
     * 查询某个条目是否启用（config: seasoncraft.recipes.<id>）。
     */
    private boolean isEnabled(String id) {
        return this.plugin.getConfig().getBoolean("seasoncraft.recipes." + id, true);
    }

    /**
     * 持久化某个条目的启用状态。
     */
    private void setEnabled(String id, boolean enabled) {
        this.plugin.getConfig().set("seasoncraft.recipes." + id, enabled);
        this.plugin.saveConfig();
    }

    /**
     * 根据状态执行条目的启用或禁用动作。
     */
    private void setEntryEnabled(Entry entry, boolean enabled) {
        if (enabled) {
            entry.enable.run();
        } else {
            entry.disable.run();
        }

    }

    /**
     * 处理 /seasoncraft：校验权限与系统开关后打开 GUI。
     */
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player player) {
            if (!player.hasPermission("aeternum.seasoncraft")) {
                player.sendMessage(this.lang.tr(player, "seasoncraft.msg.no_permission"));
                return true;
            } else if (!this.isSystemEnabled()) {
                player.sendMessage(this.lang.tr(player, "seasoncraft.msg.disabled"));
                return true;
            } else {
                this.openGui(player);
                return true;
            }
        } else {
            sender.sendMessage(this.lang.trServer("seasoncraft.msg.only_players"));
            return true;
        }
    }

    /**
     * 构建并打开 27 格的开关界面，居中摆放各条目图标。
     */
    private void openGui(Player player) {
        this.stopRecipeTask(player);
        Holder holder = new Holder(Screen.MENU, null, 0);
        int size = 27;
        Inventory inv = Bukkit.createInventory(holder, size, color(this.plugin.getConfig().getString("seasoncraft.gui_title", "&bSeasonCraft")));
        holder.inv = inv;
        ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta fm = filler.getItemMeta();
        if (fm != null) {
            fm.setDisplayName(" ");
            filler.setItemMeta(fm);
        }

        for (int i = 0; i < size; ++i) {
            inv.setItem(i, filler);
        }

        int[] slots = new int[]{10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22};

        for (int i = 0; i < this.entries.size() && i < slots.length; ++i) {
            inv.setItem(slots[i], this.buildEntryItem(player, (Entry) this.entries.get(i)));
        }

        player.openInventory(inv);
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6F, 1.4F);
    }

    /**
     * 根据条目当前状态构建图标物品（含 ON/OFF 标记与 PDC 标识）。
     */
    private ItemStack buildEntryItem(Player player, Entry entry) {
        boolean enabled = this.isEnabled(entry.id);
        ItemStack it = new ItemStack(entry.icon);
        ItemMeta meta = it.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(this.lang.tr(player, entry.nameKey));
            List<String> lore = new ArrayList();
            lore.add(" ");
            lore.add(this.lang.tr(player, enabled ? "seasoncraft.menu.status.on" : "seasoncraft.menu.status.off"));
            lore.add(this.lang.tr(player, "seasoncraft.menu.hint"));
            meta.setLore(lore);
            if (enabled) {
                meta.addEnchant(Enchantment.UNBREAKING, 1, true);
                meta.addItemFlags(new ItemFlag[]{ItemFlag.HIDE_ENCHANTS});
            }

            meta.getPersistentDataContainer().set(this.pdcIdKey, PersistentDataType.STRING, entry.id);
            it.setItemMeta(meta);
        }

        return it;
    }

    /**
     * 处理 SeasonCraft 界面点击：主菜单左键查看合成表详情、右键切换条目开关；
     * 详情界面点击工作台图标返回（多配方条目左键切换下一配方）。
     */
    @EventHandler(
            priority = EventPriority.HIGHEST
    )
    public void onInvClick(InventoryClickEvent event) {
        HumanEntity clicker = event.getWhoClicked();
        if (!(clicker instanceof Player player)) {
            return;
        }
        if (!(event.getInventory().getHolder() instanceof Holder holder)) {
            return;
        }

        event.setCancelled(true);
        if (event.getClickedInventory() != event.getInventory()) {
            return;
        }

        if (holder.screen == Screen.RECIPE) {
            if (event.getSlot() == WORKBENCH_SLOT) {
                Entry entry = this.entry(holder.entryId);
                if (event.isLeftClick() && entry.recipes.size() > 1) {
                    this.openRecipeView(player, entry, holder.recipeIndex + 1);
                } else if (event.isLeftClick() || event.isRightClick()) {
                    this.openGui(player);
                }
            }
            return;
        }

        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType() == Material.AIR) {
            return;
        }
        ItemMeta meta = clicked.getItemMeta();
        if (meta == null) {
            return;
        }
        String id = (String) meta.getPersistentDataContainer().get(this.pdcIdKey, PersistentDataType.STRING);
        if (id == null || id.isEmpty()) {
            return;
        }
        Entry entry = (Entry) this.entries.stream().filter((candidate) -> candidate.id.equals(id)).findFirst().orElse(null);
        if (entry == null) {
            return;
        }

        if (event.isLeftClick()) {
            this.openRecipeView(player, entry, 0);
        } else if (event.isRightClick()) {
            boolean newState = !this.isEnabled(id);
            this.setEnabled(id, newState);
            this.setEntryEnabled(entry, newState);
            event.getInventory().setItem(event.getSlot(), this.buildEntryItem(player, entry));
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7F, newState ? 1.6F : 0.9F);
            String stateText = this.lang.tr(player, newState ? "seasoncraft.menu.status.on" : "seasoncraft.menu.status.off");
            player.sendMessage(this.lang.trf(player, "seasoncraft.msg.toggled", Map.of(
                    "name", this.lang.tr(player, entry.nameKey),
                    "state", stateText)));
        }
    }

    /**
     * 打开某条目的合成表详情界面：3×3 配方格位于第 2~4 列，第 6 列中间是工作台图标，
     * 第 8 列中间是成品，其余格子用黑色玻璃占位。
     */
    private void openRecipeView(Player player, Entry entry, int recipeIndex) {
        if (entry.recipes.isEmpty()) {
            return;
        }
        int index = Math.floorMod(recipeIndex, entry.recipes.size());
        RecipeView view = entry.recipes.get(index);
        Holder holder = new Holder(Screen.RECIPE, entry.id, index);
        Inventory inv = Bukkit.createInventory(holder, 27, color(this.plugin.getConfig().getString("seasoncraft.gui_title", "&bSeasonCraft")));
        holder.inv = inv;
        ItemStack filler = new ItemStack(Material.BLACK_STAINED_GLASS_PANE);
        ItemMeta fm = filler.getItemMeta();
        if (fm != null) {
            fm.setDisplayName(" ");
            filler.setItemMeta(fm);
        }
        for (int i = 0; i < 27; i++) {
            inv.setItem(i, filler);
        }
        for (int cell = 0; cell < RECIPE_GRID_SLOTS.length; cell++) {
            char symbol = view.shape()[cell / 3].charAt(cell % 3);
            if (symbol != ' ') {
                List<ItemStack> options = view.options().get(symbol);
                if (options != null && !options.isEmpty()) {
                    inv.setItem(RECIPE_GRID_SLOTS[cell], options.get(0).clone());
                }
            }
        }
        inv.setItem(WORKBENCH_SLOT, this.buildWorkbenchItem(player, entry, index));
        inv.setItem(RESULT_SLOT, this.buildRecipeResult(player, view));

        this.stopRecipeTask(player);
        player.openInventory(inv);
        this.startRecipeAnimation(player, holder, view);
    }

    /**
     * 构建详情界面的工作台图标（多配方时左键切下一个配方，否则左键返回主菜单）。
     */
    private ItemStack buildWorkbenchItem(Player player, Entry entry, int recipeIndex) {
        ItemStack it = new ItemStack(Material.CRAFTING_TABLE);
        ItemMeta meta = it.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(this.lang.tr(player, "seasoncraft.recipe.workbench"));
            List<String> lore = new ArrayList();
            lore.add("§8" + (recipeIndex + 1) + "/" + entry.recipes.size());
            if (entry.recipes.size() > 1) {
                lore.add(this.lang.tr(player, "seasoncraft.recipe.next"));
            } else {
                lore.add(this.lang.tr(player, "seasoncraft.recipe.back"));
            }
            meta.setLore(lore);
            it.setItemMeta(meta);
        }
        return it;
    }

    /**
     * 构建详情界面的成品展示物品（使用条目对应的本地化名称）。
     */
    private ItemStack buildRecipeResult(Player player, RecipeView view) {
        ItemStack it = new ItemStack(view.resultIcon());
        ItemMeta meta = it.getItemMeta();
        if (meta != null) {
            String name = this.lang.tr(player, view.resultNameKey());
            if (!name.equals(view.resultNameKey())) {
                meta.setDisplayName(name);
            }
            List<String> lore = new ArrayList();
            lore.add(this.lang.tr(player, "seasoncraft.recipe.result"));
            meta.setLore(lore);
            it.setItemMeta(meta);
        }
        return it;
    }

    /**
     * 启动配方详情的候选物品轮播：每 20 tick（1 秒）把所有存在多个候选的配料格切到下一个候选。
     */
    private void startRecipeAnimation(Player player, Holder holder, RecipeView view) {
        boolean hasChoices = false;
        for (List<ItemStack> options : view.options().values()) {
            if (options.size() > 1) {
                hasChoices = true;
                break;
            }
        }
        if (!hasChoices) {
            return;
        }
        int[] step = new int[]{1};
        BukkitTask task = Bukkit.getScheduler().runTaskTimer(this.plugin, () -> {
            if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() != holder) {
                this.stopRecipeTask(player);
                return;
            }
            for (int cell = 0; cell < RECIPE_GRID_SLOTS.length; cell++) {
                char symbol = view.shape()[cell / 3].charAt(cell % 3);
                if (symbol == ' ') {
                    continue;
                }
                List<ItemStack> options = view.options().get(symbol);
                if (options != null && options.size() > 1) {
                    holder.inv.setItem(RECIPE_GRID_SLOTS[cell], options.get(step[0] % options.size()).clone());
                }
            }
            step[0]++;
        }, 20L, 20L);
        this.recipeTasks.put(player.getUniqueId(), task);
    }

    /**
     * 取消某玩家当前配方详情的轮播任务。
     */
    private void stopRecipeTask(Player player) {
        BukkitTask task = this.recipeTasks.remove(player.getUniqueId());
        if (task != null) {
            task.cancel();
        }
    }

    /**
     * 界面关闭监听：取消该玩家的配方详情轮播任务。
     */
    @EventHandler
    public void onInvClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof Holder && event.getPlayer() instanceof Player player) {
            this.stopRecipeTask(player);
        }
    }

    /**
     * 把 {@code &} 颜色代码转换为 Minecraft 的 {@code §} 颜色代码。
     */
    private static String color(String text) {
        return text == null ? "" : text.replace("&", "§");
    }

    /**
     * 一条合成表详情视图：3 行 3 列的配方形状、每个符号的候选物品列表与成品显示材质/名称键。
     */
    private record RecipeView(String[] shape, Map<Character, List<ItemStack>> options, Material resultIcon, String resultNameKey) {
    }

    /**
     * GUI 中的一个可开关条目：id、名称语言键、图标材质与启停动作。
     */
    private static final class Entry {
        final String id;
        final String nameKey;
        final Material icon;
        final Runnable enable;
        final Runnable disable;
        final List<RecipeView> recipes = new ArrayList();

        Entry(String id, String nameKey, Material icon, Runnable enable, Runnable disable) {
            super();
            this.id = id;
            this.nameKey = nameKey;
            this.icon = icon;
            this.enable = enable;
            this.disable = disable;
        }
    }

    /**
     * GUI 的 {@link InventoryHolder} 标识，用于在事件中识别本界面。
     */
    private enum Screen {
        MENU,
        RECIPE
    }

    private static final class Holder implements InventoryHolder {
        private final Screen screen;
        private final String entryId;
        private final int recipeIndex;
        private Inventory inv;

        private Holder(Screen screen, String entryId, int recipeIndex) {
            super();
            this.screen = screen;
            this.entryId = entryId;
            this.recipeIndex = recipeIndex;
        }

        @Override
        public Inventory getInventory() {
            return this.inv;
        }
    }
}
