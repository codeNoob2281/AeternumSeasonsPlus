package kinkin.aeternum.legacy.food;

import kinkin.aeternum.AeternumSeasonsPlugin;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Levelled;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.concurrent.ThreadLocalRandom;

/**
 * 旧版季节食物事件监听器（legacy 兼容层）。
 *
 * <p>处理旧版食材/旧版 8 道菜的食用效果，并拦截旧版种子的种植尝试（旧版作物与旧版工作台配方
 * 均已停用）。作物生长、外观、合成配方与战利品掉落由 farming 模块接管。</p>
 */
public final class LegacyFoodListener implements Listener {
    private final AeternumSeasonsPlugin plugin;
    private final LegacyFoodCatalog catalog;
    private final SchedulerAdapter scheduler;

    public LegacyFoodListener(AeternumSeasonsPlugin plugin, LegacyFoodCatalog catalog) {
        this.plugin = plugin;
        this.catalog = catalog;
        this.scheduler = new SchedulerAdapter(plugin);
    }

    /**
     * 注册事件监听，并清除在线玩家背包中旧版食物的发光标记。
     */
    public void register() {
        Bukkit.getPluginManager().registerEvents(this, this.plugin);
        for (Player player : Bukkit.getOnlinePlayers()) {
            this.catalog.removeFoodGlint(player);
        }
    }

    /**
     * 注销事件监听。
     */
    public void unregister() {
        HandlerList.unregisterAll(this);
    }

