package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.Map;
import kinkin.aeternum.farming.adapter.LangAdapter;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.plugin.Plugin;

/**
 * 作物阶段设置服务。
 *
 * <p>为管理命令提供按方块设置作物阶段的能力：读取 {@link FarmingChunkStore} 中该位置的
 * 作物记录，校验物种、阶段范围与载体方块，然后更新阶段与进度并持久化。树果作物需要
 * 通过 {@link FarmingTreeFruitService#valid} 校验并通知其刷新展示；普通作物会同步
 * 载体的 {@link Ageable} 年龄。持久化失败时恢复原内存记录并返回
 * {@link FarmingModule.StageResult#STORAGE_ERROR}。</p>
 */
final class FarmingStageService {
    private final Plugin plugin;
    private final LangAdapter lang;
    private final FarmingSettings settings;
    private final FarmingChunkStore store;
    private FarmingTreeFruitService trees;

    FarmingStageService(Plugin plugin, LangAdapter lang, FarmingSettings settings, FarmingChunkStore store) {
        this.plugin = plugin;
        this.lang = lang;
        this.settings = settings;
        this.store = store;
    }

    void trees(FarmingTreeFruitService trees) {
        this.trees = trees;
    }

    /**
     * 将方块上的作物设置到指定阶段；{@code requestedStage} 为 {@code -1} 时表示成熟阶段。
     */
    FarmingModule.StageResult set(Block block, int requestedStage) {
        try {
            FarmingChunkData data = this.store.find(block.getChunk());
            if (data == null || block.getY() < -2048 || block.getY() > 2047) {
                return FarmingModule.StageResult.NOT_FOUND;
            }

            FarmingChunkData.Position pos = new FarmingChunkData.Position(block.getX() & 15, block.getY(), block.getZ() & 15);
            FarmingChunkData.Plant plant = data.get(pos);
            FarmingSettings.Plant species = plant == null ? null : this.settings.plants().get(plant.species());
            if (species == null) {
                return FarmingModule.StageResult.NOT_FOUND;
            }

            int stage = requestedStage == -1 ? species.stages() : requestedStage;
            if (stage < 0 || stage > species.stages()) {
                return FarmingModule.StageResult.INVALID_STAGE;
            }

            if (species.kind() == FarmingSettings.Kind.TREE_FRUIT) {
                if (this.trees == null || !FarmingTreeFruitService.valid(block, species)) {
                    return FarmingModule.StageResult.INVALID_BLOCK;
                }

                FarmingChunkData.Plant updated = new FarmingChunkData.Plant(plant.species(), stage, 0L, plant.natural());
                data.put(pos, updated);

                try {
                    this.store.dirty(block.getChunk());
                    this.store.flush(block.getChunk());
                } catch (RuntimeException | IOException error) {
                    data.put(pos, plant);
                    throw error;
                }

                this.trees.refresh(block, updated, species);
                return FarmingModule.StageResult.UPDATED;
            }

            if (plant.natural()) {
                if (!FarmingWildCrop.valid(block, species)) {
                    return FarmingModule.StageResult.INVALID_BLOCK;
                }
            } else if (!FarmingPlantListener.isCarrier(block.getType(), species.seed())) {
                return FarmingModule.StageResult.INVALID_BLOCK;
            }

            BlockData state = block.getBlockData();
            if (!(state instanceof Ageable age)) {
                return FarmingModule.StageResult.INVALID_BLOCK;
            }

            age.setAge(this.store.carrierAge(block, stage * age.getMaximumAge() / species.stages()));
            data.put(pos, new FarmingChunkData.Plant(plant.species(), stage, 0L, plant.natural()));

            try {
                this.store.dirty(block.getChunk());
                this.store.flush(block.getChunk());
            } catch (RuntimeException | IOException error) {
                data.put(pos, plant);
                throw error;
            }

            block.setBlockData(age, false);
            return FarmingModule.StageResult.UPDATED;
        } catch (RuntimeException | IOException error) {
            this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(error.getMessage()))));
            return FarmingModule.StageResult.STORAGE_ERROR;
        }
    }
}
