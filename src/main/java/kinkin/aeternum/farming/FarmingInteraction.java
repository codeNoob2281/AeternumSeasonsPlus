package kinkin.aeternum.farming;

import java.util.Map;
import kinkin.aeternum.farming.adapter.LangAdapter;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;

final class FarmingInteraction {
   private FarmingInteraction() {
   }

   static FarmingChunkData.Position position(Block block) {
      return new FarmingChunkData.Position(block.getX() & 15, block.getY(), block.getZ() & 15);
   }

   static Block target(Block clicked, FarmingChunkData data, FarmingSettings settings) {
      if (data.get(position(clicked)) == null && clicked.getY() > -2048 && FarmingWildCrop.trellis(clicked.getType())) {
         Block below = clicked.getRelative(BlockFace.DOWN);
         FarmingChunkData.Plant plant = data.get(position(below));
         if (plant != null && !plant.sapling()) {
            FarmingSettings.Plant species = (FarmingSettings.Plant)settings.plants().get(plant.species());
            if (species == null) {
               return clicked;
            } else {
               Block var10000;
               switch (species.kind()) {
                  case TREE_FRUIT -> var10000 = FarmingTreeFruitService.valid(below, species) ? below : clicked;
                  case VINE -> var10000 = FarmingWildCrop.valid(below, species) ? below : clicked;
                  default -> var10000 = clicked;
               }

               return var10000;
            }
         } else {
            return clicked;
         }
      } else {
         return clicked;
      }
   }

   static void feedback(Player player, LangAdapter lang, String key, int stage, int max) {
      String message = lang.text(player, "farming.interact." + key, Map.of("stage", stage, "max", max));
      player.spigot().sendMessage(ChatMessageType.ACTION_BAR, TextComponent.fromLegacyText(message));
   }
}
