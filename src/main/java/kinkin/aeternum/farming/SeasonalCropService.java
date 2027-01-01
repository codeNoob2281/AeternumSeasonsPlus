package kinkin.aeternum.farming;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadLocalRandom;
import kinkin.aeternum.AeternumSeasonsPlugin;
import kinkin.aeternum.calendar.LunarPhase;
import kinkin.aeternum.calendar.LunarSnapshot;
import kinkin.aeternum.calendar.Season;
import kinkin.aeternum.farming.adapter.BiomeAdapter;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.CompostAdapter;
import kinkin.aeternum.farming.adapter.LandAccessAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import kinkin.aeternum.util.PlatformScheduler.TaskHandle;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Farmland;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * 原版作物季节规则服务：接管原版作物的生长、骨粉催熟、放置、破坏与检查，
 * 依据 {@link CropSettings} 中的 {@link CropRule} 以及温室、月光、降雨、害虫、露水与堆肥规则
 * 决定是否允许生长或催熟。
 *
 * <p>服务在内存中维护已登记作物位置集合 {@link #tracked}，并通过轮转队列 {@link #rotation}
 * 在每个调度周期按 {@code syntheticBudget} 预算处理若干个位置：对低光温室/地下作物做补充生长，
 * 同时应用露水与堆肥加成。环境识别委托 {@link GreenhouseDetector}，生长判定委托
 * {@link CropGrowthPolicy}，骨粉催生植被委托 {@link SeasonalFloraService}。</p>
 *
 * <p>监听器在 {@link #start()} 中连同 {@link CropLoreListener} 一起注册，{@link #stop()} 注销并清空
 * 全部运行时状态；所有访问方块的状态修改都通过 {@link SchedulerAdapter#region} 回到对应区域线程执行。</p>
 */
public final class SeasonalCropService implements Listener {
    private final Plugin plugin;
    private final SchedulerAdapter scheduler;
    private final PluginSettingsAdapter pluginSettings;
    private final CalendarAdapter calendar;
    private final CropSettings settings;
    private final LangAdapter lang;
    private final CompostAdapter compost;
    private final GreenhouseDetector detector;
    private final CropGrowthPolicy policy;
    private final CropLoreListener loreListener;
    private final SeasonalFloraService flora;
    private final Set<CropPosition> tracked = ConcurrentHashMap.newKeySet();
    /** 轮转队列：tracked 中位置的待处理顺序，pulse 每次从队首取预算个位置并在处理后重新入队。 */
    private final Queue<CropPosition> rotation = new ConcurrentLinkedQueue<>();
    /** 世界 → 最近一次夜晚的日期与是否整夜无雨，用于清晨露水判定。 */
    private final Map<UUID, Night> nights = new ConcurrentHashMap<>();
    /** 每个作物位置最近一次触发露水判定的游戏日，保证同一清晨每个位置只判定一次。 */
    private final Map<CropPosition, Long> lastDewDay = new ConcurrentHashMap<>();
    private TaskHandle pulse;

    public SeasonalCropService(Plugin plugin, SchedulerAdapter scheduler, PluginSettingsAdapter pluginSettings, CalendarAdapter calendar, CropSettings settings, SeasonalBoneMealSettings floraSettings, BiomeAdapter biomes, LangAdapter lang, CompostAdapter compost) {
        this.plugin = plugin;
        this.scheduler = scheduler;
        this.pluginSettings = pluginSettings;
        this.calendar = calendar;
        this.settings = settings;
        this.lang = lang;
        this.compost = compost;
        this.detector = new GreenhouseDetector(settings, scheduler);
        this.policy = new CropGrowthPolicy(settings);
        this.loreListener = new CropLoreListener(plugin, pluginSettings, scheduler, new CropLoreService(plugin, settings, lang));
        this.flora = new SeasonalFloraService(plugin, scheduler, pluginSettings, calendar, biomes, floraSettings);
    }

    public CropSettings settings() {
        return this.settings;
    }

    public boolean enabled() {
        return this.settings.enabled();
    }

    /** 仅在 {@code seasonal_crops.enabled} 为 true 时注册监听器、启动催生植被服务并开启周期轮转。 */
    public void start() {
        if (!this.settings.enabled()) {
            return;
        }

        this.plugin.getServer().getPluginManager().registerEvents(this, this.plugin);
        this.plugin.getServer().getPluginManager().registerEvents(this.loreListener, this.plugin);
        this.flora.start();
        this.pulse = this.scheduler.repeatGlobal(this::pulse, this.settings.syntheticIntervalTicks(), this.settings.syntheticIntervalTicks());
    }

    public void stop() {
        if (this.pulse != null) {
            this.pulse.cancel();
        }

        this.pulse = null;
        HandlerList.unregisterAll(this);
        HandlerList.unregisterAll(this.loreListener);
        this.flora.stop();
        this.tracked.clear();
        this.rotation.clear();
        this.nights.clear();
        this.lastDewDay.clear();
    }

    /**
     * 原版作物自然生长时（最高优先级、忽略已取消事件）应用季节规则。
     * 自定义植物不接管；否则优先按旧方块类型找作物规则（没有则按新状态类型），
     * 在世界与日历可用时登记位置并求决策：取消生长，或按决策追加额外生长阶段。
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    public void onGrow(BlockGrowEvent event) {
        if (this.isCustomPlant(event.getBlock())) {
            return;
        }

        CropRule rule = this.rule(event.getBlock(), event.getNewState().getType());
        if (rule == null || !this.allowed(event.getBlock())) {
            return;
        }

        this.track(event.getBlock());
        CropGrowthPolicy.Decision decision = this.decision(event.getBlock(), rule);
        if (decision.cancel()) {
            event.setCancelled(true);
        } else if (decision.extraAges() > 0) {
            this.growExtra(event.getBlock(), decision.extraAges());
        }
    }

    /**
     * 作物蔓延/结果时（最高优先级、忽略已取消事件）按来源方块的规则求决策：
     * 不允许则取消事件；允许则登记来源位置，并在新方块所在区域线程登记目标位置。
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    public void onSpread(BlockSpreadEvent event) {
        CropRule rule = this.settings.crops().get(event.getSource().getType());
        if (rule == null || !this.allowed(event.getSource())) {
            return;
        }

        CropGrowthPolicy.Decision decision = this.decision(event.getSource(), rule);
        if (decision.cancel()) {
            event.setCancelled(true);
            return;
        }

        this.track(event.getSource());
        this.scheduler.region(event.getBlock().getWorld(), event.getBlock().getX() >> 4, event.getBlock().getZ() >> 4, () -> this.track(event.getBlock()));
    }

    /**
     * 结构生长（树苗长成等）时（最高优先级、忽略已取消事件）处理带有作物规则的非自定义方块：
     * 骨粉催熟只判定 {@link CropGrowthPolicy#boneMealAllowed}，自然生长则要求策略评估不取消；
     * 两者都消耗一次随机数。不允许时取消事件，允许时登记该方块。
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    public void onStructureGrow(StructureGrowEvent event) {
        if (this.isCustomPlant(event.getLocation().getBlock())) {
            return;
        }

        Block block = event.getLocation().getBlock();
        CropRule rule = this.settings.crops().get(block.getType());
        if (rule == null || !this.allowed(block)) {
            return;
        }

        CropGrowthPolicy.Context context = this.context(block, rule);
        boolean allowed = event.isFromBonemeal() ? this.policy.boneMealAllowed(rule, context, ThreadLocalRandom.current().nextDouble()) : !this.policy.evaluate(rule, context, ThreadLocalRandom.current().nextDouble()).cancel();
        if (!allowed) {
            event.setCancelled(true);
        } else {
            this.track(block);
        }
    }

    /**
     * 骨粉催熟时（最高优先级、忽略已取消事件）校验季节规则；本服务自己合成的催熟事件
     * （{@link FarmingFertilizerListener#isSynthetic()}）与自定义植物不处理。
     * 允许时登记位置，不允许时取消事件。
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    public void onFertilize(BlockFertilizeEvent event) {
        if (FarmingFertilizerListener.isSynthetic() || this.isCustomPlant(event.getBlock())) {
            return;
        }

        Block block = event.getBlock();
        CropRule rule = this.settings.crops().get(block.getType());
        if (rule == null || !this.allowed(block)) {
            return;
        }

        this.track(block);
        if (!this.policy.boneMealAllowed(rule, this.context(block, rule), ThreadLocalRandom.current().nextDouble())) {
            event.setCancelled(true);
        }
    }

    /** 玩家放置方块后（MONITOR）若落点是受管作物类型且世界与日历可用，则登记该位置。 */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onPlace(BlockPlaceEvent event) {
        if (!this.settings.crops().containsKey(event.getBlockPlaced().getType()) || !this.allowed(event.getBlockPlaced())) {
            return;
        }

        this.track(event.getBlockPlaced());
    }

    /** 实体把方块变为受管作物时（MONITOR），在目标方块所在区域线程登记该位置。 */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onEntityChange(EntityChangeBlockEvent event) {
        if (this.settings.crops().containsKey(event.getTo()) && this.allowed(event.getBlock())) {
            this.scheduler.region(event.getBlock().getWorld(), event.getBlock().getX() >> 4, event.getBlock().getZ() >> 4, () -> this.track(event.getBlock()));
        }
    }

    /**
     * 玩家破坏方块后（MONITOR）取消登记；若方块正常掉落且不是自定义植物，
     * 对已成熟（age 达到最大值）的 {@link Ageable} 作物在满月夜按概率追加一份用玩家主手工具计算的掉落物。
     * 额外掉落通过区域调度在方块所在区域投放；未满月或概率未命中时不做任何事。
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        CropRule rule = this.settings.crops().get(block.getType());
        if (rule == null || !this.allowed(block)) {
            return;
        }

        this.untrack(block);
        if (!event.isDropItems() || this.isCustomPlant(block)) {
            return;
        }

        BlockData blockData = block.getBlockData();
        if (!(blockData instanceof Ageable age)) {
            return;
        }
        if (age.getAge() < age.getMaximumAge()) {
            return;
        }

        if (this.calendar.lunar(block.getWorld()).map(LunarSnapshot::phase).orElse(null) == LunarPhase.FULL_MOON && !(ThreadLocalRandom.current().nextDouble() >= this.settings.moon().fullDoubleYieldChance())) {
            Collection<ItemStack> extra = List.copyOf(block.getDrops(event.getPlayer().getInventory().getItemInMainHand(), event.getPlayer()));
            Location location = block.getLocation().add(0.5, 0.25, 0.5);
            this.scheduler.region(block.getWorld(), block.getX() >> 4, block.getZ() >> 4, () -> extra.forEach((item) -> block.getWorld().dropItemNaturally(location, item)));
        }
    }

    /**
     * 手持调试物品右键受管作物时（忽略已取消事件）在动作栏显示该作物当前受温室保护与否，
     * 并附上当前季节名。仅在温室调试开关开启、世界与日历可用时生效。
     */
    @EventHandler(ignoreCancelled = true)
    public void onInspect(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }

        Block block = event.getClickedBlock();
        if (block == null || !this.settings.greenhouse().debug() || !this.allowed(block) || event.getItem() == null || event.getItem().getType() != this.settings.greenhouse().debugItem() || !this.settings.crops().containsKey(block.getType())) {
            return;
        }

        this.track(block);
        boolean protectedCrop = this.detector.isGreenhouse(block);
        String message = this.lang.text(event.getPlayer(), protectedCrop ? "crop.status.protected" : "crop.status.unprotected", Map.of("season", this.lang.text(event.getPlayer(), "season." + this.calendar.snapshot(block.getWorld()).orElseThrow().season().name())));
        event.getPlayer().spigot().sendMessage(ChatMessageType.ACTION_BAR, TextComponent.fromLegacyText(message));
    }

    /**
     * 求一次生长决策：露天且处于害虫季节、非害虫庇护所时先消耗一次随机数判定害虫是否阻止生长，
     * 命中且开启粒子时播放愤怒村民粒子并直接返回取消决策；否则交给 {@link CropGrowthPolicy} 再消耗一次随机数评估。
     */
    private CropGrowthPolicy.Decision decision(Block block, CropRule rule) {
        CropGrowthPolicy.Context context = this.context(block, rule);
        if (context.environment() == CropEnvironment.OUTDOOR && this.settings.pests().enabled() && this.settings.pests().seasons().contains(context.season()) && !context.pestRefuge() && ThreadLocalRandom.current().nextDouble() < this.settings.pests().growthBlockChance()) {
            if (this.settings.pests().particles() && this.settings.pests().particleCount() > 0) {
                block.getWorld().spawnParticle(Particle.ANGRY_VILLAGER, block.getLocation().add(0.5, 0.4, 0.5), this.settings.pests().particleCount(), 0.25, 0.15, 0.25, 0.0);
            }

            return new CropGrowthPolicy.Decision(true, 0);
        }

        return this.policy.evaluate(rule, context, ThreadLocalRandom.current().nextDouble());
    }

    /**
     * 组装生长策略上下文：季节取自日历（缺失时抛出，调用方需先经 {@link #allowed} 检查），
     * 夜间为 13000–23000 tick，降雨仅限能看到天空的露天作物，害虫庇护所涵盖害虫禁用、
     * 非露天、非害虫季节或附近有庇护植物等情况。月相缺失时为 null。
     */
    private CropGrowthPolicy.Context context(Block block, CropRule rule) {
        Season season = this.calendar.snapshot(block.getWorld()).orElseThrow().season();
        CropEnvironment environment = this.detector.environment(block);
        long time = block.getWorld().getTime();
        boolean night = time >= 13000L && time <= 23000L;
        boolean raining = environment == CropEnvironment.OUTDOOR && block.getWorld().hasStorm() && this.detector.seesSky(block);
        boolean refuge = !this.settings.pests().enabled() || environment != CropEnvironment.OUTDOOR || !this.settings.pests().seasons().contains(season) || this.detector.hasPestRefuge(block);
        return new CropGrowthPolicy.Context(environment, season, rule.allowedSeasons().contains(season), block.getLightLevel(), raining, night, this.calendar.lunar(block.getWorld()).map(LunarSnapshot::phase).orElse(null), refuge);
    }

    /**
     * 在方块所在区域线程为作物追加 {@code ages} 个生长阶段（不超过最大年龄）。
     * 自定义植物或领地不允许生长时跳过；只有 {@link Ageable} 方块会更新并重新登记。
     */
    private void growExtra(Block block, int ages) {
        World world = block.getWorld();
        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();
        this.scheduler.region(world, x >> 4, z >> 4, () -> {
            Block current = world.getBlockAt(x, y, z);
            if (this.isCustomPlant(current) || !LandAccessAdapter.of(this.plugin).allows(current, LandAccessAdapter.Change.GROW)) {
                return;
            }

            BlockData blockData = current.getBlockData();
            if (blockData instanceof Ageable age) {
                age.setAge(Math.min(age.getMaximumAge(), age.getAge() + ages));
                current.setBlockData(age, true);
                this.track(current);
            }
        });
    }

    /**
     * 周期轮转：每周期最多处理 {@code syntheticBudget} 个位置，队列为空即提前结束。
     * 世界不存在或被世界开关禁用时直接移出登记；否则回到该位置的区域线程调用 {@link #process}。
     */
    private void pulse() {
        for (int index = 0; index < this.settings.syntheticBudget(); index++) {
            CropPosition position = this.rotation.poll();
            if (position == null) {
                return;
            }

            World world = this.plugin.getServer().getWorld(position.world());
            if (world != null && this.pluginSettings.allows(world.getName())) {
                this.scheduler.region(world, position.chunkX(), position.chunkZ(), () -> this.process(position, world));
            } else {
                this.tracked.remove(position);
            }
        }
    }

    /**
     * 处理单个已登记位置：已不在登记集合或区块未加载时只移出登记集合；
     * 方块变为自定义植物或不再匹配作物规则时移出登记并清理露水记录；
     * 否则更新夜间天气、尝试露水，并在低光（&lt; 9）的温室/地下环境中对未成熟 {@link Ageable}
     * 作物消耗一次随机数评估策略，允许且领地放行时增加 1 个阶段加策略与堆肥的额外阶段。
     * 最后若位置仍在登记集合中则重新入队，供下一周期继续处理。
     */
    private void process(CropPosition position, World world) {
        if (!this.tracked.contains(position) || !world.isChunkLoaded(position.chunkX(), position.chunkZ())) {
            this.tracked.remove(position);
            return;
        }

        Block block = world.getBlockAt(position.x(), position.y(), position.z());
        if (this.isCustomPlant(block)) {
            this.tracked.remove(position);
            this.lastDewDay.remove(position);
            return;
        }

        CropRule rule = this.settings.crops().get(block.getType());
        if (rule == null) {
            this.tracked.remove(position);
            this.lastDewDay.remove(position);
            return;
        }

        this.updateNight(world);
        this.applyDew(position, block);
        CropEnvironment environment = this.detector.environment(block);
        if (block.getLightLevel() < 9 && (environment == CropEnvironment.GREENHOUSE || environment == CropEnvironment.UNDERGROUND)) {
            BlockData blockData = block.getBlockData();
            if (blockData instanceof Ageable age && age.getAge() < age.getMaximumAge()) {
                CropGrowthPolicy.Decision decision = this.policy.evaluate(rule, this.context(block, rule), ThreadLocalRandom.current().nextDouble());
                if (!decision.cancel() && LandAccessAdapter.of(this.plugin).allows(block, LandAccessAdapter.Change.GROW)) {
                    age.setAge(Math.min(age.getMaximumAge(), age.getAge() + 1 + decision.extraAges() + this.compost.extraAges(block)));
                    block.setBlockData(age, true);
                }
            }
        }

        if (this.tracked.contains(position)) {
            this.rotation.offer(position);
        }
    }

    /**
     * 在夜间（13000–23000 tick）记录世界当天是否整夜无雨：同一天的多次更新会与之前的状态累积，
     * 换日后重新开始记录。用于次日清晨的露水判定。
     */
    private void updateNight(World world) {
        long time = world.getTime();
        long day = Math.floorDiv(world.getFullTime(), 24000L);
        if (time >= 13000L && time <= 23000L) {
            this.nights.compute(world.getUID(), (id, old) -> old != null && old.day() == day ? new Night(day, old.clear() && !world.hasStorm()) : new Night(day, !world.hasStorm()));
        }
    }

    /**
     * 清晨露水：仅在露水开启、世界时间小于 1000 tick、作物位于露天时判定。
     * 要求世界昨夜（游戏日减一）晴朗且该位置今天尚未判定过；先记录已判定日期再消耗一次随机数，
     * 命中概率且下方为耕地、领地允许生长时把耕地湿度补满。
     */
    private void applyDew(CropPosition position, Block crop) {
        if (!this.settings.dew().enabled() || crop.getWorld().getTime() >= 1000L || this.detector.environment(crop) != CropEnvironment.OUTDOOR) {
            return;
        }

        long day = Math.floorDiv(crop.getWorld().getFullTime(), 24000L);
        Night night = this.nights.get(crop.getWorld().getUID());
        if (night == null || night.day() != day - 1L || !night.clear() || Objects.equals(this.lastDewDay.get(position), day)) {
            return;
        }

        this.lastDewDay.put(position, day);
        if (ThreadLocalRandom.current().nextDouble() >= this.settings.dew().chance()) {
            return;
        }

        Block soil = crop.getRelative(0, -1, 0);
        BlockData blockData = soil.getBlockData();
        if (!(blockData instanceof Farmland farmland)) {
            return;
        }

        if (LandAccessAdapter.of(this.plugin).allows(soil, LandAccessAdapter.Change.GROW)) {
            farmland.setMoisture(farmland.getMaximumMoisture());
            soil.setBlockData(farmland, true);
        }
    }

    /** 优先使用旧方块的作物规则，没有时再按新状态方块类型查找。 */
    private CropRule rule(Block oldBlock, Material newType) {
        CropRule rule = this.settings.crops().get(oldBlock.getType());
        return rule == null ? this.settings.crops().get(newType) : rule;
    }

    /** 世界未被禁用且日历能提供当前快照时才允许接管该位置的作物。 */
    private boolean allowed(Block block) {
        return this.pluginSettings.allows(block.getWorld().getName()) && this.calendar.snapshot(block.getWorld()).isPresent();
    }

    /** 主插件为 {@link AeternumSeasonsPlugin} 且农业模块已装配时，判断方块是否属于自定义植物。 */
    private boolean isCustomPlant(Block block) {
        if (this.plugin instanceof AeternumSeasonsPlugin seasons) {
            return seasons.farming() != null && seasons.farming().owns(block);
        }
        return false;
    }

    private void track(Block block) {
        CropPosition position = CropPosition.of(block);
        if (this.tracked.add(position)) {
            this.rotation.offer(position);
        }
    }

    private void untrack(Block block) {
        this.tracked.remove(CropPosition.of(block));
    }

    /** 某个世界某一天夜晚的天气记录；{@code clear} 为 true 表示该夜到目前一直无雨。 */
    private record Night(long day, boolean clear) {
    }
}
