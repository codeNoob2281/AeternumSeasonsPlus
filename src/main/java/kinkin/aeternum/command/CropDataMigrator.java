package kinkin.aeternum.command;

import kinkin.aeternum.AeternumSeasonsPlugin;
import kinkin.aeternum.farming.FarmingModule;
import kinkin.aeternum.farming.adapter.SchedulerAdapter;
import kinkin.aeternum.lang.LanguageManager;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * 旧版季节作物数据的一次性迁移器。
 *
 * <p>读取 {@code seasonfoods_crops.yml} 的 {@code custom_crops} 与 {@code rice_bases}：
 * <ul>
 *     <li>番茄/洋葱（FARMLAND）：按旧 {@code cropStage(Block)} 的 0–3 阶段换算为新物种阶段
 *     （旧阶段 3 直接取成熟阶段，避免成熟作物阶段回退），把载体分别换成上游的 WHEAT / POTATOES，
 *     再经 {@code SchedulerAdapter.region()} 逐区块写入 {@code farming_chunk_v1}；</li>
 *     <li>水稻（WET_FARMLAND）：旧版 KELP 水柱结构无法直接迁移，清理水柱并返还一份
 *     {@code rice_seed}；</li>
 *     <li>清理旧版作物视觉实体，归档旧数据文件，并写出报告与幂等标记。</li>
 * </ul>
 * 入口命令 {@code /seasonfood migratelegacy} 需要二次确认：先请求，再在 60 秒内由同一玩家执行
 * {@code /seasonfood migratelegacy confirm}（确认窗口按玩家 UUID 独立记录）。任何一条失败只记录到
 * {@code data/legacy_crop_migration_report.yml}，不中断整批迁移。</p>
 */
public final class CropDataMigrator {
    private static final long CONFIRM_WINDOW_MILLIS = 60_000L;
    private static final int LEGACY_VISUAL_MODEL_MIN = 990100;
    private static final int LEGACY_VISUAL_MODEL_MAX = 990111;
    private static final double NOTIFY_RADIUS_SQUARED = 32.0 * 32.0;

    private final AeternumSeasonsPlugin plugin;
    private final SchedulerAdapter scheduler;
    private final NamespacedKey cropVisualKey;
    private final Map<UUID, Long> confirmExpiresAt = new ConcurrentHashMap<>();
    private boolean running;

    public CropDataMigrator(AeternumSeasonsPlugin plugin) {
        this.plugin = plugin;
        this.scheduler = new SchedulerAdapter(plugin);
        this.cropVisualKey = new NamespacedKey(plugin, "crop_visual_location");
    }

    /**
     * 处理 {@code /seasonfood migratelegacy [confirm]}：第一次调用提示确认，同一玩家在 60 秒内
     * 执行 {@code migratelegacy confirm} 才真正执行；确认窗口按玩家 UUID 独立记录。
     */
    public boolean handle(Player player, String[] args, String label) {
        if (args.length > 2 || args.length == 2 && !"confirm".equalsIgnoreCase(args[1])) {
            player.sendMessage(this.plugin.lang.trf(player, "cmd.seasonfood.migrate.usage", Map.of("label", label)));
            return true;
        }
        if (this.doneFile().isFile()) {
            player.sendMessage(this.plugin.lang.tr(player, "cmd.seasonfood.migrate.already_done"));
            return true;
        }
        boolean confirmed = args.length == 2;
        long now = System.currentTimeMillis();
        Long expiresAt = this.confirmExpiresAt.get(player.getUniqueId());
        if (!confirmed || expiresAt == null || expiresAt <= now) {
            this.confirmExpiresAt.put(player.getUniqueId(), now + CONFIRM_WINDOW_MILLIS);
            player.sendMessage(this.plugin.lang.trf(player, "cmd.seasonfood.migrate.confirm", Map.of("label", label)));
            return true;
        }
        this.confirmExpiresAt.remove(player.getUniqueId());
        this.start(player);
        return true;
    }

