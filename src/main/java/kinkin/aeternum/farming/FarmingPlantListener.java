package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.Map;
import java.util.function.Consumer;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.plugin.Plugin;

/**
 * 作物放置与生长保护监听器。
 *
 * <p>玩家放置种子时在 HIGHEST 阶段校验作物是否允许在当前世界、季节、土壤与载体中种植，
 * 通过后加载区块数据，并在 MONITOR 阶段登记新植株、交由 {@code track} 回调跟踪成长。
 * 同时拦截插件自有植株的原版生长、施肥与洞穴藤蔓蔓延，避免绕过 {@link FarmingGrowthService}。</p>
 */
final class FarmingPlantListener implements Listener {
    private final Plugin plugin;
    private final FarmingSettings settings;
    private final PluginSettingsAdapter worlds;
    private final CalendarAdapter calendar;
    private final FarmingChunkStore store;
    private final FarmingItemRegistry items;
    private final LangAdapter lang;
    private final Consumer<Block> track;

    FarmingPlantListener(Plugin plugin, FarmingSettings settings, PluginSettingsAdapter worlds, CalendarAdapter calendar, FarmingChunkStore store, FarmingItemRegistry items, LangAdapter lang) {
        this(plugin, settings, worlds, calendar, store, items, lang, block -> {});
    }

    FarmingPlantListener(Plugin plugin, FarmingSettings settings, PluginSettingsAdapter worlds, CalendarAdapter calendar, FarmingChunkStore store, FarmingItemRegistry items, LangAdapter lang, Consumer<Block> track) {
        this.plugin = plugin;
        this.settings = settings;
        this.worlds = worlds;
        this.calendar = calendar;
        this.store = store;
        this.items = items;
        this.lang = lang;
        this.track = track;
    }

    /** 从手持物品的持久化标识反查匹配的作物配置；要求物品仍是该作物的种子。 */
    private FarmingSettings.Plant species(BlockPlaceEvent event) {
        String id = this.items.identity(event.getItemInHand()).orElse(null);
        return id == null ? null : this.settings.plants().values().stream()
                .filter(p -> p.seed().equals(id) && this.items.matches(event.getItemInHand(), id))
                .findFirst().orElse(null);
    }

