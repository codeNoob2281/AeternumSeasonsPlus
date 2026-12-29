package kinkin.aeternum.farming;

import java.util.concurrent.ThreadLocalRandom;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * 自定义食物的食用效果监听器。
 *
 * <p>在玩家食用已识别的农业食物后，按 {@link FarmingFoodCatalog} 的规则判定是否腐坏：
 * 腐坏时延迟 1 tick 施加中毒，否则延迟 1 tick 施加食物增益并写入持久化的冷却时间戳。
 * 所有延迟回调都会重新检查 {@link #allowed(Player)}（模块运行中、插件启用、玩家在线且世界允许），
 * 与 {@code start()}/{@code stop()} 的启停状态配合，避免停用或切换世界后仍发放效果。</p>
 */
final class FarmingFoodService implements Listener {
    private final Plugin plugin;
    private final SchedulerAdapter scheduler;
    private final FarmingSettings settings;
    private final PluginSettingsAdapter worlds;
    private final FarmingItemRegistry items;
    private final FarmingFoodCatalog foods;
    private final NamespacedKey cooldown;
    private volatile boolean running;

    FarmingFoodService(Plugin plugin, SchedulerAdapter scheduler, FarmingSettings settings, PluginSettingsAdapter worlds, FarmingItemRegistry items, FarmingFoodCatalog foods) {
        this.plugin = plugin;
        this.scheduler = scheduler;
        this.settings = settings;
        this.worlds = worlds;
        this.items = items;
        this.foods = foods;
        this.cooldown = new NamespacedKey(plugin, "farming_food_bonus_until_v1");
    }

    void start() {
        this.running = true;
    }

    void stop() {
        this.running = false;
    }

    @EventHandler(
            priority = EventPriority.MONITOR,
            ignoreCancelled = true
    )
    public void consume(PlayerItemConsumeEvent event) {
        if (!this.running || event.isCancelled()) {
            return;
        }

        ItemStack item = event.getItem();
        String id = this.items.identity(item).orElse(null);
        if (id == null || !this.items.matches(item, id)) {
            return;
        }

        Player player = event.getPlayer();
        if (this.foods.spoils(id, ThreadLocalRandom.current().nextDouble())) {
            this.scheduler.playerLater(player, () -> {
                if (this.allowed(player) && !player.hasPotionEffect(PotionEffectType.POISON)) {
                    player.addPotionEffect(new PotionEffect(PotionEffectType.POISON, this.foods.poisonTicks(), 0));
                }
            }, 1L);
        } else {
            FarmingFoodCatalog.Food food = this.foods.get(id);
            if (food != null && (food.clearFreezing() || !food.effects().isEmpty())) {
                this.scheduler.playerLater(player, () -> this.apply(player, food), 1L);
            }
        }
    }

    private boolean allowed(Player player) {
        return this.running && this.plugin.isEnabled() && player.isOnline()
                && this.worlds.allows(player.getWorld().getName())
                && this.settings.allowsWorld(player.getWorld().getName());
    }

    /**
     * 即时解冻不受药水增益冷却影响。逐项跳过已有的效果；至少一项添加成功才写入一次冷却。
     */
    private void apply(Player player, FarmingFoodCatalog.Food food) {
        if (!this.allowed(player)) {
            return;
        }
        if (food.clearFreezing()) {
            player.setFreezeTicks(0);
            player.removePotionEffect(PotionEffectType.FREEZING);
        }
        if (food.effects().isEmpty()) {
            return;
        }

        PersistentDataContainer data = player.getPersistentDataContainer();
        Long until = data.get(this.cooldown, PersistentDataType.LONG);
        long now = System.currentTimeMillis();
        if (until != null && until > now) {
            return;
        }

        boolean applied = false;
        for (FarmingFoodCatalog.Effect bonus : food.effects()) {
            PotionEffectType type = PotionEffectType.getByKey(NamespacedKey.minecraft(bonus.type()));
            if (type == null || player.hasPotionEffect(type)) {
                continue;
            }
            if (player.addPotionEffect(new PotionEffect(type, bonus.durationTicks(), bonus.amplifier(), false, true, true))) {
                applied = true;
            }
        }

        if (applied) {
            data.set(this.cooldown, PersistentDataType.LONG, now + this.foods.bonusCooldownTicks() * 50L);
        }
    }
}