    /**
     * 执行一次迁移。区块数据在对应区域的调度任务中写入，全部完成后写报告/标记并发送汇总。
     */
    private void start(Player player) {
        LanguageManager lang = this.plugin.lang;
        if (this.running) {
            player.sendMessage(lang.tr(player, "cmd.seasonfood.migrate.running"));
            return;
        }
        this.running = true;
        RunState state = new RunState(player);
        File dataDir = this.dataDir();
        if (!dataDir.exists() && !dataDir.mkdirs()) {
            this.running = false;
            player.sendMessage(lang.trf(player, "cmd.seasonfood.migrate.error", Map.of("reason", "could not create data directory")));
            return;
        }

        // 调度阶段本身也计入 pending，避免清理/迁移任务在全部调度完成前就归零并提前 finish。
        state.pending.incrementAndGet();
        try {
            this.scheduleLegacyVisualCleanup(state);

            File sourceFile = new File(this.plugin.getDataFolder(), "seasonfoods_crops.yml");
            List<CropEntry> land = new ArrayList<>();
            List<LocationKey> rice = new ArrayList<>();
            if (sourceFile.isFile()) {
                try {
                    YamlConfiguration source = YamlConfiguration.loadConfiguration(sourceFile);
                    ConfigurationSection cropSection = source.getConfigurationSection("custom_crops");
                    if (cropSection != null) {
                        for (String key : cropSection.getKeys(false)) {
                            String cropId = cropSection.getString(key);
                            LocationKey location = parseLocation(key);
                            if (location == null) {
                                state.failures.add(this.failure("custom_crops", key, cropId, "invalid_location"));
                            } else if (!"tomato".equals(cropId) && !"onion".equals(cropId)) {
                                state.failures.add(this.failure("custom_crops", key, cropId, "unsupported_crop"));
                            } else {
                                land.add(new CropEntry(location, cropId));
                            }
                        }
                    }
                    for (String key : source.getStringList("rice_bases")) {
                        LocationKey location = parseLocation(key);
                        if (location == null) {
                            state.failures.add(this.failure("rice_bases", key, "rice", "invalid_location"));
                        } else if (!rice.contains(location)) {
                            rice.add(location);
                        }
                    }
                } catch (RuntimeException error) {
                    state.failures.add(this.failure("seasonfoods_crops.yml", "file", null, String.valueOf(error.getMessage())));
                }
            } else {
                state.sourceMissing = true;
            }

            // 按区块分组后经区域调度写 chunk PDC：Folia 下同一区块的方块操作必须在该区域线程中执行。
            Map<ChunkKey, List<CropEntry>> groups = new LinkedHashMap<>();
            for (CropEntry entry : land) {
                LocationKey location = entry.location();
                ChunkKey chunk = new ChunkKey(location.world(), location.x() >> 4, location.z() >> 4);
                groups.computeIfAbsent(chunk, ignored -> new ArrayList<>()).add(entry);
            }
            for (Map.Entry<ChunkKey, List<CropEntry>> group : groups.entrySet()) {
                ChunkKey key = group.getKey();
                World world = Bukkit.getWorld(key.world());
                if (world == null) {
                    for (CropEntry entry : group.getValue()) {
                        state.failures.add(this.failure("custom_crops", entry.location().key(), entry.cropId(), "unknown_world"));
                    }
                    continue;
                }
                this.schedule(state, world, key.x(), key.z(), () -> this.migrateLandGroup(state, group.getValue()));
            }
            for (LocationKey location : rice) {
                World world = Bukkit.getWorld(location.world());
                if (world == null) {
                    state.failures.add(this.failure("rice_bases", location.key(), "rice", "unknown_world"));
                    continue;
                }
                this.schedule(state, world, location.x() >> 4, location.z() >> 4, () -> this.migrateRice(state, location));
            }
        } finally {
            this.completePending(state);
        }
    }