    /**
     * 旧版种子禁止种植：只拦截真正会触发放置的右键情形（番茄/洋葱在耕地上、水稻在水源或耕地上），
     * 不影响旧版种子用于合成、食用或点击其他方块。
     */
    @EventHandler(ignoreCancelled = true)
    public void onLegacySeedUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) {
            return;
        }
        String foodId = this.catalog.getFoodId(event.getItem());
        if (!this.isLegacyPlantingTarget(foodId, event.getClickedBlock())) {
            return;
        }
        event.setCancelled(true);
        this.sendPlantDisabled(event.getPlayer());
    }

    /**
     * 兜底拦截可能以方块放置事件触发的旧版种子种植。
     */
    @EventHandler(ignoreCancelled = true)
    public void onLegacySeedPlace(BlockPlaceEvent event) {
        if (!this.isLegacySeed(this.catalog.getFoodId(event.getItemInHand()))) {
            return;
        }
        event.setCancelled(true);
        this.sendPlantDisabled(event.getPlayer());
    }

    /**
     * 发射器也不得把旧版种子当作原版种子撒下。
     */
    @EventHandler(ignoreCancelled = true)
    public void onLegacySeedDispense(BlockDispenseEvent event) {
        if (this.isLegacySeed(this.catalog.getFoodId(event.getItem()))) {
            event.setCancelled(true);
        }
    }

    private void sendPlantDisabled(Player player) {
        player.sendMessage(this.plugin.lang.tr(player, "legacy.exchange.plant_disabled"));
    }

    private boolean isLegacySeed(String foodId) {
        return "tomato".equals(foodId) || "onion".equals(foodId) || "rice".equals(foodId);
    }

    private boolean isLegacyPlantingTarget(String foodId, Block clicked) {
        if (!this.isLegacySeed(foodId)) {
            return false;
        }
        Block above = clicked.getRelative(BlockFace.UP);
        if ("rice".equals(foodId)) {
            Block water = clicked.getType() == Material.WATER ? clicked : above;
            if (water.getType() == Material.WATER && water.getBlockData() instanceof Levelled levelled && levelled.getLevel() == 0) {
                return true;
            }
        }
        return clicked.getType() == Material.FARMLAND && above.getType().isAir();
    }

    /**
     * 监听食物被消耗：番茄有概率附加饥饿效果；旧版菜肴则延迟一 tick 结算饥饿值与饱和度，
     * 并触发对应菜肴的特殊效果。
     */
    @EventHandler(ignoreCancelled = true)
    public void onConsumeFood(PlayerItemConsumeEvent event) {
        String foodId = this.catalog.getFoodId(event.getItem());
        if ("tomato".equals(foodId)) {
            if (ThreadLocalRandom.current().nextDouble() < 0.1) {
                event.getPlayer().addPotionEffect(new PotionEffect(PotionEffectType.HUNGER, 200, 0, false, true, true));
            }
            return;
        }
        if (foodId == null || !this.catalog.isDishId(foodId)) {
            return;
        }
        Player player = event.getPlayer();
        int targetFood = Math.min(20, player.getFoodLevel() + this.foodPoints(foodId));
        float targetSaturation = Math.min(20.0F, player.getSaturation() + this.saturationPoints(foodId));
        this.scheduler.playerLater(player, () -> {
            if (player.isOnline()) {
                player.setFoodLevel(targetFood);
                player.setSaturation(Math.min((float) targetFood, targetSaturation));
                this.applyConsumedFoodEffects(player, foodId);
            }
        }, 1L);
    }

    /**
     * 返回指定旧版菜肴恢复的饥饿值点数。
     */
    private int foodPoints(String foodId) {
        return switch (foodId) {
            case "tomato_salad" -> 4;
            case "vegetable_bread" -> 7;
            case "meat_sandwich" -> 8;
            case "beef_rice_stew" -> 10;
            case "coffee", "herbal_tea" -> 3;
            case "energy_drink" -> 2;
            case "hot_chocolate" -> 5;
            default -> 0;
        };
    }

    /**
     * 返回指定旧版菜肴恢复的饱和度点数。
     */
    private float saturationPoints(String foodId) {
        return switch (foodId) {
            case "tomato_salad" -> 4.0F;
            case "vegetable_bread" -> 6.0F;
            case "meat_sandwich" -> 7.0F;
            case "beef_rice_stew" -> 8.0F;
            case "coffee", "herbal_tea" -> 3.0F;
            case "energy_drink" -> 2.0F;
            case "hot_chocolate" -> 5.0F;
            default -> 0.0F;
        };
    }

    /**
     * 根据旧版菜肴 ID 分派到对应进食/饮用效果。
     */
    private void applyConsumedFoodEffects(Player player, String foodId) {
        switch (foodId) {
            case "tomato_salad" -> this.eatTomatoSalad(player);
            case "vegetable_bread" -> this.eatVegetableBread(player);
            case "meat_sandwich" -> this.eatMeatSandwich(player);
            case "beef_rice_stew" -> this.eatBeefRiceStew(player);
            case "coffee" -> this.drinkCoffee(player);
            case "herbal_tea" -> this.drinkHerbalTea(player);
            case "energy_drink" -> this.drinkEnergy(player);
            case "hot_chocolate" -> this.drinkHotChocolate(player);
            default -> {
            }
        }
    }

    /**
     * 番茄沙拉：给予生命恢复。
     */
    private void eatTomatoSalad(Player player) {
        player.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 120, 0, false, true, true));
    }

    /**
     * 蔬菜面包：给予伤害吸收。
     */
    private void eatVegetableBread(Player player) {
        player.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 300, 0, false, true, true));
    }

    /**
     * 肉三明治：给予抗性提升与力量。
     */
    private void eatMeatSandwich(Player player) {
        player.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 200, 0, false, true, true));
        player.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, 160, 0, false, true, true));
    }

    /**
     * 牛肉饭炖：给予生命恢复与饱和。
     */
    private void eatBeefRiceStew(Player player) {
        player.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 200, 0, false, true, true));
        player.addPotionEffect(new PotionEffect(PotionEffectType.SATURATION, 60, 0, false, true, true));
    }

    /**
     * 咖啡：解除冰冻，给予速度与夜视。
     */
    private void drinkCoffee(Player player) {
        player.setFreezeTicks(0);
        player.removePotionEffect(PotionEffectType.FREEZING);
        player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 900, 0, false, true, true));
        player.addPotionEffect(new PotionEffect(PotionEffectType.NIGHT_VISION, 1200, 0, false, true, true));
    }

    /**
     * 花草茶：解除冰冻，给予生命恢复与生命提升。
     */
    private void drinkHerbalTea(Player player) {
        player.setFreezeTicks(0);
        player.removePotionEffect(PotionEffectType.FREEZING);
        player.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 160, 0, false, true, true));
        player.addPotionEffect(new PotionEffect(PotionEffectType.HEALTH_BOOST, 600, 0, false, true, true));
    }

    /**
     * 能量饮料：给予二级速度与二级急迫。
     */
    private void drinkEnergy(Player player) {
        player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 500, 1, false, true, true));
        player.addPotionEffect(new PotionEffect(PotionEffectType.HASTE, 500, 1, false, true, true));
    }

    /**
     * 热巧克力：解除冰冻，给予抗性提升与伤害吸收。
     */
    private void drinkHotChocolate(Player player) {
        player.setFreezeTicks(0);
        player.removePotionEffect(PotionEffectType.FREEZING);
        player.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 400, 0, false, true, true));
        player.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 600, 1, false, true, true));
    }
}
