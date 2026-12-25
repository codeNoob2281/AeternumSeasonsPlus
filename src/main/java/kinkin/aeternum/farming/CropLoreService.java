package kinkin.aeternum.farming;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import kinkin.aeternum.calendar.Season;
import kinkin.aeternum.farming.adapter.LangAdapter;
import org.bukkit.ChatColor;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

final class CropLoreService {
   private final CropSettings settings;
   private final LangAdapter lang;
   private final NamespacedKey marker;
   private final NamespacedKey firstLine;
   private final NamespacedKey secondLine;
   private final NamespacedKey thirdLine;

   CropLoreService(Plugin plugin, CropSettings settings, LangAdapter lang) {
      this.settings = settings;
      this.lang = lang;
      this.marker = new NamespacedKey(plugin, "crop_lore");
      this.firstLine = new NamespacedKey(plugin, "crop_lore_first");
      this.secondLine = new NamespacedKey(plugin, "crop_lore_second");
      this.thirdLine = new NamespacedKey(plugin, "crop_lore_third");
   }

   boolean apply(ItemStack stack) {
      if (stack != null && !stack.getType().isAir()) {
         CropRule rule = (CropRule)this.settings.seeds().get(stack.getType());
         if (rule == null) {
            return false;
         } else {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && !this.isForeignCustomItem(meta)) {
               PersistentDataContainer data = meta.getPersistentDataContainer();
               List<String> lore = meta.hasLore() ? new ArrayList((Collection)Objects.requireNonNull(meta.getLore())) : new ArrayList();
               this.removeOwnedLines(lore, data);
               String seasons = rule.allowedSeasons().size() == Season.values().length ? this.lang.text("crop.lore.any_season") : this.lang.text("crop.lore.grows_in", Map.of("seasons", (String)rule.allowedSeasons().stream().map((season) -> this.lang.text("season." + season.name())).collect(Collectors.joining(this.lang.text("crop.lore.separator")))));
               String greenhouseLight = this.lang.text("crop.lore.greenhouse_light", Map.of("light", rule.requiredLight()));
               String undergroundLight = this.lang.text("crop.lore.underground_light", Map.of("light", rule.undergroundLight()));
               lore.add(seasons);
               lore.add(greenhouseLight);
               lore.add(undergroundLight);
               meta.setLore(lore);
               data.set(this.marker, PersistentDataType.BYTE, (byte)1);
               data.set(this.firstLine, PersistentDataType.STRING, plain(seasons));
               data.set(this.secondLine, PersistentDataType.STRING, plain(greenhouseLight));
               data.set(this.thirdLine, PersistentDataType.STRING, plain(undergroundLight));
               stack.setItemMeta(meta);
               return true;
            } else {
               return false;
            }
         }
      } else {
         return false;
      }
   }

   boolean stripOwnedLore(ItemStack stack) {
      if (stack != null && !stack.getType().isAir()) {
         ItemMeta meta = stack.getItemMeta();
         if (meta == null) {
            return false;
         } else {
            PersistentDataContainer data = meta.getPersistentDataContainer();
            if (!data.has(this.marker, PersistentDataType.BYTE)) {
               return false;
            } else {
               List<String> lore = meta.hasLore() ? new ArrayList((Collection)Objects.requireNonNull(meta.getLore())) : new ArrayList();
               this.removeOwnedLines(lore, data);
               meta.setLore(lore.isEmpty() ? null : lore);
               data.remove(this.marker);
               data.remove(this.firstLine);
               data.remove(this.secondLine);
               data.remove(this.thirdLine);
               stack.setItemMeta(meta);
               return true;
            }
         }
      } else {
         return false;
      }
   }

   ItemStack forVillager(ItemStack original) {
      if (original != null && this.settings.seeds().get(original.getType()) != null) {
         ItemStack copy = original.clone();
         return !this.stripOwnedLore(copy) ? null : copy;
      } else {
         return null;
      }
   }

   private void removeOwnedLines(List<String> lore, PersistentDataContainer data) {
      String first = (String)data.get(this.firstLine, PersistentDataType.STRING);
      String second = (String)data.get(this.secondLine, PersistentDataType.STRING);
      String third = (String)data.get(this.thirdLine, PersistentDataType.STRING);
      if (first != null || second != null || third != null) {
         lore.removeIf((line) -> Objects.equals(plain(line), first) || Objects.equals(plain(line), second) || Objects.equals(plain(line), third));
      }

   }

   private boolean isForeignCustomItem(ItemMeta meta) {
      if (meta.hasCustomModelData()) {
         return true;
      } else {
         for(NamespacedKey key : meta.getPersistentDataContainer().getKeys()) {
            if (!key.getNamespace().equals(this.marker.getNamespace())) {
               return true;
            }
         }

         return false;
      }
   }

   private static String plain(String value) {
      String plain = ChatColor.stripColor(value);
      return plain == null ? "" : plain;
   }
}
