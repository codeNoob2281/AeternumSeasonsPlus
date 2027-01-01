package kinkin.aeternum.farming;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import kinkin.aeternum.calendar.Season;
import kinkin.aeternum.farming.adapter.LangAdapter;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * 为作物种子物品维护季节提示 lore 的服务。
 *
 * <p>识别到 {@link CropSettings#seeds()} 中的种子后，在物品 lore 末尾追加“适宜季节/温室光照/地下光照”
 * 三行，并把三行去色后的纯文本与标记写入物品 PDC，以便后续精确移除（{@link #stripOwnedLore}）
 * 或生成用于村民库存和原版配方匹配的种子副本（{@link #withoutOwnedLore}）。带有自定义模型数据或其他命名空间
 * PDC 的第三方物品不会被改动，这是避免覆盖其它插件物品提示的边界条件。</p>
 */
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
        if (stack == null || stack.getType().isAir()) {
            return false;
        }

        CropRule rule = this.settings.seeds().get(stack.getType());
        if (rule == null) {
            return false;
        }

        ItemMeta meta = stack.getItemMeta();
        if (meta == null || this.isForeignCustomItem(meta)) {
            return false;
        }

        PersistentDataContainer data = meta.getPersistentDataContainer();
        List<String> lore = meta.hasLore() ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
        this.removeOwnedLines(lore, data);
        String seasons = rule.allowedSeasons().size() == Season.values().length
                ? this.lang.text("crop.lore.any_season")
                : this.lang.text("crop.lore.grows_in", Map.of("seasons", rule.allowedSeasons().stream()
                        .map(season -> this.lang.text("season." + season.name()))
                        .collect(Collectors.joining(this.lang.text("crop.lore.separator")))));
        String greenhouseLight = this.lang.text("crop.lore.greenhouse_light", Map.of("light", rule.requiredLight()));
        String undergroundLight = this.lang.text("crop.lore.underground_light", Map.of("light", rule.undergroundLight()));
        lore.add(seasons);
        lore.add(greenhouseLight);
        lore.add(undergroundLight);
        meta.setLore(lore);
        data.set(this.marker, PersistentDataType.BYTE, (byte) 1);
        data.set(this.firstLine, PersistentDataType.STRING, plain(seasons));
        data.set(this.secondLine, PersistentDataType.STRING, plain(greenhouseLight));
        data.set(this.thirdLine, PersistentDataType.STRING, plain(undergroundLight));
        stack.setItemMeta(meta);
        return true;
    }

    boolean stripOwnedLore(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }

        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }

        PersistentDataContainer data = meta.getPersistentDataContainer();
        if (!data.has(this.marker, PersistentDataType.BYTE)) {
            return false;
        }

        List<String> lore = meta.hasLore() ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
        this.removeOwnedLines(lore, data);
        meta.setLore(lore.isEmpty() ? null : lore);
        data.remove(this.marker);
        data.remove(this.firstLine);
        data.remove(this.secondLine);
        data.remove(this.thirdLine);
        stack.setItemMeta(meta);
        return true;
    }

    boolean isSeed(Material material) {
        return this.settings.seeds().containsKey(material);
    }

    /** 只在副本上移除本插件加的季节提示和标记；无可移除的提示时返回 null。 */
    ItemStack withoutOwnedLore(ItemStack original) {
        if (original == null || !this.isSeed(original.getType())) {
            return null;
        }

        ItemStack copy = original.clone();
        return this.stripOwnedLore(copy) ? copy : null;
    }

    private void removeOwnedLines(List<String> lore, PersistentDataContainer data) {
        String first = data.get(this.firstLine, PersistentDataType.STRING);
        String second = data.get(this.secondLine, PersistentDataType.STRING);
        String third = data.get(this.thirdLine, PersistentDataType.STRING);
        if (first != null || second != null || third != null) {
            lore.removeIf(line -> Objects.equals(plain(line), first) || Objects.equals(plain(line), second) || Objects.equals(plain(line), third));
        }
    }

    private boolean isForeignCustomItem(ItemMeta meta) {
        if (meta.hasCustomModelData()) {
            return true;
        }

        for (NamespacedKey key : meta.getPersistentDataContainer().getKeys()) {
            if (!key.getNamespace().equals(this.marker.getNamespace())) {
                return true;
            }
        }

        return false;
    }

    private static String plain(String value) {
        String plain = ChatColor.stripColor(value);
        return plain == null ? "" : plain;
    }
}