    /**
     * 把某个区块内可迁移的旧版耕地作物逐条写入 farming 模块的区块存储。
     */
    private void migrateLandGroup(RunState state, List<CropEntry> entries) {
        FarmingModule farming = this.plugin.getFarming();
        for (CropEntry entry : entries) {
            LocationKey location = entry.location();
            String cropId = entry.cropId();
            try {
                if (farming == null) {
                    state.failures.add(this.failure("custom_crops", location.key(), cropId, "farming_unavailable"));
                    continue;
                }
                World world = Bukkit.getWorld(location.world());
                Block block = world == null ? null : world.getBlockAt(location.x(), location.y(), location.z());
                if (block == null) {
                    state.failures.add(this.failure("custom_crops", location.key(), cropId, "unknown_world"));
                    continue;
                }
                Material expected = "tomato".equals(cropId) ? Material.BEETROOTS : Material.WHEAT;
                if (block.getType() != expected) {
                    state.failures.add(this.failure("custom_crops", location.key(), cropId, "unexpected_carrier:" + block.getType().name()));
                    continue;
                }
                BlockData blockData = block.getBlockData();
                if (!(blockData instanceof Ageable ageable)) {
                    state.failures.add(this.failure("custom_crops", location.key(), cropId, "not_ageable"));
                    continue;
                }
                int oldStage = legacyStage(ageable);
                int stages = farming.speciesStages(cropId);
                if (stages <= 0) {
                    state.failures.add(this.failure("custom_crops", location.key(), cropId, "unknown_species"));
                    continue;
                }
                int newStage = mapLegacyStage(oldStage, stages);
                if (!farming.importLegacyPlant(block, cropId, newStage)) {
                    state.failures.add(this.failure("custom_crops", location.key(), cropId, "import_failed"));
                    continue;
                }
                Map<String, Object> success = new LinkedHashMap<>();
                success.put("world", location.world());
                success.put("x", location.x());
                success.put("y", location.y());
                success.put("z", location.z());
                success.put("crop", cropId);
                success.put("old_stage", oldStage);
                success.put("new_stage", newStage);
                state.migrated.add(success);
            } catch (RuntimeException error) {
                state.failures.add(this.failure("custom_crops", location.key(), cropId, String.valueOf(error.getMessage())));
            }
        }
    }

