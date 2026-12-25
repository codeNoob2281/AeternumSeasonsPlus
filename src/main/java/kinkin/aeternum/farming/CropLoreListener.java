package kinkin.aeternum.farming;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Villager.Profession;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

final class CropLoreListener implements Listener {
   private final Plugin plugin;
   private final PluginSettingsAdapter pluginSettings;
   private final SchedulerAdapter scheduler;
   private final CropLoreService lore;

   CropLoreListener(Plugin plugin, PluginSettingsAdapter pluginSettings, SchedulerAdapter scheduler, CropLoreService lore) {
      this.plugin = plugin;
      this.pluginSettings = pluginSettings;
      this.scheduler = scheduler;
      this.lore = lore;
   }

   @EventHandler(
      ignoreCancelled = true,
      priority = EventPriority.LOWEST
   )
   public void onItemSpawn(ItemSpawnEvent event) {
      if (this.pluginSettings.allows(event.getLocation().getWorld().getName())) {
         ItemStack stack = event.getEntity().getItemStack();
         if (this.lore.stripOwnedLore(stack)) {
            event.getEntity().setItemStack(stack);
         }

      }
   }

   @EventHandler(
      ignoreCancelled = true,
      priority = EventPriority.HIGHEST
   )
   public void onPickup(EntityPickupItemEvent event) {
      if (this.pluginSettings.allows(event.getEntity().getWorld().getName())) {
         ItemStack stack = event.getItem().getItemStack();
         if (event.getEntity() instanceof Player viewer) {
            LangAdapter.withViewer(viewer, () -> {
               if (this.lore.apply(stack)) {
                  event.getItem().setItemStack(stack);
               }
            });
         } else {
            LivingEntity var4 = event.getEntity();
            if (var4 instanceof Villager) {
               Villager villager = (Villager)var4;
               if (villager.getProfession() == Profession.FARMER) {
                  if (this.lore.stripOwnedLore(stack)) {
                     event.getItem().setItemStack(stack);
                  }

                  this.normalize(villager);
               }
            }
         }

      }
   }

   @EventHandler(
      ignoreCancelled = true
   )
   public void onCraft(CraftItemEvent event) {
      HumanEntity var3 = event.getWhoClicked();
      if (var3 instanceof Player player) {
         if (this.pluginSettings.allows(player.getWorld().getName())) {
            LangAdapter.withViewer(player, () -> this.lore.apply(event.getCurrentItem()));
            return;
         }
      }

   }

   @EventHandler(
      ignoreCancelled = true
   )
   public void onLoot(LootGenerateEvent event) {
      if (this.pluginSettings.allows(event.getWorld().getName())) {
         List<ItemStack> var10000 = event.getLoot();
         CropLoreService var10001 = this.lore;
         Objects.requireNonNull(var10001);
         if (event.getEntity() instanceof Player viewer) {
            LangAdapter.withViewer(viewer, () -> var10000.forEach(var10001::apply));
         } else {
            var10000.forEach(var10001::apply);
         }
      }
   }

   @EventHandler
   public void onJoin(PlayerJoinEvent event) {
      if (this.pluginSettings.allows(event.getPlayer().getWorld().getName())) {
         LangAdapter.withViewer(event.getPlayer(), () -> {
            for(ItemStack stack : event.getPlayer().getInventory().getContents()) {
               this.lore.apply(stack);
            }
         });

      }
   }

   @EventHandler
   public void onEntitiesLoad(EntitiesLoadEvent event) {
      if (this.pluginSettings.allows(event.getWorld().getName())) {
         Stream<Entity> var10000 = event.getEntities().stream();
         Objects.requireNonNull(Villager.class);
         var10000 = var10000.filter(Villager.class::isInstance);
         Objects.requireNonNull(Villager.class);
         var10000.map(Villager.class::cast).forEach(this::normalize);
      }
   }

   @EventHandler
   public void onChunkLoad(ChunkLoadEvent event) {
      if (this.pluginSettings.allows(event.getWorld().getName())) {
         for(Entity entity : event.getChunk().getEntities()) {
            if (entity instanceof Villager) {
               Villager villager = (Villager)entity;
               this.normalize(villager);
            }
         }

      }
   }

   private void normalize(Villager villager) {
      if (villager.getProfession() == Profession.FARMER) {
         this.scheduler.entity(villager, () -> {
            if (villager.isValid() && villager.getProfession() == Profession.FARMER) {
               Inventory var10000 = villager.getInventory();
               CropLoreService var10001 = this.lore;
               Objects.requireNonNull(var10001);
               VillagerCropInventory.normalize(var10000, var10001::forVillager);
            }

         }, () -> {
         });
      }
   }
}
