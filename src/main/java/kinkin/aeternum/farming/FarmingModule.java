package kinkin.aeternum.farming;

import java.io.File;
import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import kinkin.aeternum.calendar.Season;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.CompostAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import kinkin.aeternum.farming.adapter.BiomeAdapter;
import kinkin.aeternum.farming.guide.GuideMenuListener;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * 农业模块的装配入口与对外门面。
 *
 * <p>构造器按固定顺序加载配置与物品/食物/配方目录，创建并接线成长、树果、树苗、自然生成、
 * 收获、破坏、催熟等服务和监听器；{@link #start()} / {@link #stop()} 负责监听器注册与后台
 * 服务启停，同时对外暴露物品标识、统计、生成、阶段设置等供命令与其他模块调用的 API。
 * 构造期的服务创建顺序、回调绑定以及启停/注册顺序都影响副作用，不能随意调整。</p>
 */
public final class FarmingModule implements Listener {
    private final PluginSettingsAdapter worlds;
    private final CalendarAdapter calendar;
    private final Plugin plugin;
    private final LangAdapter lang;
    private final FarmingSettings settings;
    private final FarmingGuide guide;
    private final FarmingChunkStore store;
    private final FarmingBreakListener breaks;
    private final FarmingPlantListener plants;
    private final FarmingGrowthService growth;
    private final FarmingHarvestListener harvest;
    private final FarmingFertilizerListener fertilizer;
    private final FarmingWorldMutationListener mutations;
    private final FarmingItemRegistry items;
    private final FarmingStageService stages;
    private final FarmingNaturalService natural;
    private final FarmingFoodService food;
    private final FarmingRecipeService recipes;
    private final FarmingTreeFruitService trees;
    private final FarmingSaplings saplings;
    private final GuideMenuListener guideMenu;
    private boolean running;

    /**
     * 加载农业配置与各类目录并装配服务。
     *
     * <p>创建顺序与相互接线（成长/树果/树苗/自然服务之间的回调、存储与展示同步等）均有依赖：
     * 后续服务依赖前面已初始化的状态，回调在构造期即绑定到对应实例，不能延迟或重排。</p>
     */
    public FarmingModule(Plugin plugin, LangAdapter lang, File file, PluginSettingsAdapter worlds, CalendarAdapter calendar, SchedulerAdapter scheduler, CropSettings cropSettings, BiomeAdapter biomes, CompostAdapter compost) throws Exception {
        this.worlds = worlds;
        this.calendar = calendar;
        this.plugin = plugin;
        this.lang = lang;
        this.guideMenu = new GuideMenuListener(plugin);
        this.settings = FarmingSettings.load(file);
        Map<String, FarmingItemRegistry.Definition> definitions = FarmingItemRegistry.load(file);
        FarmingFoodCatalog foodDefinitions = FarmingFoodCatalog.load(file);
        Map<String, FarmingRecipeCatalog.Recipe> recipeDefinitions = FarmingRecipeCatalog.load(file, definitions);
        // 产物对应的作物已被禁用的配方不再对外提供。
        Map<String, FarmingRecipeCatalog.Recipe> availableRecipes = new LinkedHashMap<>(recipeDefinitions);
        availableRecipes.values().removeIf(recipe -> this.settings.plants().values().stream()
                .anyMatch(plant -> !plant.enabled() && plant.seed().equals(recipe.result())));
        this.settings.validateItems(definitions);

        for (FarmingItemRegistry.Definition item : definitions.values()) {
            if (!lang.has(item.nameKey())) {
                throw new IllegalArgumentException("error.language:" + item.nameKey());
            }
        }

        this.store = new FarmingChunkStore(plugin);
        this.stages = new FarmingStageService(plugin, lang, this.settings, this.store);
        this.items = new FarmingItemRegistry(plugin, lang, definitions, foodDefinitions);
        this.items.models(this.settings.visuals().models());
        this.guide = new FarmingGuide(lang, this.settings, this.items, foodDefinitions, availableRecipes);
        this.food = new FarmingFoodService(plugin, scheduler, this.settings, worlds, this.items, foodDefinitions);
        this.recipes = new FarmingRecipeService(plugin, lang, this.items, availableRecipes, new CropLoreService(plugin, cropSettings, lang));
        this.guide.bind(this.recipes, cropSettings.greenhouse().enabled());
        this.growth = new FarmingGrowthService(plugin, scheduler, this.settings, worlds, calendar, this.store, cropSettings, lang, compost);
        FarmingYield yields = new FarmingYield(calendar, this.growth.greenhouse());
        this.breaks = new FarmingBreakListener(yields, plugin, this.settings, this.store, this.items, lang);
        this.mutations = new FarmingWorldMutationListener(plugin, this.store, lang, this.settings);
        this.harvest = new FarmingHarvestListener(yields, plugin, this.settings, this.store, this.items, lang);
        this.trees = new FarmingTreeFruitService(yields, plugin, scheduler, this.settings, worlds, calendar, this.store, biomes, this.items, lang, this.growth::track);
        this.saplings = new FarmingSaplings(plugin, scheduler, this.settings, worlds, calendar, this.store, this.growth.greenhouse(), this.growth::track, lang);
        this.trees.saplings(this.saplings);
        this.store.displays(this.trees.displays);
        this.store.onVisualChange(this.trees.displays::sync);
        this.stages.trees(this.trees);
        this.growth.trees(this.trees);
        this.natural = new FarmingNaturalService(plugin, scheduler, this.settings, worlds, calendar, this.store, biomes, lang, this.growth::track);
        this.natural.trees(this.trees);
        this.fertilizer = new FarmingFertilizerListener(plugin, this.settings, worlds, calendar, this.store, this.growth.greenhouse(), lang, this.trees);
        this.plants = new FarmingPlantListener(plugin, this.settings, worlds, calendar, this.store, this.items, lang, this.growth::track);
    }

    /** 村庄与地牢的战利品表生成时，按配置的种子池随机追加种子；玩家开箱时按玩家语言本地化。 */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onLoot(LootGenerateEvent event) {
        if (!this.running || event.isPlugin() || this.settings.loot.isEmpty()) {
            return;
        }
        NamespacedKey key = event.getLootTable().getKey();
        if (!key.getNamespace().equals("minecraft")) {
            return;
        }
        String source;
        if (key.getKey().startsWith("chests/village/village_")) {
            source = "village";
        } else if (key.getKey().equals("chests/simple_dungeon")) {
            source = "dungeon";
        } else {
            return;
        }

        FarmingSettings.SeedPool pool = this.settings.loot.get(source);
        World world = event.getWorld();
        if (pool == null || !this.settings.allowsWorld(world.getName()) || !this.worlds.allows(world.getName())
                || this.calendar.snapshot(world).isEmpty() || event.getLoot().size() >= 27) {
            return;
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        FarmingSettings.Plant plant = pool.roll(random);
        if (plant == null) {
            return;
        }
        int amount = Math.min(this.items.maximumStack(plant.seed()), random.nextInt(pool.min(), pool.max() + 1));
        if (event.getEntity() instanceof Player viewer) {
            LangAdapter.withViewer(viewer, () -> event.getLoot().add(this.items.create(plant.seed(), amount)));
        } else {
            event.getLoot().add(this.items.create(plant.seed(), amount));
        }
    }

    public void openGuide(Player player, Runnable home) {
        if (this.running) {
            this.guide.open(player, home);
        } else {
            home.run();
        }
    }

    public boolean enabled() {
        return this.settings.enabled();
    }

    /** 对外暴露的农业物品标识集合；始终包含 {@code vanilla:apple}。返回类型保持原始 Set 以兼容调用方。 */
    public Set itemIds() {
        HashSet<String> ids = new HashSet<>(this.items.ids());
        ids.add("vanilla:apple");
        return Set.copyOf(ids);
    }

    /** 配置中全部作物物种 id；返回类型保持原始 Set 以兼容调用方。 */
    public Set speciesIds() {
        return this.settings.plants().keySet();
    }

    /** 返回某物种允许生长的季节集合；未知物种返回空集合。 */
    public Set<Season> speciesSeasons(String id) {
        FarmingSettings.Plant species = this.settings.plants().get(id);
        return species == null ? Set.of() : species.seasons();
    }

    /** 返回某物种的最终阶段序号（成熟阶段）；未知物种返回 -1。 */
    public int speciesStages(String id) {
        FarmingSettings.Plant species = this.settings.plants().get(id);
        return species == null ? -1 : species.stages();
    }

    public String stats() {
        return this.lang.text("farming.command.stats", Map.of("plants", this.growth.size(), "chunks", this.store.loadedChunks(), "displays", this.trees.displays.count(), "micros", this.growth.meanMicros()));
    }

    public List<String> info(String id) {
        FarmingSettings.Plant species = this.settings.plants().get(id);
        return species == null ? List.of(this.lang.text("farming.command.unknown_species")) : this.guide.plantLore(species);
    }

    /** 为指定区块生成自然作物，并返回本次新增的植株数量。 */
    public String generate(Chunk chunk) {
        try {
            FarmingChunkData before = this.store.find(chunk);
            int beforeCount = before == null ? 0 : before.plants().size();
            this.natural.populate(chunk);
            FarmingChunkData after = this.store.find(chunk);
            return this.lang.text("farming.command.generated", Map.of("count", (after == null ? 0 : after.plants().size()) - beforeCount));
        } catch (IOException ignored) {
            return this.lang.text("farming.command.storage_error");
        }
    }

    /**
     * 在玩家指向方块的上方（藤蔓为下方）生成指定作物。
     *
     * <p>模拟一次 {@link BlockPlaceEvent}，让放置监听器正常登记植株；事件被取消或植株未登记时
     * 返回 false，并在 finally 中按需恢复原方块状态。</p>
     */
    public boolean spawn(Player player, String id) {
        FarmingSettings.Plant species = this.settings.plants().get(id);
        if (species == null || !species.enabled() || !this.running) {
            return false;
        }
        Block support = player.getTargetBlockExact(5);
        if (support == null || !FarmingWorldMutationListener.owned(support)) {
            return false;
        }
        Block target = support.getRelative(species.kind() == FarmingSettings.Kind.VINE ? BlockFace.DOWN : BlockFace.UP);
        if (!target.getType().isAir() || this.owns(target) || !FarmingPlantListener.supports(target, species)) {
            return false;
        }

        ItemStack seed = this.createItem(species.seed(), 1);
        Material type = switch (species.kind()) {
            case TREE_FRUIT -> seed.getType();
            case VINE -> Material.CAVE_VINES;
            default -> species.seed().equals("onion") ? Material.POTATOES : Material.WHEAT;
        };
        BlockState prior = target.getState();
        target.setType(type, false);

        boolean placed;
        try {
            BlockPlaceEvent event = new BlockPlaceEvent(target, prior, support, seed, player, true, EquipmentSlot.HAND);
            this.plugin.getServer().getPluginManager().callEvent(event);
            placed = !event.isCancelled() && event.canBuild() && this.owns(target);
        } finally {
            if (!this.owns(target) && target.getType() == type) {
                prior.update(true, false);
            }
        }
        return placed;
    }

    public ItemStack createItem(String id, int amount) {
        return this.items.create(id, amount);
    }

    public int itemStackLimit(String id) {
        return this.items.maximumStack(id);
    }

    /** 判断方块是否为农业模块拥有的植株位置；存储读取异常时保守视为拥有。 */
    public boolean owns(Block block) {
        if (!this.settings.enabled()) {
            return false;
        }
        if (!FarmingWorldMutationListener.owned(block)) {
            return true;
        }
        try {
            int y = block.getY();
            if (y < -2048 || y > 2047) {
                return false;
            }
            FarmingChunkData data = this.store.find(block.getChunk());
            return data != null && data.get(new FarmingChunkData.Position(block.getX() & 15, y, block.getZ() & 15)) != null;
        } catch (RuntimeException | IOException error) {
            this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
            return true;
        }
    }

    public StageResult setStage(Block block, int requestedStage) {
        return this.stages.set(block, requestedStage);
    }

    /**
     * 把旧版耕地作物（tomato/onion）按新物种阶段导入本模块的区块存储。
     *
     * <p>旧版载体方块（tomato 为 BEETROOTS、onion 为 WHEAT）会替换为上游对应的载体
     * （WHEAT / POTATOES），并按 {@code stage} 同步 Ageable 年龄；成功后把该植株加入成长调度。
     * 仅用于一次性迁移器，不对外日常调用。</p>
     *
     * @return 写入并 flush 成功且 {@link #owns(Block)} 为 true 时返回 true
     */
    public boolean importLegacyPlant(Block block, String speciesId, int stage) {
        if (!this.settings.enabled()) {
            return false;
        }
        FarmingSettings.Plant species = this.settings.plants().get(speciesId);
        if (species == null || species.kind() != FarmingSettings.Kind.FARMLAND || stage < 0 || stage > species.stages()) {
            return false;
        }
        BlockData previousState = block.getBlockData();
        try {
            FarmingChunkData data = this.store.load(block.getChunk());
            FarmingChunkData.Position position = new FarmingChunkData.Position(block.getX() & 15, block.getY(), block.getZ() & 15);
            FarmingChunkData.Plant previousPlant = data.get(position);
            data.put(position, new FarmingChunkData.Plant(speciesId, stage, 0L, false, false));
            try {
                this.store.dirty(block.getChunk());
                this.store.flush(block.getChunk());
            } catch (IOException ioError) {
                if (previousPlant == null) {
                    data.remove(position);
                } else {
                    data.put(position, previousPlant);
                }
                this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(ioError.getMessage()))));
                return false;
            }
            if (!this.owns(block)) {
                return false;
            }
            block.setType(FarmingPlantListener.carrierFor(species.seed()), false);
            BlockData state = block.getBlockData();
            if (!(state instanceof Ageable ageable)) {
                block.setBlockData(previousState, false);
                return false;
            }
            ageable.setAge(stage * ageable.getMaximumAge() / species.stages());
            block.setBlockData(ageable, false);
            this.growth.track(block);
            return true;
        } catch (RuntimeException | IOException error) {
            block.setBlockData(previousState, false);
            this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
            return false;
        }
    }

    /** 启用模块：注册全部监听器并启动后台服务；监听器注册顺序保持现状。 */
    public void start() {
        if (this.settings.enabled() && !this.running) {
            this.running = true;
            this.plugin.getServer().getPluginManager().registerEvents(this, this.plugin);
            this.plugin.getServer().getPluginManager().registerEvents(this.breaks, this.plugin);
            this.plugin.getServer().getPluginManager().registerEvents(this.mutations, this.plugin);
            this.plugin.getServer().getPluginManager().registerEvents(this.plants, this.plugin);
            this.plugin.getServer().getPluginManager().registerEvents(this.harvest, this.plugin);
            this.plugin.getServer().getPluginManager().registerEvents(this.fertilizer, this.plugin);
            this.plugin.getServer().getPluginManager().registerEvents(this.food, this.plugin);
            this.plugin.getServer().getPluginManager().registerEvents(this.trees, this.plugin);
            this.plugin.getServer().getPluginManager().registerEvents(this.saplings, this.plugin);
            this.plugin.getServer().getPluginManager().registerEvents(this.guideMenu, this.plugin);
            this.food.start();
            this.recipes.start();
            this.growth.start();
            this.trees.start();
            this.natural.start();
        }
    }

    /** 停用模块：先停止后台服务，再按固定顺序注销监听器。 */
    public void stop() {
        if (this.running) {
            this.running = false;
            this.recipes.stop();
            this.food.stop();
            this.natural.stop();
            this.saplings.stop();
            HandlerList.unregisterAll(this.saplings);
            this.trees.stop();
            this.growth.stop();
            HandlerList.unregisterAll(this.breaks);
            HandlerList.unregisterAll(this.mutations);
            HandlerList.unregisterAll(this.plants);
            HandlerList.unregisterAll(this.harvest);
            HandlerList.unregisterAll(this.fertilizer);
            HandlerList.unregisterAll(this.food);
            HandlerList.unregisterAll(this.trees);
            HandlerList.unregisterAll(this.guideMenu);
            HandlerList.unregisterAll(this);
        }
    }

    /** 区块卸载时依次清理树果展示、成长追踪与区块存储；存储异常只记录告警。 */
    @EventHandler
    public void onUnload(ChunkUnloadEvent event) {
        this.trees.unload(event.getChunk());
        this.growth.unload(event.getChunk());
        try {
            this.store.unload(event.getChunk());
        } catch (IOException error) {
            this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
        }
    }

    /** 区块加载时恢复成长与树果状态，并把自然作物生成加入队列。 */
    @EventHandler
    public void onLoad(ChunkLoadEvent event) {
        this.growth.load(event.getChunk());
        this.trees.load(event.getChunk());
        this.natural.enqueue(event.getChunk());
    }

    /** {@link FarmingStageService#set} 的结果码，供命令层区分失败原因。 */
    public enum StageResult {
        UPDATED,
        NOT_FOUND,
        INVALID_STAGE,
        INVALID_BLOCK,
        STORAGE_ERROR
    }
}