    /**
     * 清理一个旧版水稻基座：把 KELP 水柱还原成水，在基座处掉落 1 个 rice_seed，并提示 32 格内玩家。
     */
    private void migrateRice(RunState state, LocationKey location) {
        try {
            FarmingModule farming = this.plugin.getFarming();
            World world = Bukkit.getWorld(location.world());
            Block base = world == null ? null : world.getBlockAt(location.x(), location.y(), location.z());
            if (base == null) {
                state.failures.add(this.failure("rice_bases", location.key(), "rice", "unknown_world"));
                return;
            }
            if (farming == null) {
                state.failures.add(this.failure("rice_bases", location.key(), "rice", "farming_unavailable"));
                return;
            }
            int segments = 0;
            Block current = base;
            while (this.isKelp(current) && segments < 64) {
                current.setType(Material.WATER, false);
                ++segments;
                current = current.getRelative(BlockFace.UP);
            }
            ItemStack seed = farming.createItem("rice_seed", 1);
            if (seed == null) {
                state.failures.add(this.failure("rice_bases", location.key(), "rice", "seed_item_unavailable"));
                return;
            }
            world.dropItemNaturally(base.getLocation().add(0.5, 0.5, 0.5), seed);
            // Folia 下玩家位于各自区域线程：把距离判断与发消息调度回玩家所属区域再执行。
            for (Player online : Bukkit.getOnlinePlayers()) {
                this.scheduler.player(online, () -> {
                    if (!online.isOnline() || online.getWorld() != world) {
                        return;
                    }
                    if (online.getLocation().distanceSquared(base.getLocation()) <= NOTIFY_RADIUS_SQUARED) {
                        online.sendMessage(this.plugin.lang.tr(online, "farming.migration.rice_removed"));
                    }
                });
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("world", location.world());
            entry.put("x", location.x());
            entry.put("y", location.y());
            entry.put("z", location.z());
            entry.put("segments", segments);
            entry.put("seeds", 1);
            state.riceEntries.add(entry);
        } catch (RuntimeException error) {
            state.failures.add(this.failure("rice_bases", location.key(), "rice", String.valueOf(error.getMessage())));
        }
    }

    /**
     * 区域调度包装：任务结束时递减 pending，归零即完成整批迁移。
     */
    private void schedule(RunState state, World world, int chunkX, int chunkZ, Runnable action) {
        state.pending.incrementAndGet();
        try {
            this.scheduler.region(world, chunkX, chunkZ, () -> {
                try {
                    action.run();
                } catch (RuntimeException error) {
                    state.failures.add(this.failure("chunk", world.getName() + ";" + chunkX + ";" + chunkZ, null, String.valueOf(error.getMessage())));
                } finally {
                    this.completePending(state);
                }
            });
        } catch (RuntimeException error) {
            state.failures.add(this.failure("chunk", world.getName() + ";" + chunkX + ";" + chunkZ, null, String.valueOf(error.getMessage())));
            this.completePending(state);
        }
    }

    /**
     * 递减待完成任务计数；归零表示清理与迁移任务全部结束，可以写入报告并发送汇总。
     */
    private void completePending(RunState state) {
        if (state.pending.decrementAndGet() == 0) {
            this.finish(state);
        }
    }

    /**
     * 写入报告、归档旧数据文件并写入幂等标记，最后向发起玩家发送汇总。
     */
    private void finish(RunState state) {
        try {
            File dataDir = this.dataDir();
            if (!dataDir.exists()) {
                dataDir.mkdirs();
            }
            File reportFile = new File(dataDir, "legacy_crop_migration_report.yml");
            YamlConfiguration report = new YamlConfiguration();
            report.set("generated_at", OffsetDateTime.now().toString());
            report.set("source_missing", state.sourceMissing);
            report.set("cleaned_visuals", state.cleanedVisuals.get());
            report.set("migrated_count", state.migrated.size());
            report.set("rice_cleared_count", state.riceEntries.size());
            report.set("failed_count", state.failures.size());
            report.set("migrated", state.migrated);
            report.set("rice_bases", state.riceEntries);
            report.set("failures", state.failures);
            report.save(reportFile);
            this.archiveSource(dataDir);
            YamlConfiguration marker = new YamlConfiguration();
            marker.set("completed_at", OffsetDateTime.now().toString());
            marker.set("migrated_count", state.migrated.size());
            marker.set("rice_cleared_count", state.riceEntries.size());
            marker.set("failed_count", state.failures.size());
            marker.save(this.doneFile());
            LanguageManager lang = this.plugin.lang;
            int migrated = state.migrated.size();
            int rice = state.riceEntries.size();
            int failed = state.failures.size();
            this.sendPlayerMessage(state.player, () -> lang.trf(state.player, "cmd.seasonfood.migrate.done", Map.of(
                    "migrated", migrated,
                    "rice", rice,
                    "failed", failed,
                    "report", "data/legacy_crop_migration_report.yml")));
        } catch (IOException | RuntimeException error) {
            this.plugin.getLogger().warning("[CropDataMigrator] Could not finish legacy crop migration: " + error.getMessage());
            this.sendPlayerMessage(state.player, () -> this.plugin.lang.trf(state.player, "cmd.seasonfood.migrate.error", Map.of("reason", String.valueOf(error.getMessage()))));
        } finally {
            this.running = false;
        }
    }

    /**
     * 把向发起玩家发送消息的任务调度到玩家所属区域线程，避免在区块区域线程跨区访问玩家（Folia）。
     */
    private void sendPlayerMessage(Player player, Supplier<String> message) {
        this.scheduler.player(player, () -> {
            if (player.isOnline()) {
                player.sendMessage(message.get());
            }
        });
    }

    /**
     * 把旧 seasonfoods_crops.yml 复制为 data/seasonfoods_crops.yml.bak，然后删除原文件。
     */
    private void archiveSource(File dataDir) {
        File source = new File(this.plugin.getDataFolder(), "seasonfoods_crops.yml");
        if (!source.isFile()) {
            return;
        }
        Path backup = new File(dataDir, "seasonfoods_crops.yml.bak").toPath();
        try {
            Files.copy(source.toPath(), backup, StandardCopyOption.REPLACE_EXISTING);
            Files.delete(source.toPath());
        } catch (IOException error) {
            this.plugin.getLogger().warning("[CropDataMigrator] Could not archive seasonfoods_crops.yml: " + error.getMessage());
        }
    }

    /**
     * 清理旧版作物视觉实体：在全局线程枚举各世界已加载区块，再逐区块调度到其所属区域执行。
     * 清理任务计入 {@link RunState#pending}，全部完成后才进入 {@link #finish(RunState)}。
     */
    private void scheduleLegacyVisualCleanup(RunState state) {
        state.pending.incrementAndGet();
        try {
            this.scheduler.global(() -> {
                try {
                    for (World world : Bukkit.getWorlds()) {
                        try {
                            for (Chunk chunk : world.getLoadedChunks()) {
                                this.scheduleLegacyVisualCleanup(state, world, chunk.getX(), chunk.getZ());
                            }
                        } catch (RuntimeException error) {
                            this.plugin.getLogger().warning("[CropDataMigrator] Could not enumerate loaded chunks in " + world.getName() + ": " + error.getMessage());
                        }
                    }
                } finally {
                    this.completePending(state);
                }
            });
        } catch (RuntimeException error) {
            this.plugin.getLogger().warning("[CropDataMigrator] Could not schedule legacy visual cleanup: " + error.getMessage());
            this.completePending(state);
        }
    }

    /**
     * 对单个已加载区块调度旧版作物视觉清理任务（Folia 下实体只能在所属区块的区域线程访问）。
     */
    private void scheduleLegacyVisualCleanup(RunState state, World world, int chunkX, int chunkZ) {
        state.pending.incrementAndGet();
        try {
            this.scheduler.region(world, chunkX, chunkZ, () -> {
                try {
                    state.cleanedVisuals.addAndGet(this.cleanupLegacyVisualsInChunk(world, chunkX, chunkZ));
                } catch (RuntimeException error) {
                    this.plugin.getLogger().warning("[CropDataMigrator] Could not clean legacy visuals in " + world.getName() + " chunk " + chunkX + "," + chunkZ + ": " + error.getMessage());
                } finally {
                    this.completePending(state);
                }
            });
        } catch (RuntimeException error) {
            this.plugin.getLogger().warning("[CropDataMigrator] Could not schedule legacy visual cleanup in " + world.getName() + " chunk " + chunkX + "," + chunkZ + ": " + error.getMessage());
            this.completePending(state);
        }
    }

    /**
     * 清理单个已加载区块内的旧版作物视觉实体，返回移除的实体数量（仅可在该区块所属区域线程调用）：
     * 先按 Interaction 的 crop_visual_location PDC 找到配对的 ItemDisplay，
     * 再兜底扫描带 990100–990111 CustomModelData 调试棒的 ItemDisplay。
     */
    private int cleanupLegacyVisualsInChunk(World world, int chunkX, int chunkZ) {
        if (!world.isChunkLoaded(chunkX, chunkZ)) {
            return 0;
        }
        int removed = 0;
        List<Entity> entities = new ArrayList<>(List.of(world.getChunkAt(chunkX, chunkZ).getEntities()));
        for (Entity entity : entities) {
            if (!(entity instanceof Interaction interaction)) {
                continue;
            }
            String locationKey = interaction.getPersistentDataContainer().get(this.cropVisualKey, PersistentDataType.STRING);
            if (locationKey == null) {
                continue;
            }
            for (Entity nearby : interaction.getNearbyEntities(1.5, 1.5, 1.5)) {
                if (nearby instanceof ItemDisplay) {
                    nearby.remove();
                    ++removed;
                }
            }
            interaction.remove();
            ++removed;
        }
        for (Entity entity : entities) {
            if (entity instanceof ItemDisplay display && display.isValid() && this.isLegacyCropDisplay(display)) {
                display.remove();
                ++removed;
            }
        }
        return removed;
    }

    /**
     * 判断 ItemDisplay 是否为旧版作物外观（调试棒 + 990100–990111 CustomModelData）。
     */
    private boolean isLegacyCropDisplay(ItemDisplay display) {
        ItemStack item = display.getItemStack();
        if (item == null || item.getType() != Material.DEBUG_STICK) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null || !meta.hasCustomModelData()) {
            return false;
        }
        int model = meta.getCustomModelData();
        return model >= LEGACY_VISUAL_MODEL_MIN && model <= LEGACY_VISUAL_MODEL_MAX;
    }

