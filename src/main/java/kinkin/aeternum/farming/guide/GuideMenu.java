package kinkin.aeternum.farming.guide;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import kinkin.aeternum.farming.adapter.BedrockAdapter;
import kinkin.aeternum.farming.adapter.LangAdapter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class GuideMenu implements InventoryHolder {
   private final LangAdapter lang;
   private final Inventory inventory;
   private final Map actions = new HashMap();

   public GuideMenu(LangAdapter lang, String title, int size) {
      this.lang = lang;
      this.inventory = Bukkit.createInventory(this, size, title);
   }

   public Inventory getInventory() {
      return this.inventory;
   }

   public void put(int slot, ItemStack icon, Runnable click) {
      this.inventory.setItem(slot, icon);
      if (click != null) {
         this.actions.put(slot, click);
      }

   }

   boolean current(LangAdapter loaded) {
      return this.lang == loaded;
   }

   Runnable action(int slot) {
      return (Runnable)this.actions.get(slot);
   }

   public void show(Player player) {
      if (this.lang.bedrock(player)) {
         for(int slot = 0; slot < this.inventory.getSize(); ++slot) {
            ItemStack item = this.inventory.getItem(slot);
            if (item != null && item.hasItemMeta()) {
               ItemMeta meta = item.getItemMeta();
               if (meta.hasDisplayName()) {
                  meta.displayName(plain(BedrockAdapter.readable(meta.getDisplayName())));
               }

               if (meta.hasLore()) {
                  meta.setLore(meta.getLore().stream().map(BedrockAdapter::readable).toList());
               }

               item.setItemMeta(meta);
            }
         }
      }

      player.openInventory(this.inventory);
   }

   public static ItemStack display(ItemStack original, String name, List lines) {
      ItemStack icon = original.clone();
      ItemMeta meta = icon.getItemMeta();
      if (name != null) {
         meta.displayName(plain(name));
      }

      meta.setLore(lines);
      meta.addItemFlags(new ItemFlag[]{ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS});
      icon.setItemMeta(meta);
      return icon;
   }

   /**
    * 把带 § 颜色码的文本转为非斜体 Component（自定义物品名默认会斜体）。
    */
   public static Component plain(String legacy) {
      return LegacyComponentSerializer.legacySection().deserialize(legacy).decoration(TextDecoration.ITALIC, false);
   }

   public static ItemStack icon(Material material, String title, String... lines) {
      return display(new ItemStack(material), title, List.of(lines));
   }

   public void back(Runnable back) {
      this.put(this.inventory.getSize() - 1, icon(Material.ARROW, this.lang.text("guide.back")), back);
   }

   public static void page(Player player, LangAdapter lang, String title, List cards, int requested, IntConsumer go, Runnable back) {
      render(player, lang, title, cards, requested, go, back, 0);
   }

   public static void adminPage(Player player, LangAdapter lang, List cards, int rows, int page, IntConsumer go) {
      render(player, lang, lang.text("crafting.menu.title"), cards, page, go, (Runnable)null, rows * 9);
   }

   private static void render(Player player, LangAdapter lang, String title, List cards, int requested, IntConsumer go, Runnable back, int fixedSize) {
      int capacity = fixedSize == 0 ? 45 : (cards.size() <= fixedSize ? fixedSize : Math.max(9, fixedSize - 9));
      int pages = Math.max(1, (cards.size() + capacity - 1) / capacity);
      int page = Math.clamp((long)requested, 0, pages - 1);
      int offset = page * capacity;
      int count = Math.min(cards.size() - offset, capacity);
      int size = fixedSize == 0 ? Math.max(27, ((count + 8) / 9 + 1) * 9) : (pages > 1 ? capacity + 9 : fixedSize);
      String suffix = pages > 1 ? lang.text("guide.page", Map.of("n", page + 1, "total", pages)) : "";
      GuideMenu menu = new GuideMenu(lang, title + suffix, size);

      for(int slot = 0; slot < count; ++slot) {
         Card card = (Card)cards.get(offset + slot);
         menu.put(slot, card.icon(), card.click());
      }

      if (page > 0) {
         menu.put(size - 9, icon(Material.PAPER, lang.text("guide.previous")), () -> go.accept(page - 1));
      }

      if (page + 1 < pages) {
         menu.put(size - 2, icon(Material.PAPER, lang.text("guide.next")), () -> go.accept(page + 1));
      }

      if (back != null) {
         menu.back(back);
      }

      menu.show(player);
   }

   public static GuideMenu recipe(LangAdapter lang, ItemStack result, String method, Runnable back) {
      GuideMenu menu = new GuideMenu(lang, result.getItemMeta().getDisplayName(), 45);

      for(int i = 0; i < 9; ++i) {
         menu.put(gridSlot(i), icon(Material.GRAY_STAINED_GLASS_PANE, " "), (Runnable)null);
      }

      menu.put(23, icon(Material.CRAFTING_TABLE, method), (Runnable)null);
      menu.put(25, result, (Runnable)null);
      menu.back(back);
      return menu;
   }

   public static int gridSlot(int index) {
      return 10 + index / 3 * 9 + index % 3;
   }

   public static record Card(ItemStack icon, Runnable click) {
      public Card(ItemStack icon) {
         this(icon, (Runnable)null);
      }
   }
}
