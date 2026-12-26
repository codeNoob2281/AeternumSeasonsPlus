package kinkin.aeternum.farming;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import kinkin.aeternum.calendar.Season;
import kinkin.aeternum.farming.adapter.BiomeAdapter;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.LandAccessAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import org.bukkit.Effect;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.Bisected.Half;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * 季节性骨粉植被服务。
 *
 * <p>监听玩家对可生成地面使用骨粉的事件：取消原版交互，并按
 * {@link SeasonalBoneMealSettings} 的调色板在当前季节周围随机播撒植被（含仙人掌与
 * 双格植物）。随机位置按区块分组后通过 {@link SchedulerAdapter#region} 调度放置；
 * 放置前校验世界开关、日历快照、领地权限、方块可放置性与随机概率。</p>
 */
final class SeasonalFloraService implements Listener {
    private final Plugin plugin;
    private final SchedulerAdapter scheduler;
    private final PluginSettingsAdapter pluginSettings;
    private final CalendarAdapter calendar;
    private final BiomeAdapter biomes;
    private final SeasonalBoneMealSettings settings;

    SeasonalFloraService(Plugin plugin, SchedulerAdapter scheduler, PluginSettingsAdapter pluginSettings, CalendarAdapter calendar, BiomeAdapter biomes, SeasonalBoneMealSettings settings) {
        this.plugin = plugin;
        this.scheduler = scheduler;
        this.pluginSettings = pluginSettings;
        this.calendar = calendar;
        this.biomes = biomes;
        this.settings = settings;
    }

    void start() {
        if (this.settings.enabled()) {
            this.plugin.getServer().getPluginManager().registerEvents(this, this.plugin);
        }
    }

    void stop() {
        HandlerList.unregisterAll(this);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBoneMeal(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() == null) {
            return;
        }

        ItemStack item = event.getItem();
        Block clicked = event.getClickedBlock();
        if (item == null || item.getType() != Material.BONE_MEAL || clicked == null || !this.allowed(clicked)) {
            return;
        }

        String originalBiome = this.biomes.originalBiomeKey(clicked);
        SeasonalBoneMealSettings.Palette palette = this.settings.palette(originalBiome, clicked.getType());
        if (palette == null) {
            return;
        }

        event.setCancelled(true);
        this.consume(event.getPlayer(), event.getHand(), item);
        if (this.settings.particleCount() > 0) {
            clicked.getWorld().playEffect(clicked.getLocation().add(0.5, 1.0, 0.5), Effect.BONE_MEAL_USE, this.settings.particleCount());
        }

        Season season = this.calendar.snapshot(clicked.getWorld()).orElseThrow().season();
        ThreadLocalRandom random = ThreadLocalRandom.current();
        Set<Long> positions = new LinkedHashSet<>();

        // 先按随机偏移收集去重后的平面坐标，再按区块分组调度放置，保证同一区块内的写入在同一区域线程执行。
        for (int attempt = 0; attempt < this.settings.attempts(); attempt++) {
            int x = clicked.getX() + random.nextInt(-this.settings.radius(), this.settings.radius() + 1);
            int z = clicked.getZ() + random.nextInt(-this.settings.radius(), this.settings.radius() + 1);
            positions.add(((long) x << 32) ^ ((long) z & 4294967295L));
        }

        Map<Long, List<Long>> regions = new LinkedHashMap<>();
        for (long packed : positions) {
            int x = (int) (packed >> 32);
            int z = (int) packed;
            long chunk = ((long) (x >> 4) << 32) ^ ((long) (z >> 4) & 4294967295L);
            regions.computeIfAbsent(chunk, ignored -> new ArrayList<>()).add(packed);
        }

        for (Map.Entry<Long, List<Long>> entry : regions.entrySet()) {
            long packedChunk = entry.getKey();
            int chunkX = (int) (packedChunk >> 32);
            int chunkZ = (int) packedChunk;
            this.scheduler.region(clicked.getWorld(), chunkX, chunkZ, () -> {
                for (long packed : entry.getValue()) {
                    this.place(clicked.getWorld(), (int) (packed >> 32), clicked.getY(), (int) packed, season);
                }
            });
        }
    }

    private void place(World world, int x, int centerY, int z, Season season) {
        if (!this.pluginSettings.allows(world.getName()) || this.calendar.snapshot(world).isEmpty()) {
            return;
        }

        ThreadLocalRandom random = ThreadLocalRandom.current();
        if (random.nextDouble() > this.settings.placementChance()) {
            return;
        }

        Block ground = this.ground(world, x, centerY, z);
        if (ground == null) {
            return;
        }

        SeasonalBoneMealSettings.Palette palette = this.settings.palette(this.biomes.originalBiomeKey(ground), ground.getType());
        if (palette == null) {
            return;
        }

        Block target = ground.getRelative(BlockFace.UP);
        if (target.getType() != Material.AIR) {
            return;
        }

        Material normalGrass = this.settings.normalGrass();
        Material material;
        if (ground.getType() == Material.GRASS_BLOCK && normalGrass != null && random.nextDouble() < this.settings.normalGrassChance()) {
            material = normalGrass;
        } else if (palette.cactusChance() > 0.0 && random.nextDouble() < palette.cactusChance() && palette.ground().contains(ground.getType()) && this.canPlaceCactus(target)) {
            material = Material.CACTUS;
        } else {
            List<Material> plants = palette.plants().getOrDefault(season, List.of());
            if (plants.isEmpty()) {
                return;
            }

            material = plants.get(random.nextInt(plants.size()));
        }

        BlockData data = material.createBlockData();
        if (!target.canPlace(data) || !LandAccessAdapter.of(this.plugin).allows(target, LandAccessAdapter.Change.PLACE)) {
            return;
        }

        if (data instanceof Bisected bisected) {
            Block upper = target.getRelative(BlockFace.UP);
            if (upper.getType() != Material.AIR || !LandAccessAdapter.of(this.plugin).allows(upper, LandAccessAdapter.Change.PLACE)) {
                return;
            }

            Bisected lower = (Bisected) bisected.clone();
            lower.setHalf(Half.BOTTOM);
            Bisected top = (Bisected) bisected.clone();
            top.setHalf(Half.TOP);
            target.setBlockData(lower, false);
            upper.setBlockData(top, false);
        } else {
            target.setBlockData(data, false);
        }
    }

    /**
     * 从中心高度上方两格向下扫描到下方两格（受世界高度限制），返回第一块可承载植被的地面。
     */
    private Block ground(World world, int x, int centerY, int z) {
        for (int y = Math.min(world.getMaxHeight() - 2, centerY + 2); y >= Math.max(world.getMinHeight(), centerY - 2); y--) {
            Block block = world.getBlockAt(x, y, z);
            if (this.settings.supportsGround(block.getType())) {
                return block;
            }
        }

        return null;
    }

    private boolean canPlaceCactus(Block target) {
        return target.getRelative(BlockFace.NORTH).isPassable() && target.getRelative(BlockFace.SOUTH).isPassable() && target.getRelative(BlockFace.EAST).isPassable() && target.getRelative(BlockFace.WEST).isPassable();
    }

    private boolean allowed(Block block) {
        return this.settings.enabled() && this.pluginSettings.allows(block.getWorld().getName()) && this.calendar.snapshot(block.getWorld()).isPresent();
    }

    private void consume(Player player, EquipmentSlot hand, ItemStack shown) {
        if (player.getGameMode() != GameMode.CREATIVE) {
            ItemStack held = hand == EquipmentSlot.HAND ? player.getInventory().getItemInMainHand() : player.getInventory().getItemInOffHand();
            // 对应手当前物品已不是骨粉时，退回使用事件中的物品快照，避免漏扣。
            if (held.getType() != Material.BONE_MEAL) {
                held = shown;
            }

            held.setAmount(Math.max(0, held.getAmount() - 1));
        }
    }
}
