package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import kinkin.aeternum.farming.adapter.LandAccessAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.Event.Result;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

final class FarmingHarvestListener implements Listener {
   private final FarmingYield yields;
   private final Plugin plugin;
   private final FarmingSettings settings;
   private final FarmingChunkStore store;
   private final FarmingItemRegistry items;
   private final LangAdapter lang;

   FarmingHarvestListener(FarmingYield yields, Plugin plugin, FarmingSettings settings, FarmingChunkStore store, FarmingItemRegistry items, LangAdapter lang) {
      this.yields = yields;
      this.plugin = plugin;
      this.settings = settings;
      this.store = store;
      this.items = items;
      this.lang = lang;
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void harvest(PlayerInteractEvent event) {
      LangAdapter.withViewer(event.getPlayer(), () -> this.harvest0(event));
    }

    private void harvest0(PlayerInteractEvent event) {
      if (!event.isCancelled() && event.useInteractedBlock() != Result.DENY && event.getHand() != null && event.getAction() == Action.RIGHT_CLICK_BLOCK) {
         Block block = event.getClickedBlock();
         ItemStack held = event.getItem();
         if (block != null && (held == null || held.getType() != Material.BONE_MEAL)) {
            try {
               FarmingChunkData data = this.store.find(block.getChunk());
               if (data != null) {
                  boolean emptyHand = held == null || held.getType().isAir();
                  if (emptyHand) {
                     block = FarmingInteraction.target(block, data, this.settings);
                  }

                  FarmingChunkData.Position pos = FarmingInteraction.position(block);
                  FarmingChunkData.Plant plant = data.get(pos);
                  FarmingSettings.Plant species = plant == null ? null : (FarmingSettings.Plant)this.settings.plants().get(plant.species());
                  if (plant != null && plant.natural() && block.getType() == Material.SWEET_BERRY_BUSH) {
                     event.setCancelled(true);
                  }

                  if (event.getHand() == EquipmentSlot.HAND) {
                     if (species != null && species.enabled() && species.reusable() && species.kind() != FarmingSettings.Kind.TREE_FRUIT) {
                        boolean vine = species.kind() == FarmingSettings.Kind.VINE;
                        if (!vine || FarmingWildCrop.valid(block, species)) {
                           boolean early = species.early(plant.stage());
                           if (!early || emptyHand) {
                              if (emptyHand && !early && plant.stage() < species.stages()) {
                                 FarmingInteraction.feedback(event.getPlayer(), this.lang, "growing", plant.stage(), species.stages());
                              } else {
                                 if (early || plant.stage() == species.stages()) {
                                    BlockData var12 = block.getBlockData();
                                    if (var12 instanceof Ageable) {
                                       Ageable age = (Ageable)var12;
                                       if (!LandAccessAdapter.of(this.plugin).allows(block, event.getPlayer(), LandAccessAdapter.Change.BREAK)) {
                                          event.setCancelled(true);
                                          return;
                                       }

                                       FarmingHarvestPolicy.Result result = FarmingHarvestPolicy.harvest(this.yields.resolve(block, species, plant.stage()), plant.stage());
                                       List<ItemStack> drops = new ArrayList();

                                       for(Map.Entry entry : result.drops().entrySet()) {
                                          int remaining = (Integer)entry.getValue();

                                          int amount;
                                          for(int maximum = this.items.maximumStack((String)entry.getKey()); remaining > 0; remaining -= amount) {
                                             amount = Math.min(maximum, remaining);
                                             drops.add(this.items.create((String)entry.getKey(), amount));
                                          }
                                       }

                                       if (!FarmingPlantLifecycle.commit(data, pos, plant, result)) {
                                          return;
                                       }

                                       try {
                                          this.store.dirty(block.getChunk());
                                          this.store.flush(block.getChunk());
                                       } catch (RuntimeException | IOException error) {
                                          data.put(pos, plant);
                                          throw error;
                                       }

                                       age.setAge(Math.min(age.getMaximumAge(), this.store.carrierAge(block, result.nextStage() * age.getMaximumAge() / species.stages())));
                                       block.setBlockData(age, false);
                                       event.setCancelled(true);
                                       Location location = block.getLocation().add((double)0.5F, (double)0.25F, (double)0.5F);

                                       for(ItemStack drop : drops) {
                                          block.getWorld().dropItemNaturally(location, drop);
                                       }

                                       return;
                                    }
                                 }

                              }
                           }
                        }
                     }
                  }
               }
            } catch (IllegalArgumentException | IOException error) {
               this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(((Exception)error).getMessage()))));
            }
         }
      }
   }
}
