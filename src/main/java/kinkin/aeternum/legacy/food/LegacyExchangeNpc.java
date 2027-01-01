package kinkin.aeternum.legacy.food;

import kinkin.aeternum.AeternumSeasonsPlugin;
import kinkin.aeternum.farming.FarmingModule;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import kinkin.aeternum.farming.guide.GuideMenu;
import kinkin.aeternum.util.PlatformScheduler.TaskHandle;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 旧版物品兑换村民（legacy exchange NPC）。
 *
 * <p>由 {@code /seasonfood legacy_exchange_npc summon} 召唤、{@code ... remove} 移除附近村民：
 * 村民设置 {@code setAI(false)}、
 * {@code setInvulnerable(true)} 与 {@code setCollidable(true)}，并写入 {@code legacy_exchange_npc}
 * 持久化标签用于识别。右键该村民会打开发放式兑换菜单，把旧版 3 种种子/食材与 8 道旧菜逐项换成
 * {@link Offer} 中对应的新版 farming 物品（左键兑 1 个，Shift+左键兑该种全部，另有全部兑换按钮）。</p>
 *
 * <p>无 AI 的村民不会自己转头：登记过的村民每 10 tick 朝向 16 格内最近的玩家。</p>
 *
 * <p>兑换表无严格等价时按名称/品类取最接近的新版食物（见 {@link #OFFERS}）；数量按 1:1 换算。</p>
 */
public final class LegacyExchangeNpc implements Listener {
    private static final int MENU_SIZE = 54;
    private static final int ALL_SLOT = 49;
    private static final int FIRST_OFFER_SLOT = 10;
    private static final double LOOK_RANGE = 16.0;
    private static final double REMOVE_RANGE = 32.0;

    /**
     * 旧版 ID 到新版 farming 物品 ID 的 1:1 兑换表。
     */
    private static final List<Offer> OFFERS = List.of(
            new Offer("tomato", "tomato_seed"),
            new Offer("onion", "onion"),
            new Offer("rice", "rice_seed"),
            new Offer("tomato_salad", "tomato_onion_salad"),
            new Offer("vegetable_bread", "vegetable_rice"),
            new Offer("meat_sandwich", "beef_sandwich"),
            new Offer("beef_rice_stew", "beef_rice_stew"),
            new Offer("coffee", "coffee"),
            new Offer("herbal_tea", "herb_tea"),
            new Offer("energy_drink", "grape_tea"),
            new Offer("hot_chocolate", "hot_chocolate"));

    private final AeternumSeasonsPlugin plugin;
    private final LegacyFoodCatalog catalog;
    private final NamespacedKey npcKey;
    private final SchedulerAdapter scheduler;
    private final Set<UUID> npcIds = ConcurrentHashMap.newKeySet();
    private TaskHandle lookTask;

    public LegacyExchangeNpc(AeternumSeasonsPlugin plugin, LegacyFoodCatalog catalog) {
        this.plugin = plugin;
        this.catalog = catalog;
        this.npcKey = new NamespacedKey(plugin, "legacy_exchange_npc");
        this.scheduler = new SchedulerAdapter(plugin);
    }

    /**
     * 注册实体交互与兑换菜单的点击守卫。
     */
    public void register() {
        Bukkit.getPluginManager().registerEvents(this, this.plugin);
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (this.isExchangeNpc(entity)) {
                    this.npcIds.add(entity.getUniqueId());
                }
            }
        }
        if (this.lookTask == null) {
            this.lookTask = this.scheduler.repeatGlobal(this::faceNearbyPlayers, 10L, 10L);
        }
    }

    /**
     * 注销本监听器的全部事件处理器。
     */
    public void unregister() {
        HandlerList.unregisterAll(this);
        if (this.lookTask != null) {
            this.lookTask.cancel();
            this.lookTask = null;
        }
        this.npcIds.clear();
    }

    /**
     * 在玩家当前位置召唤一个无 AI、无敌、可碰撞的旧版兑换村民。
     */
    public Villager summon(Player player) {
        Villager villager = player.getWorld().spawn(player.getLocation(), Villager.class);
        villager.setAI(false);
        villager.setInvulnerable(true);
        villager.setCollidable(true);
        villager.setPersistent(true);
        villager.setRemoveWhenFarAway(false);
        villager.setSilent(true);
        villager.setCustomName(this.plugin.lang.tr(player, "legacy.exchange.npc_name"));
        villager.setCustomNameVisible(true);
        villager.getPersistentDataContainer().set(this.npcKey, PersistentDataType.BYTE, (byte) 1);
        this.npcIds.add(villager.getUniqueId());
        player.sendMessage(this.plugin.lang.tr(player, "legacy.exchange.summoned"));
        return villager;
    }

    /**
     * 移除玩家 32 格内的全部旧物兑换村民，返回移除数量。
     */
    public int removeNearby(Player player) {
        int removed = 0;
        Location origin = player.getLocation();
        double range = REMOVE_RANGE * REMOVE_RANGE;
        for (Entity entity : new ArrayList<>(player.getWorld().getEntities())) {
            if (!this.isExchangeNpc(entity) || entity.getLocation().distanceSquared(origin) > range) {
                continue;
            }
            entity.remove();
            this.npcIds.remove(entity.getUniqueId());
            ++removed;
        }
        return removed;
    }

    /**
     * 让登记的兑换村民看向 16 格内最近的玩家；无 AI 村民不会自行转头。
     *
     * <p>全局定时任务只负责找到实体并调度；邻居查询与转向在村民所属区域线程执行（Folia 安全）。</p>
     */
    private void faceNearbyPlayers() {
        for (UUID id : this.npcIds) {
            Entity entity = Bukkit.getEntity(id);
            if (!(entity instanceof Villager villager)) {
                continue;
            }
            this.scheduler.entity(villager, () -> this.faceNearestPlayer(id, villager), () -> this.npcIds.remove(id));
        }
    }

    /**
     * 在村民所属区域线程内寻找 16 格内最近玩家并让村民转向该玩家。
     */
    private void faceNearestPlayer(UUID id, Villager villager) {
        if (!villager.isValid()) {
            this.npcIds.remove(id);
            return;
        }
        Player nearest = null;
        double bestDistance = LOOK_RANGE * LOOK_RANGE;
        for (Entity nearby : villager.getNearbyEntities(LOOK_RANGE, LOOK_RANGE, LOOK_RANGE)) {
            if (nearby instanceof Player player) {
                double distance = player.getLocation().distanceSquared(villager.getLocation());
                if (distance <= bestDistance) {
                    nearest = player;
                    bestDistance = distance;
                }
            }
        }
        if (nearest != null) {
            Location eye = villager.getEyeLocation();
            eye.setDirection(nearest.getEyeLocation().toVector().subtract(eye.toVector()));
            villager.setRotation(eye.getYaw(), eye.getPitch());
        }
    }

    /**
     * 判断实体是否是带 {@code legacy_exchange_npc} 标签的兑换村民。
     */
    private boolean isExchangeNpc(Entity entity) {
        return entity instanceof Villager
                && entity.getPersistentDataContainer().has(this.npcKey, PersistentDataType.BYTE);
    }

    /**
     * 右键兑换村民：取消原版村民交易界面，打开旧版物品兑换菜单。
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEntityEvent event) {
        if (!this.isExchangeNpc(event.getRightClicked())) {
            return;
        }
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        if (this.plugin.getFarming() == null || !this.plugin.getFarming().enabled()) {
            player.sendMessage(this.plugin.lang.tr(player, "legacy.exchange.unavailable"));
            return;
        }
        this.open(player);
    }

    /**
     * 兑换村民无敌：取消对其造成的任何伤害。
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamage(EntityDamageEvent event) {
        if (this.isExchangeNpc(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    /**
     * 打开兑换菜单：每个旧版物品占一格，附带对应新版物品、名称与操作提示；
     * 目标新版物品无法创建的选项不显示也不注册点击映射。
     */
    private void open(Player player) {
        // farming.createItem 的显示名走 LangAdapter.text，需要把玩家设为当前翻译上下文才会用玩家语言。
        LangAdapter.withViewer(player, () -> {
            ExchangeMenu menu = new ExchangeMenu(this.plugin.lang.tr(player, "legacy.exchange.title"));
            for (int index = 0; index < OFFERS.size(); index++) {
                Offer offer = OFFERS.get(index);
                ItemStack icon = this.offerIcon(player, offer);
                if (icon != null) {
                    menu.offer(FIRST_OFFER_SLOT + index, icon, offer);
                }
            }
            menu.all(GuideMenu.icon(org.bukkit.Material.HOPPER,
                    this.plugin.lang.tr(player, "legacy.exchange.all_title"),
                    this.plugin.lang.tr(player, "legacy.exchange.all_lore")));
            player.openInventory(menu.getInventory());
        });
    }

    /**
     * 构造单个兑换选项的按钮：图标使用新版物品，lore 同时注明旧版名称、新版名称与操作方式。
     * 目标新版物品无法创建时返回 {@code null}。
     */
    private ItemStack offerIcon(Player player, Offer offer) {
        ItemStack icon = this.createNew(offer.newId(), 1);
        if (icon == null) {
            return null;
        }
        ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            List<String> lore = meta.getLore() == null ? new ArrayList<>() : new ArrayList<>(meta.getLore());
            lore.add(this.plugin.lang.trf(player, "legacy.exchange.old", Map.of("name", this.legacyName(player, offer.legacyId()))));
            lore.add(this.plugin.lang.trf(player, "legacy.exchange.new", Map.of("name", this.newName(player, offer.newId()))));
            lore.add(this.plugin.lang.tr(player, "legacy.exchange.click_one"));
            lore.add(this.plugin.lang.tr(player, "legacy.exchange.click_all"));
            meta.setLore(lore);
            icon.setItemMeta(meta);
        }
        return icon;
    }

    /**
     * 创建指定数量的新版兑换物品；农业模块不可用、ID 未注册或创建失败时返回 {@code null}。
     */
    private ItemStack createNew(String newId, int amount) {
        FarmingModule farming = this.plugin.getFarming();
        if (farming == null || !farming.enabled()) {
            return null;
        }
        try {
            return farming.createItem(newId, amount);
        } catch (RuntimeException error) {
            return null;
        }
    }

    private String legacyName(Player player, String legacyId) {
        return this.plugin.lang.tr(player, "items.food." + legacyId + ".name");
    }

    private String newName(Player player, String newId) {
        return this.plugin.lang.tr(player, "farming.item." + newId);
    }

    /**
     * 兑换菜单点击：全部取消原版拿取；选项格左键兑 1 个、Shift+左键兑该种全部，
     * 「全部兑换」格兑换背包里所有可兑换的旧版物品。
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof ExchangeMenu menu)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getRawSlot() == ALL_SLOT) {
            this.exchangeAll(player);
            return;
        }
        Offer offer = menu.offerAt(event.getRawSlot());
        if (offer == null) {
            return;
        }
        if (event.getClick().isShiftClick()) {
            this.exchangeAllOf(player, offer);
        } else if (event.getClick() == ClickType.LEFT || event.getClick() == ClickType.RIGHT) {
            this.exchangeOne(player, offer);
        }
    }

    /**
     * 兑换菜单内拖拽一律取消。
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof ExchangeMenu) {
            event.setCancelled(true);
        }
    }

    private void exchangeOne(Player player, Offer offer) {
        List<ItemStack> reward = this.createReward(player, offer.newId(), 1);
        if (reward == null) {
            player.sendMessage(this.plugin.lang.tr(player, "legacy.exchange.item_unavailable"));
            return;
        }
        if (this.removeLegacy(player, offer.legacyId(), 1) != 1) {
            player.sendMessage(this.plugin.lang.trf(player, "legacy.exchange.no_item", Map.of("name", this.legacyName(player, offer.legacyId()))));
            return;
        }
        this.deliver(player, reward);
        player.sendMessage(this.plugin.lang.trf(player, "legacy.exchange.success", Map.of(
                "old", this.legacyName(player, offer.legacyId()), "new", this.newName(player, offer.newId()))));
    }

    private void exchangeAllOf(Player player, Offer offer) {
        int count = this.countLegacy(player, offer.legacyId());
        if (count <= 0) {
            player.sendMessage(this.plugin.lang.trf(player, "legacy.exchange.no_item", Map.of("name", this.legacyName(player, offer.legacyId()))));
            return;
        }
        List<ItemStack> reward = this.createReward(player, offer.newId(), count);
        if (reward == null) {
            player.sendMessage(this.plugin.lang.tr(player, "legacy.exchange.item_unavailable"));
            return;
        }
        int removed = this.removeLegacy(player, offer.legacyId(), count);
        if (removed <= 0) {
            player.sendMessage(this.plugin.lang.trf(player, "legacy.exchange.no_item", Map.of("name", this.legacyName(player, offer.legacyId()))));
            return;
        }
        this.deliver(player, reward);
        player.sendMessage(this.plugin.lang.trf(player, "legacy.exchange.all_done", Map.of("count", removed)));
    }

    private void exchangeAll(Player player) {
        int total = 0;
        for (Offer offer : OFFERS) {
            int count = this.countLegacy(player, offer.legacyId());
            if (count <= 0) {
                continue;
            }
            List<ItemStack> reward = this.createReward(player, offer.newId(), count);
            if (reward == null) {
                continue;
            }
            int removed = this.removeLegacy(player, offer.legacyId(), count);
            if (removed <= 0) {
                continue;
            }
            this.deliver(player, reward);
            total += removed;
        }
        if (total == 0) {
            player.sendMessage(this.plugin.lang.tr(player, "legacy.exchange.all_none"));
            return;
        }
        player.sendMessage(this.plugin.lang.trf(player, "legacy.exchange.all_done", Map.of("count", total)));
    }

    /**
     * 统计背包（含副手）中指定旧版的物品数量。
     */
    private int countLegacy(Player player, String legacyId) {
        int count = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack != null && legacyId.equals(this.catalog.getFoodId(stack))) {
                count += stack.getAmount();
            }
        }
        ItemStack offHand = player.getInventory().getItemInOffHand();
        if (offHand != null && legacyId.equals(this.catalog.getFoodId(offHand))) {
            count += offHand.getAmount();
        }
        return count;
    }

    /**
     * 从背包（含副手）移除指定旧版物品，返回实际移除的数量。
     */
    private int removeLegacy(Player player, String legacyId, int amount) {
        PlayerInventory inventory = player.getInventory();
        ItemStack[] storage = inventory.getStorageContents();
        int remaining = amount;
        boolean changed = false;
        for (int index = 0; index < storage.length && remaining > 0; index++) {
            ItemStack stack = storage[index];
            if (stack == null || !legacyId.equals(this.catalog.getFoodId(stack))) {
                continue;
            }
            int take = Math.min(stack.getAmount(), remaining);
            stack.setAmount(stack.getAmount() - take);
            remaining -= take;
            changed = true;
            if (stack.getAmount() <= 0) {
                storage[index] = null;
            }
        }
        if (changed) {
            inventory.setStorageContents(storage);
        }
        if (remaining > 0) {
            ItemStack offHand = inventory.getItemInOffHand();
            if (offHand != null && legacyId.equals(this.catalog.getFoodId(offHand))) {
                int take = Math.min(offHand.getAmount(), remaining);
                offHand.setAmount(offHand.getAmount() - take);
                remaining -= take;
                if (offHand.getAmount() <= 0) {
                    inventory.setItemInOffHand(null);
                } else {
                    inventory.setItemInOffHand(offHand);
                }
            }
        }
        return amount - remaining;
    }

    /**
     * 按玩家语言预先构造兑换奖励（按最大堆叠数拆分）；任一步骤失败返回 {@code null}，此时旧物品尚未扣除。
     */
    private List<ItemStack> createReward(Player player, String newId, int amount) {
        List<ItemStack> reward = new ArrayList<>();
        LangAdapter.withViewer(player, () -> {
            FarmingModule farming = this.plugin.getFarming();
            if (farming == null || !farming.enabled()) {
                return;
            }
            try {
                int limit = Math.max(1, farming.itemStackLimit(newId));
                int remaining = amount;
                while (remaining > 0) {
                    int stackAmount = Math.min(remaining, limit);
                    ItemStack item = farming.createItem(newId, stackAmount);
                    if (item == null) {
                        reward.clear();
                        return;
                    }
                    reward.add(item);
                    remaining -= stackAmount;
                }
            } catch (RuntimeException error) {
                reward.clear();
            }
        });
        return reward.isEmpty() ? null : reward;
    }

    /**
     * 把已构造好的奖励物品放入背包；放不下的部分掉落在玩家脚下。
     */
    private void deliver(Player player, List<ItemStack> items) {
        for (ItemStack item : items) {
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(item);
            for (ItemStack drop : leftover.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), drop);
            }
        }
    }

    /**
     * 按旧版 ID 返回兑换的新版物品 ID；无法兑换时返回 {@code null}。
     */
    static String newItemFor(String legacyId) {
        for (Offer offer : OFFERS) {
            if (offer.legacyId().equals(legacyId)) {
                return offer.newId();
            }
        }
        return null;
    }

    /**
     * 兑换菜单：以自身作为 InventoryHolder 的 54 格背包，记录每格对应的兑换选项。
     */
    private static final class ExchangeMenu implements InventoryHolder {
        private final Inventory inventory;
        private final Map<Integer, Offer> offers = new HashMap<>();

        ExchangeMenu(String title) {
            this.inventory = Bukkit.createInventory(this, MENU_SIZE, title);
        }

        @Override
        public Inventory getInventory() {
            return this.inventory;
        }

        void offer(int slot, ItemStack icon, Offer offer) {
            this.inventory.setItem(slot, icon);
            this.offers.put(slot, offer);
        }

        Offer offerAt(int slot) {
            return this.offers.get(slot);
        }

        void all(ItemStack icon) {
            this.inventory.setItem(ALL_SLOT, icon);
        }
    }

    /**
     * 一条旧版 ID → 新版 ID 的兑换选项。
     */
    private record Offer(String legacyId, String newId) {
    }
}
