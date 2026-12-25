package kinkin.aeternum.farming;

import java.util.function.UnaryOperator;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

final class VillagerCropInventory {
   static void normalize(Inventory inventory, UnaryOperator<ItemStack> canonicalize) {
      ItemStack[] contents = inventory.getContents();
      boolean[] eligible = new boolean[contents.length];
      boolean changed = false;

      for(int slot = 0; slot < contents.length; ++slot) {
         ItemStack canonical = canonicalize.apply(contents[slot]);
         if (canonical != null) {
            contents[slot] = canonical;
            eligible[slot] = true;
            changed = true;

            for(int previous = 0; previous < slot && canonical.getAmount() > 0; ++previous) {
               ItemStack target = contents[previous];
               if (eligible[previous] && target != null && target.isSimilar(canonical)) {
                  int room = Math.min(inventory.getMaxStackSize(), target.getMaxStackSize()) - target.getAmount();
                  int transfer = Math.min(Math.max(0, room), canonical.getAmount());
                  if (transfer != 0) {
                     target.setAmount(target.getAmount() + transfer);
                     canonical.setAmount(canonical.getAmount() - transfer);
                  }
               }
            }

            if (canonical.getAmount() == 0) {
               contents[slot] = null;
            }
         }
      }

      if (changed) {
         inventory.setContents(contents);
      }

   }
}
