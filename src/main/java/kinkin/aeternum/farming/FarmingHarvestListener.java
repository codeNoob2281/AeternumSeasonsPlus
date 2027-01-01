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
import org.bukkit.event.Event.Result;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * 玩家右键收获作物的事件监听器。
 *
 * <p>空手右键时通过 {@link FarmingInteraction} 定位实际作物，按 {@link FarmingHarvestPolicy}
 * 结算可重复收获的作物：校验领地权限、提交数据变更并刷盘、同步载体的 {@link Ageable} 年龄，
 * 最后取消原版交互并掉落产物。手持骨粉时交给 {@link FarmingFertilizerListener} 处理。</p>
 */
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

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void harvest(PlayerInteractEvent event) {
        LangAdapter.withViewer(event.getPlayer(), () -> this.harvest0(event));
    }

    private void harvest0(PlayerInteractEvent event) {
        if (event.isCancelled() || event.useInteractedBlock() == Result.DENY || event.getHand() == null
                || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Block block = event.getClickedBlock();
        ItemStack held = event.getItem();
        if (block == null || (held != null && held.getType() == Material.BONE_MEAL)) {
            return;
        }
        try {
            FarmingChunkData data = this.store.find(block.getChunk());
            if (data == null) {
                return;
            }
            boolean emptyHand = held == null || held.getType().isAir();
            if (emptyHand) {
                // 空手点击支撑方块时，定位到其上的实际作物。
                block = FarmingInteraction.target(block, data, this.settings);
            }
            FarmingChunkData.Position pos = FarmingInteraction.position(block);
            FarmingChunkData.Plant plant = data.get(pos);
            FarmingSettings.Plant species = plant == null ? null : this.settings.plants().get(plant.species());
            if (plant != null && plant.natural() && block.getType() == Material.SWEET_BERRY_BUSH) {
                event.setCancelled(true);
            }

            if (event.getHand() != EquipmentSlot.HAND) {
                return;
            }
            if (species == null || !species.enabled() || !species.reusable()
                    || species.kind() == FarmingSettings.Kind.TREE_FRUIT) {
                return;
            }
            boolean vine = species.kind() == FarmingSettings.Kind.VINE;
            if (vine && !FarmingWildCrop.valid(block, species)) {
                return;
            }
            boolean early = species.early(plant.stage());
            if (early && !emptyHand) {
                return;
            }
            if (!early && emptyHand && plant.stage() < species.stages()) {
                FarmingInteraction.feedback(event.getPlayer(), this.lang, "growing", plant.stage(), species.stages());
                return;
            }
            if (!early && plant.stage() != species.stages()) {
                return;
            }
            if (!(block.getBlockData() instanceof Ageable age)) {
                return;
            }
            if (!LandAccessAdapter.of(this.plugin).allows(block, event.getPlayer(), LandAccessAdapter.Change.BREAK)) {
                event.setCancelled(true);
                return;
            }

            FarmingHarvestPolicy.Result result = FarmingHarvestPolicy.harvest(this.yields.resolve(block, species, plant.stage()), plant.stage());
            List<ItemStack> drops = new ArrayList<>();
            for (Map.Entry<String, Integer> entry : result.drops().entrySet()) {
                int remaining = entry.getValue();
                // 每个掉落条目只查询一次最大堆叠数，再拆分成多个物品堆。
                int maximum = this.items.maximumStack(entry.getKey());
                while (remaining > 0) {
                    int amount = Math.min(maximum, remaining);
                    drops.add(this.items.create(entry.getKey(), amount));
                    remaining -= amount;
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
            Location location = block.getLocation().add(0.5, 0.25, 0.5);
            for (ItemStack drop : drops) {
                block.getWorld().dropItemNaturally(location, drop);
            }
        } catch (IllegalArgumentException | IOException error) {
            this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
        }
    }
}
