package kinkin.aeternum.farming;

import java.io.IOException;
import java.util.Map;
import kinkin.aeternum.farming.adapter.LangAdapter;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.plugin.Plugin;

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

   FarmingModule.StageResult set(Block block, int requestedStage) {
      try {
         FarmingChunkData data = this.store.find(block.getChunk());
         if (data != null && block.getY() >= -2048 && block.getY() <= 2047) {
            FarmingChunkData.Position pos = new FarmingChunkData.Position(block.getX() & 15, block.getY(), block.getZ() & 15);
            FarmingChunkData.Plant plant = data.get(pos);
            FarmingSettings.Plant species = plant == null ? null : (FarmingSettings.Plant)this.settings.plants().get(plant.species());
            if (species == null) {
               return FarmingModule.StageResult.NOT_FOUND;
            } else {
               int stage = requestedStage == -1 ? species.stages() : requestedStage;
               if (stage >= 0 && stage <= species.stages()) {
                  if (species.kind() == FarmingSettings.Kind.TREE_FRUIT) {
                     if (this.trees != null && FarmingTreeFruitService.valid(block, species)) {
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
                     } else {
                        return FarmingModule.StageResult.INVALID_BLOCK;
                     }
                  } else {
                     if (plant.natural()) {
                        if (!FarmingWildCrop.valid(block, species)) {
                           return FarmingModule.StageResult.INVALID_BLOCK;
                        }
                     } else if (!FarmingPlantListener.isCarrier(block.getType(), species.seed())) {
                        return FarmingModule.StageResult.INVALID_BLOCK;
                     }

                     BlockData state = block.getBlockData();
                     if (state instanceof Ageable) {
                        Ageable age = (Ageable)state;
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
                     } else {
                        return FarmingModule.StageResult.INVALID_BLOCK;
                     }
                  }
               } else {
                  return FarmingModule.StageResult.INVALID_STAGE;
               }
            }
         } else {
            return FarmingModule.StageResult.NOT_FOUND;
         }
      } catch (RuntimeException | IOException error) {
         this.plugin.getLogger().warning(this.lang.text("farming.error.storage", Map.of("reason", String.valueOf(((Exception)error).getMessage()))));
         return FarmingModule.StageResult.STORAGE_ERROR;
      }
   }
}
