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
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import kinkin.aeternum.farming.adapter.CalendarSnapshot;
import kinkin.aeternum.calendar.LunarPhase;
import kinkin.aeternum.calendar.LunarSnapshot;
import kinkin.aeternum.calendar.Season;
import kinkin.aeternum.farming.adapter.LandAccessAdapter;
import kinkin.aeternum.farming.adapter.PluginSettingsAdapter;
import kinkin.aeternum.farming.adapter.CompostAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import kinkin.aeternum.util.PlatformScheduler.TaskHandle;
import kinkin.aeternum.farming.adapter.BiomeAdapter;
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
   private final Queue<CropPosition> rotation = new ConcurrentLinkedQueue();
   private final Map<UUID, Night> nights = new ConcurrentHashMap<>();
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

   public void start() {
      if (this.settings.enabled()) {
         this.plugin.getServer().getPluginManager().registerEvents(this, this.plugin);
         this.plugin.getServer().getPluginManager().registerEvents(this.loreListener, this.plugin);
         this.flora.start();
         this.pulse = this.scheduler.repeatGlobal(this::pulse, (long)this.settings.syntheticIntervalTicks(), (long)this.settings.syntheticIntervalTicks());
      }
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

   @EventHandler(
      ignoreCancelled = true,
      priority = EventPriority.HIGHEST
   )
   public void onGrow(BlockGrowEvent event) {
      if (!this.isCustomPlant(event.getBlock())) {
         CropRule rule = this.rule(event.getBlock(), event.getNewState().getType());
         if (rule != null && this.allowed(event.getBlock())) {
            this.track(event.getBlock());
            CropGrowthPolicy.Decision decision = this.decision(event.getBlock(), rule);
            if (decision.cancel()) {
               event.setCancelled(true);
            } else {
               if (decision.extraAges() > 0) {
                  this.growExtra(event.getBlock(), decision.extraAges());
               }

            }
         }
      }
   }

   @EventHandler(
      ignoreCancelled = true,
      priority = EventPriority.HIGHEST
   )
   public void onSpread(BlockSpreadEvent event) {
      CropRule rule = (CropRule)this.settings.crops().get(event.getSource().getType());
      if (rule != null && this.allowed(event.getSource())) {
         CropGrowthPolicy.Decision decision = this.decision(event.getSource(), rule);
         if (decision.cancel()) {
            event.setCancelled(true);
         } else {
            this.track(event.getSource());
            this.scheduler.region(event.getBlock().getWorld(), event.getBlock().getX() >> 4, event.getBlock().getZ() >> 4, () -> this.track(event.getBlock()));
         }
      }
   }

   @EventHandler(
      ignoreCancelled = true,
      priority = EventPriority.HIGHEST
   )
   public void onStructureGrow(StructureGrowEvent event) {
      if (!this.isCustomPlant(event.getLocation().getBlock())) {
         Block block = event.getLocation().getBlock();
         CropRule rule = (CropRule)this.settings.crops().get(block.getType());
         if (rule != null && this.allowed(block)) {
            CropGrowthPolicy.Context context = this.context(block, rule);
            boolean allowed = event.isFromBonemeal() ? this.policy.boneMealAllowed(rule, context, ThreadLocalRandom.current().nextDouble()) : !this.policy.evaluate(rule, context, ThreadLocalRandom.current().nextDouble()).cancel();
            if (!allowed) {
               event.setCancelled(true);
            } else {
               this.track(block);
            }

         }
      }
   }

   @EventHandler(
      ignoreCancelled = true,
      priority = EventPriority.HIGHEST
   )
   public void onFertilize(BlockFertilizeEvent event) {
      if (!FarmingFertilizerListener.isSynthetic() && !this.isCustomPlant(event.getBlock())) {
         Block block = event.getBlock();
         CropRule rule = (CropRule)this.settings.crops().get(block.getType());
         if (rule != null && this.allowed(block)) {
            this.track(block);
            if (!this.policy.boneMealAllowed(rule, this.context(block, rule), ThreadLocalRandom.current().nextDouble())) {
               event.setCancelled(true);
            }

         }
      }
   }

   @EventHandler(
      ignoreCancelled = true,
      priority = EventPriority.MONITOR
   )
   public void onPlace(BlockPlaceEvent event) {
      if (this.settings.crops().containsKey(event.getBlockPlaced().getType()) && this.allowed(event.getBlockPlaced())) {
         this.track(event.getBlockPlaced());
      }

   }

   @EventHandler(
      ignoreCancelled = true,
      priority = EventPriority.MONITOR
   )
   public void onEntityChange(EntityChangeBlockEvent event) {
      if (this.settings.crops().containsKey(event.getTo()) && this.allowed(event.getBlock())) {
         this.scheduler.region(event.getBlock().getWorld(), event.getBlock().getX() >> 4, event.getBlock().getZ() >> 4, () -> this.track(event.getBlock()));
      }

   }

   @EventHandler(
      ignoreCancelled = true,
      priority = EventPriority.MONITOR
   )
   public void onBreak(BlockBreakEvent event) {
      Block block = event.getBlock();
      CropRule rule = (CropRule)this.settings.crops().get(block.getType());
      if (rule != null && this.allowed(block)) {
         this.untrack(block);
         if (event.isDropItems() && !this.isCustomPlant(block)) {
            BlockData var5 = block.getBlockData();
            if (var5 instanceof Ageable) {
               Ageable age = (Ageable)var5;
               if (age.getAge() >= age.getMaximumAge()) {
                  if (this.calendar.lunar(block.getWorld()).map(LunarSnapshot::phase).orElse(null) == LunarPhase.FULL_MOON && !(ThreadLocalRandom.current().nextDouble() >= this.settings.moon().fullDoubleYieldChance())) {
                     Collection<ItemStack> extra = List.copyOf(block.getDrops(event.getPlayer().getInventory().getItemInMainHand(), event.getPlayer()));
                     Location location = block.getLocation().add((double)0.5F, (double)0.25F, (double)0.5F);
                     this.scheduler.region(block.getWorld(), block.getX() >> 4, block.getZ() >> 4, () -> extra.forEach((item) -> block.getWorld().dropItemNaturally(location, item)));
                     return;
                  }

                  return;
               }
            }

         }
      }
   }

   @EventHandler(
      ignoreCancelled = true
   )
   public void onInspect(PlayerInteractEvent event) {
      if (event.getHand() == EquipmentSlot.HAND && event.getAction() == Action.RIGHT_CLICK_BLOCK) {
         Block block = event.getClickedBlock();
         if (block != null && this.settings.greenhouse().debug() && this.allowed(block) && event.getItem() != null && event.getItem().getType() == this.settings.greenhouse().debugItem() && this.settings.crops().containsKey(block.getType())) {
            this.track(block);
            boolean protectedCrop = this.detector.isGreenhouse(block);
            String message = this.lang.text(event.getPlayer(), protectedCrop ? "crop.status.protected" : "crop.status.unprotected", Map.of("season", this.lang.text(event.getPlayer(), "season." + this.calendar.snapshot(block.getWorld()).orElseThrow().season().name())));
            event.getPlayer().spigot().sendMessage(ChatMessageType.ACTION_BAR, TextComponent.fromLegacyText(message));
         }
      }
   }

   private CropGrowthPolicy.Decision decision(Block block, CropRule rule) {
      CropGrowthPolicy.Context context = this.context(block, rule);
      if (context.environment() == CropEnvironment.OUTDOOR && this.settings.pests().enabled() && this.settings.pests().seasons().contains(context.season()) && !context.pestRefuge() && ThreadLocalRandom.current().nextDouble() < this.settings.pests().growthBlockChance()) {
         if (this.settings.pests().particles() && this.settings.pests().particleCount() > 0) {
            block.getWorld().spawnParticle(Particle.ANGRY_VILLAGER, block.getLocation().add((double)0.5F, 0.4, (double)0.5F), this.settings.pests().particleCount(), (double)0.25F, 0.15, (double)0.25F, (double)0.0F);
         }

         return new CropGrowthPolicy.Decision(true, 0);
      } else {
         return this.policy.evaluate(rule, context, ThreadLocalRandom.current().nextDouble());
      }
   }

   private CropGrowthPolicy.Context context(Block block, CropRule rule) {
      Season season = ((CalendarSnapshot)this.calendar.snapshot(block.getWorld()).orElseThrow()).season();
      CropEnvironment environment = this.detector.environment(block);
      long time = block.getWorld().getTime();
      boolean night = time >= 13000L && time <= 23000L;
      boolean raining = environment == CropEnvironment.OUTDOOR && block.getWorld().hasStorm() && this.detector.seesSky(block);
      boolean refuge = !this.settings.pests().enabled() || environment != CropEnvironment.OUTDOOR || !this.settings.pests().seasons().contains(season) || this.detector.hasPestRefuge(block);
      return new CropGrowthPolicy.Context(environment, season, rule.allowedSeasons().contains(season), block.getLightLevel(), raining, night, (LunarPhase)this.calendar.lunar(block.getWorld()).map(LunarSnapshot::phase).orElse(null), refuge);
   }

   private void growExtra(Block block, int ages) {
      World world = block.getWorld();
      int x = block.getX();
      int y = block.getY();
      int z = block.getZ();
      this.scheduler.region(world, x >> 4, z >> 4, () -> {
         Block current = world.getBlockAt(x, y, z);
         if (!this.isCustomPlant(current) && LandAccessAdapter.of(this.plugin).allows(current, LandAccessAdapter.Change.GROW)) {
            BlockData patt0$temp = current.getBlockData();
            if (patt0$temp instanceof Ageable) {
               Ageable age = (Ageable)patt0$temp;
               age.setAge(Math.min(age.getMaximumAge(), age.getAge() + ages));
               current.setBlockData(age, true);
               this.track(current);
            }
         }
      });
   }

   private void pulse() {
      for(int index = 0; index < this.settings.syntheticBudget(); ++index) {
         CropPosition position = (CropPosition)this.rotation.poll();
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

   private void process(CropPosition position, World world) {
      if (this.tracked.contains(position) && world.isChunkLoaded(position.chunkX(), position.chunkZ())) {
         Block block = world.getBlockAt(position.x(), position.y(), position.z());
         if (this.isCustomPlant(block)) {
            this.tracked.remove(position);
            this.lastDewDay.remove(position);
         } else {
            CropRule rule = (CropRule)this.settings.crops().get(block.getType());
            if (rule == null) {
               this.tracked.remove(position);
               this.lastDewDay.remove(position);
            } else {
               this.updateNight(world);
               this.applyDew(position, block);
               CropEnvironment environment = this.detector.environment(block);
               if (block.getLightLevel() < 9 && (environment == CropEnvironment.GREENHOUSE || environment == CropEnvironment.UNDERGROUND)) {
                  BlockData var7 = block.getBlockData();
                  if (var7 instanceof Ageable) {
                     Ageable age = (Ageable)var7;
                     if (age.getAge() < age.getMaximumAge()) {
                        CropGrowthPolicy.Decision decision = this.policy.evaluate(rule, this.context(block, rule), ThreadLocalRandom.current().nextDouble());
                        if (!decision.cancel() && LandAccessAdapter.of(this.plugin).allows(block, LandAccessAdapter.Change.GROW)) {
                           age.setAge(Math.min(age.getMaximumAge(), age.getAge() + 1 + decision.extraAges() + this.compost.extraAges(block)));
                           block.setBlockData(age, true);
                        }
                     }
                  }
               }

               if (this.tracked.contains(position)) {
                  this.rotation.offer(position);
               }

            }
         }
      } else {
         this.tracked.remove(position);
      }
   }

   private void updateNight(World world) {
      long time = world.getTime();
      long day = Math.floorDiv(world.getFullTime(), 24000L);
      if (time >= 13000L && time <= 23000L) {
         this.nights.compute(world.getUID(), (id, old) -> old != null && old.day() == day ? new Night(day, old.clear() && !world.hasStorm()) : new Night(day, !world.hasStorm()));
      }

   }

   private void applyDew(CropPosition position, Block crop) {
      if (this.settings.dew().enabled() && crop.getWorld().getTime() < 1000L && this.detector.environment(crop) == CropEnvironment.OUTDOOR) {
         long day = Math.floorDiv(crop.getWorld().getFullTime(), 24000L);
         Night night = (Night)this.nights.get(crop.getWorld().getUID());
         if (night != null && night.day() == day - 1L && night.clear() && !Objects.equals(this.lastDewDay.get(position), day)) {
            this.lastDewDay.put(position, day);
            if (!(ThreadLocalRandom.current().nextDouble() >= this.settings.dew().chance())) {
               Block soil = crop.getRelative(0, -1, 0);
               BlockData var8 = soil.getBlockData();
               if (var8 instanceof Farmland) {
                  Farmland farmland = (Farmland)var8;
                  if (LandAccessAdapter.of(this.plugin).allows(soil, LandAccessAdapter.Change.GROW)) {
                     farmland.setMoisture(farmland.getMaximumMoisture());
                     soil.setBlockData(farmland, true);
                  }
               }

            }
         }
      }
   }

   private CropRule rule(Block oldBlock, Material newType) {
      CropRule rule = (CropRule)this.settings.crops().get(oldBlock.getType());
      return rule == null ? (CropRule)this.settings.crops().get(newType) : rule;
   }

   private boolean allowed(Block block) {
      return this.pluginSettings.allows(block.getWorld().getName()) && this.calendar.snapshot(block.getWorld()).isPresent();
   }

   private boolean isCustomPlant(Block block) {
      Plugin var3 = this.plugin;
      boolean var10000;
      if (var3 instanceof AeternumSeasonsPlugin seasons) {
         if (seasons.farming() != null && seasons.farming().owns(block)) {
            var10000 = true;
            return var10000;
         }
      }

      var10000 = false;
      return var10000;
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

   private static record Night(long day, boolean clear) {
   }
}
