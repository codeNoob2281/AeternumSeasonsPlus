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
      if (this.running && !event.isCancelled()) {
         ItemStack item = event.getItem();
         String id = (String)this.items.identity(item).orElse(null);
         if (id != null && this.items.matches(item, id)) {
            Player player = event.getPlayer();
            if (this.foods.spoils(id, ThreadLocalRandom.current().nextDouble())) {
               this.scheduler.playerLater(player, () -> {
                  if (this.allowed(player) && !player.hasPotionEffect(PotionEffectType.POISON)) {
                     player.addPotionEffect(new PotionEffect(PotionEffectType.POISON, this.foods.poisonTicks(), 0));
                  }

               }, 1L);
            } else {
               FarmingFoodCatalog.Food food = this.foods.get(id);
               if (food != null && food.effect() != null) {
                  this.scheduler.playerLater(player, () -> this.apply(player, food.effect()), 1L);
               }
            }
         }
      }
   }

   private boolean allowed(Player player) {
      return this.running && this.plugin.isEnabled() && player.isOnline() && this.worlds.allows(player.getWorld().getName()) && this.settings.allowsWorld(player.getWorld().getName());
   }

   private void apply(Player player, FarmingFoodCatalog.Effect bonus) {
      if (this.allowed(player)) {
         PersistentDataContainer data = player.getPersistentDataContainer();
         Long until = (Long)data.get(this.cooldown, PersistentDataType.LONG);
         long now = System.currentTimeMillis();
         if (until == null || until <= now) {
            PotionEffectType type = PotionEffectType.getByKey(NamespacedKey.minecraft(bonus.type()));
            if (type != null && !player.hasPotionEffect(type)) {
               if (player.addPotionEffect(new PotionEffect(type, bonus.durationTicks(), bonus.amplifier(), false, true, true))) {
                  data.set(this.cooldown, PersistentDataType.LONG, now + (long)this.foods.bonusCooldownTicks() * 50L);
               }

            }
         }
      }
   }
}
