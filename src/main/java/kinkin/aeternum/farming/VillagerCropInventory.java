package kinkin.aeternum.farming;

import java.util.function.UnaryOperator;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * 规范化农民村民库存中的自定义作物种子。
 *
 * <p>按槽位顺序把 {@code canonicalize} 返回的规范物品合并到更早的同类可堆叠槽位：
 * 只有本次遍历中已被规范化的槽位（{@code eligible}）才会被当作合并目标，避免把村民原本
 * 持有的普通物品误当作可合并对象；合并后数量归零的槽位清空。仅当有物品被替换或合并时
 * 才整体写回库存，减少无意义的库存同步。</p>
 */
final class VillagerCropInventory {
    /**
     * @param inventory    待规范化的村民库存
     * @param canonicalize 返回槽位应替换成的规范物品；返回 {@code null} 表示该槽位不处理
     */
    static void normalize(Inventory inventory, UnaryOperator<ItemStack> canonicalize) {
        ItemStack[] contents = inventory.getContents();
        boolean[] eligible = new boolean[contents.length];
        boolean changed = false;

        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack canonical = canonicalize.apply(contents[slot]);
            if (canonical != null) {
                contents[slot] = canonical;
                eligible[slot] = true;
                changed = true;

                for (int previous = 0; previous < slot && canonical.getAmount() > 0; previous++) {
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
