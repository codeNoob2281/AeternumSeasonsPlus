package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.CalendarSnapshot;
import kinkin.aeternum.farming.adapter.LandAccessAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Ageable;
import org.bukkit.entity.Player;
import org.bukkit.event.Event.Result;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * 骨粉催熟监听器。
 *
 * <p>拦截原版骨粉对插件作物的处理，按季节、光照、水源与当前阶段自行计算下一阶段：
 * 条件不满足时给出对应提示；满足时发出带 {@link #SYNTHETIC} 线程标记的合成
 * {@link BlockFertilizeEvent}，让其他插件仍可观察或取消这次催熟，随后写回数据、
 * 同步载体年龄、扣除骨粉并刷新果树展示。</p>
 */
final class FarmingFertilizerListener implements Listener {
    /** 当前线程是否正在派发本模块合成的催熟事件，供 {@link FarmingPlantListener} 放行。 */
    private static final ThreadLocal<Boolean> SYNTHETIC = ThreadLocal.withInitial(() -> false);
    private final Plugin plugin;
    private final FarmingSettings settings;
    private final PluginSettingsAdapter worlds;
    private final CalendarAdapter calendar;
    private final FarmingChunkStore store;
    private final GreenhouseDetector greenhouse;
    private final LangAdapter lang;
    private final FarmingTreeFruitService trees;

    static boolean isSynthetic() {
        return SYNTHETIC.get();
    }

    FarmingFertilizerListener(Plugin plugin, FarmingSettings settings, PluginSettingsAdapter worlds, CalendarAdapter calendar, FarmingChunkStore store, GreenhouseDetector greenhouse, LangAdapter lang, FarmingTreeFruitService trees) {
        this.trees = trees;
        this.plugin = plugin;
        this.settings = settings;
        this.worlds = worlds;
        this.calendar = calendar;
        this.store = store;
        this.greenhouse = greenhouse;
        this.lang = lang;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void fertilize(PlayerInteractEvent event) {
        LangAdapter.withViewer(event.getPlayer(), () -> this.fertilize0(event));
    }

    private void fertilize0(PlayerInteractEvent event) {
        if (event.isCancelled() || event.useInteractedBlock() == Result.DENY || event.useItemInHand() == Result.DENY
                || event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() == null
                || event.getClickedBlock() == null) {
            return;
        }
        ItemStack used = event.getItem();
        if (used == null || used.getType() != Material.BONE_MEAL || used.getAmount() < 1) {
            return;
        }
        Block clicked = event.getClickedBlock();
        try {
            FarmingChunkData data = this.store.find(clicked.getChunk());
            if (data == null) {
                return;
            }
            Block block = FarmingInteraction.target(clicked, data, this.settings);
            FarmingChunkData.Position pos = FarmingInteraction.position(block);
            FarmingChunkData.Plant plant = data.get(pos);
            if (plant == null) {
                return;
            }
            FarmingSettings.Plant species = this.settings.plants().get(plant.species());
            if (!LandAccessAdapter.of(this.plugin).allows(block, event.getPlayer(), LandAccessAdapter.Change.PLACE)
                    || !LandAccessAdapter.of(this.plugin).allows(block, event.getPlayer(), LandAccessAdapter.Change.GROW)) {
                event.setCancelled(true);
                return;
            }

            CalendarSnapshot date = this.calendar.snapshot(block.getWorld()).orElse(null);
            // 原版骨粉一律取消；树苗、未启用、非当季（且不在温室）等情况下仍由本监听器自行处理或给出提示。
            if (!plant.sapling() || species == null || !species.enabled() || date == null
                    || !this.worlds.allows(block.getWorld().getName())
                    || !this.settings.allowsWorld(block.getWorld().getName())
                    || (!species.seasons().contains(date.season()) && !this.greenhouse.isGreenhouse(block))) {
                event.setCancelled(true);
                if (species == null || !species.enabled() || date == null || plant.sapling()
                        || !this.worlds.allows(block.getWorld().getName())
                        || !this.settings.allowsWorld(block.getWorld().getName())) {
                    return;
                }
                this.applyBoneMeal(event, clicked, block, data, pos, plant, species, date);
            }
        } catch (IllegalArgumentException | IOException error) {
            this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
        }
    }

    /**
     * 原版催熟已取消后的插件逻辑：先校验作物形态并给出成熟度、光照、水源或季节提示；
     * 只有可以推进时才会构造并派发合成催熟事件。
     */
    private void applyBoneMeal(PlayerInteractEvent event, Block clicked, Block block, FarmingChunkData data, FarmingChunkData.Position pos, FarmingChunkData.Plant plant, FarmingSettings.Plant species, CalendarSnapshot date) throws IOException {
        boolean tree = species.kind() == FarmingSettings.Kind.TREE_FRUIT;
        boolean hanging = tree || species.kind() == FarmingSettings.Kind.VINE;
        if (tree) {
            if (!FarmingTreeFruitService.valid(block, species)) {
                return;
            }
        } else if (plant.natural()) {
            if (!FarmingWildCrop.valid(block, species)) {
                return;
            }
        } else if (!FarmingPlantListener.supports(block, species)) {
            return;
        }

        Player player = event.getPlayer();
        boolean inside = this.greenhouse.isGreenhouse(block, species);
        String ripeMessage = inside ? "protected_ripe" : (species.id().equals("tomato") ? "tomato_ripe" : (hanging ? "ripe" : "full"));
        if (plant.stage() >= species.stages()) {
            FarmingInteraction.feedback(player, this.lang, ripeMessage, plant.stage(), species.stages());
            return;
        }
        if (block.getLightLevel() < species.minimumLight()) {
            FarmingInteraction.feedback(player, this.lang, "light", plant.stage(), species.stages());
            return;
        }
        if (species.kind() == FarmingSettings.Kind.WET_FARMLAND && !FarmingPlantListener.hasWaterInChunk(block)) {
            return;
        }

        int stage = plant.stage() + 1;
        if (!species.allowsStage(stage, date.season(), inside)) {
            FarmingInteraction.feedback(player, this.lang, species.early(plant.stage()) ? "early_season" : "season", plant.stage(), species.stages());
            return;
        }

        BlockState proposed = block.getState();
        int visualAge = -1;
        if (!tree) {
            if (!(block.getBlockData() instanceof Ageable age)) {
                return;
            }
            visualAge = this.store.carrierAge(block, stage * age.getMaximumAge() / species.stages());
            age.setAge(visualAge);
            proposed.setBlockData(age);
        }

        BlockFertilizeEvent fertilize = new BlockFertilizeEvent(clicked, player, new ArrayList<>(List.of(proposed)));
        try {
            SYNTHETIC.set(true);
            this.plugin.getServer().getPluginManager().callEvent(fertilize);
        } finally {
            SYNTHETIC.remove();
        }

        if (fertilize.isCancelled() || !fertilize.getBlocks().contains(proposed) || data.get(pos) != plant) {
            return;
        }
        if (tree) {
            if (proposed.getType() != Material.AIR || !FarmingTreeFruitService.valid(block, species)) {
                return;
            }
        } else {
            if (!(proposed.getBlockData() instanceof Ageable age) || age.getAge() != visualAge) {
                return;
            }
        }

        ItemStack hand = event.getHand() == EquipmentSlot.HAND ? player.getInventory().getItemInMainHand() : player.getInventory().getItemInOffHand();
        if (hand.getType() != Material.BONE_MEAL || hand.getAmount() < 1) {
            return;
        }
        data.put(pos, new FarmingChunkData.Plant(plant.species(), stage, 0L, plant.natural()));
        try {
            this.store.dirty(block.getChunk());
            this.store.flush(block.getChunk());
        } catch (RuntimeException | IOException error) {
            data.put(pos, plant);
            throw error;
        }

        if (!tree) {
            block.setBlockData(proposed.getBlockData(), false);
        }
        if (player.getGameMode() != GameMode.CREATIVE) {
            hand.setAmount(hand.getAmount() - 1);
        }
        if (tree) {
            this.trees.refresh(block, data.get(pos), species);
        }

        block.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, block.getLocation().add(0.5, 0.5, 0.5), 6, 0.2, 0.2, 0.2);
        String message = stage == species.stages() ? ripeMessage : (species.early(stage) ? "early" : "advanced");
        FarmingInteraction.feedback(player, this.lang, message, stage, species.stages());
    }
}