    /**
     * 放置前校验：条件不满足时取消事件；条件满足时加载区块，若该位置已有植株也取消。
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void prepare(BlockPlaceEvent event) {
        LangAdapter.withViewer(event.getPlayer(), () -> this.prepare0(event));
    }

    private void prepare0(BlockPlaceEvent event) {
        if (event.isCancelled() || !event.canBuild()) {
            return;
        }
        String id = this.items.identity(event.getItemInHand()).orElse(null);
        if (id == null) {
            return;
        }
        FarmingSettings.Plant species = this.species(event);
        Block block = event.getBlockPlaced();
        if (species == null || !species.enabled()
                || !this.settings.allowsWorld(block.getWorld().getName())
                || !this.worlds.allows(block.getWorld().getName())
                || this.calendar.snapshot(block.getWorld()).isEmpty()
                || !supports(block, species)
                || !isCarrier(block.getType(), species.seed())
                || (species.kind() == FarmingSettings.Kind.WET_FARMLAND && !hasWaterInChunk(block))) {
            event.setCancelled(true);
            return;
        }
        try {
            FarmingChunkData data = this.store.load(block.getChunk());
            if (data.get(position(block)) != null) {
                event.setCancelled(true);
            }
        } catch (IllegalArgumentException | IOException error) {
            event.setCancelled(true);
            this.warn(error);
        }
    }

    /**
     * 放置完成后登记新植株并跟踪其成长；位置已有记录时直接忽略。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void commit(BlockPlaceEvent event) {
        LangAdapter.withViewer(event.getPlayer(), () -> this.commit0(event));
    }

    private void commit0(BlockPlaceEvent event) {
        if (event.isCancelled() || !event.canBuild()) {
            return;
        }
        FarmingSettings.Plant species = this.species(event);
        if (species == null) {
            return;
        }
        Block block = event.getBlockPlaced();
        try {
            FarmingChunkData data = this.store.load(block.getChunk());
            FarmingChunkData.Position pos = position(block);
            if (data.get(pos) != null) {
                return;
            }

            data.put(pos, new FarmingChunkData.Plant(species.id(), 0, 0L, false, species.kind() == FarmingSettings.Kind.TREE_FRUIT));
            this.store.dirty(block.getChunk());
            this.store.flush(block.getChunk());
            this.track.accept(block);
        } catch (IllegalArgumentException | IOException error) {
            this.warn(error);
        }
    }

    /** 插件管理的非树苗植株不允许原版生长，统一由成长服务推进。 */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void preventVanillaGrowth(BlockGrowEvent event) {
        if (this.owns(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    /** 拦截原版施肥事件，但放行本模块自己合成的催熟事件。 */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void preventVanillaFertilizing(BlockFertilizeEvent event) {
        if (!FarmingFertilizerListener.isSynthetic() && this.owns(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    /** 阻止插件管理的洞穴藤蔓通过原版蔓延扩散。 */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void spread(BlockSpreadEvent event) {
        if (event.getSource().getType() == Material.CAVE_VINES && this.owns(event.getSource())) {
            event.setCancelled(true);
        }
    }

    /** 判断方块是否对应插件拥有的非树苗植株；读取失败时保守视为拥有。 */
    private boolean owns(Block block) {
        try {
            FarmingChunkData data = this.store.find(block.getChunk());
            FarmingChunkData.Plant plant = data == null ? null : data.get(position(block));
            return plant != null && !plant.sapling();
        } catch (IllegalArgumentException | IOException error) {
            this.warn(error);
            return true;
        }
    }

    /** 按作物类型检查下方土壤（果树/农田）或上方棚架（藤蔓）是否满足要求。 */
    static boolean supports(Block block, FarmingSettings.Plant species) {
        Material soil = block.getRelative(BlockFace.DOWN).getType();
        return switch (species.kind()) {
            case TREE_FRUIT -> FarmingWildCrop.soil(soil) || soil == Material.ROOTED_DIRT || soil == Material.MYCELIUM;
            case FARMLAND, WET_FARMLAND -> soil == Material.FARMLAND;
            case VINE -> FarmingWildCrop.trellis(block.getRelative(BlockFace.UP).getType());
            default -> throw new MatchException(null, null);
        };
    }

    /** 种子标识到原版承载方块材质的映射。 */
    static boolean isCarrier(Material material, String seed) {
        return material == carrierFor(seed);
    }

    /** 种子标识到原版承载方块材质的映射。 */
    static Material carrierFor(String seed) {
        return switch (seed) {
            case "apple_sapling" -> Material.OAK_SAPLING;
            case "banana_sapling" -> Material.JUNGLE_SAPLING;
            case "grape_cutting" -> Material.CAVE_VINES;
            case "onion" -> Material.POTATOES;
            default -> Material.WHEAT;
        };
    }

    /**
     * 在当前方块周围 9×9 的水平范围内（且不超出所在区块）查找同一层下方的水方块，
     * 用于湿地作物的种植校验。
     */
    static boolean hasWaterInChunk(Block block) {
        int baseX = block.getChunk().getX() << 4;
        int baseZ = block.getChunk().getZ() << 4;

        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                int x = block.getX() + dx;
                int z = block.getZ() + dz;
                if (x >= baseX && x < baseX + 16 && z >= baseZ && z < baseZ + 16
                        && block.getWorld().getBlockAt(x, block.getY() - 1, z).getType() == Material.WATER) {
                    return true;
                }
            }
        }

        return false;
    }

    private static FarmingChunkData.Position position(Block block) {
        return new FarmingChunkData.Position(block.getX() & 15, block.getY(), block.getZ() & 15);
    }

    private void warn(Exception error) {
        this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
    }
}