    /**
     * 旧版 {@code Stage} 的 0–3 值按 round(stage * speciesStages / 4) 映射；旧阶段 3 已成熟，
     * 直接映射到最终阶段（避免成熟作物迁移后阶段回退）。
     */
    static int mapLegacyStage(int legacyStage, int speciesStages) {
        if (legacyStage <= 0) {
            return 0;
        }
        if (legacyStage >= 3) {
            return speciesStages;
        }
        return Math.min(speciesStages, (int) Math.round(legacyStage * speciesStages / 4.0));
    }

    /**
     * 复刻旧版 {@code cropStage(Block)}：{@code min(3, age * 4 / (max + 1))}。
     */
    static int legacyStage(Ageable ageable) {
        int max = ageable.getMaximumAge();
        return max <= 0 ? 0 : Math.min(3, ageable.getAge() * 4 / (max + 1));
    }

    /**
     * 解析旧版 {@code 世界;x;y;z} 坐标键；格式非法返回 null。
     */
    static LocationKey parseLocation(String key) {
        if (key == null) {
            return null;
        }
        String[] parts = key.split(";");
        if (parts.length != 4) {
            return null;
        }
        try {
            return new LocationKey(parts[0], Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
        } catch (NumberFormatException invalidNumber) {
            return null;
        }
    }

    private boolean isKelp(Block block) {
        return block.getType() == Material.KELP || block.getType() == Material.KELP_PLANT;
    }

    private File dataDir() {
        return new File(this.plugin.getDataFolder(), "data");
    }

    private File doneFile() {
        return new File(this.dataDir(), "legacy_crop_migration_done.yml");
    }

    private Map<String, Object> failure(String source, String key, String crop, String reason) {
        Map<String, Object> failure = new LinkedHashMap<>();
        failure.put("source", source);
        failure.put("key", key);
        failure.put("crop", crop);
        failure.put("reason", reason);
        return failure;
    }

    /**
     * 待写区块的坐标键。
     */
    private record ChunkKey(String world, int x, int z) {
    }

    /**
     * 旧版坐标键的解析结果。
     */
    record LocationKey(String world, int x, int y, int z) {
        String key() {
            return this.world + ";" + this.x + ";" + this.y + ";" + this.z;
        }
    }

    /**
     * 一条待迁移的旧版耕地作物记录。
     */
    private record CropEntry(LocationKey location, String cropId) {
    }

    /**
     * 一次迁移过程的累积状态。
     */
    private static final class RunState {
        final Player player;
        final List<Map<String, Object>> migrated = Collections.synchronizedList(new ArrayList<>());
        final List<Map<String, Object>> riceEntries = Collections.synchronizedList(new ArrayList<>());
        final List<Map<String, Object>> failures = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger pending = new AtomicInteger();
        final AtomicInteger cleanedVisuals = new AtomicInteger();
        boolean sourceMissing;

        RunState(Player player) {
            this.player = player;
        }
    }
}
