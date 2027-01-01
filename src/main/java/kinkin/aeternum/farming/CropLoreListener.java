package kinkin.aeternum.farming;

import java.util.List;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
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
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * 作物季节 lore 的事件入口：在物品生成、拾取、合成、战利品生成、玩家加入以及村民/区块加载时，
 * 调用 {@link CropLoreService} 为作物种子补充或剥离季节提示，并让农民村民库存里的种子保持无 lore 的规范形态。
 *
 * <p>所有回调先用 {@link PluginSettingsAdapter} 按世界过滤；涉及玩家可见文本时通过
 * {@link LangAdapter#withViewer} 绑定查看者语言，村民物品的规范化则交给 {@link VillagerCropInventory}。</p>
 */
final class CropLoreListener implements Listener {
    private final PluginSettingsAdapter pluginSettings;
    private final SchedulerAdapter scheduler;
    private final CropLoreService lore;

    CropLoreListener(Plugin plugin, PluginSettingsAdapter pluginSettings, SchedulerAdapter scheduler, CropLoreService lore) {
        this.pluginSettings = pluginSettings;
        this.scheduler = scheduler;
        this.lore = lore;
    }

    @EventHandler(
            ignoreCancelled = true,
            priority = EventPriority.LOWEST
    )
    public void onItemSpawn(ItemSpawnEvent event) {
        if (!this.pluginSettings.allows(event.getLocation().getWorld().getName())) {
            return;
        }

        ItemStack stack = event.getEntity().getItemStack();
        if (this.lore.stripOwnedLore(stack)) {
            event.getEntity().setItemStack(stack);
        }
    }

    @EventHandler(
            ignoreCancelled = true,
            priority = EventPriority.HIGHEST
    )
    public void onPickup(EntityPickupItemEvent event) {
        if (!this.pluginSettings.allows(event.getEntity().getWorld().getName())) {
            return;
        }

        ItemStack stack = event.getItem().getItemStack();
        if (event.getEntity() instanceof Player viewer) {
            LangAdapter.withViewer(viewer, () -> {
                if (this.lore.apply(stack)) {
                    event.getItem().setItemStack(stack);
                }
            });
        } else if (event.getEntity() instanceof Villager villager && villager.getProfession() == Profession.FARMER) {
            if (this.lore.stripOwnedLore(stack)) {
                event.getItem().setItemStack(stack);
            }
            this.normalize(villager);
        }
    }

    @EventHandler(
            ignoreCancelled = true
    )
    public void onCraft(CraftItemEvent event) {
        HumanEntity who = event.getWhoClicked();
        if (who instanceof Player player && this.pluginSettings.allows(player.getWorld().getName())) {
            LangAdapter.withViewer(player, () -> this.lore.apply(event.getCurrentItem()));
        }
    }

    @EventHandler(
            ignoreCancelled = true
    )
    public void onLoot(LootGenerateEvent event) {
        if (!this.pluginSettings.allows(event.getWorld().getName())) {
            return;
        }

        List<ItemStack> loot = event.getLoot();
        if (event.getEntity() instanceof Player viewer) {
            LangAdapter.withViewer(viewer, () -> loot.forEach(this.lore::apply));
        } else {
            loot.forEach(this.lore::apply);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (!this.pluginSettings.allows(event.getPlayer().getWorld().getName())) {
            return;
        }

        LangAdapter.withViewer(event.getPlayer(), () -> {
            for (ItemStack stack : event.getPlayer().getInventory().getContents()) {
                this.lore.apply(stack);
            }
        });
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (!this.pluginSettings.allows(event.getWorld().getName())) {
            return;
        }

        event.getEntities().stream()
                .filter(Villager.class::isInstance)
                .map(Villager.class::cast)
                .forEach(this::normalize);
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!this.pluginSettings.allows(event.getWorld().getName())) {
            return;
        }

        for (Entity entity : event.getChunk().getEntities()) {
            if (entity instanceof Villager villager) {
                this.normalize(villager);
            }
        }
    }

    private void normalize(Villager villager) {
        if (villager.getProfession() != Profession.FARMER) {
            return;
        }

        this.scheduler.entity(villager, () -> {
            if (villager.isValid() && villager.getProfession() == Profession.FARMER) {
                VillagerCropInventory.normalize(villager.getInventory(), this.lore::withoutOwnedLore);
            }
        }, () -> {
        });
    }
}
