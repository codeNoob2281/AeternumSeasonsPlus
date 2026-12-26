package kinkin.aeternum.legacy.food;

import kinkin.aeternum.AeternumSeasonsPlugin;
import kinkin.aeternum.lang.LanguageManager;
import kinkin.aeternum.util.BookPaginator;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.loot.LootTable;
import org.bukkit.Sound;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 食物配方书掉落监听器（Food Recipe Book Loot）。
 *
 * <p>监听 {@link LootGenerateEvent}：当战利品表为村庄、废弃矿井、林地府邸或要塞宝箱时，
 * 按各自概率向战利品中加入一本“食物配方书”。配方书的标题、作者与各页内容均通过
 * {@link LanguageManager} 按玩家语言本地化，并借助 {@link BookPaginator} 自动分页。</p>
 *
 * <p>依赖 {@link VillageFoodLoot} 判定村庄宝箱。</p>
 *
 * <p>玩家右键手中的食物配方书时，直接打开 {@code /season farming guide} 的作物指南界面。</p>
 */
public final class FoodRecipeBookLoot implements Listener {
    private final AeternumSeasonsPlugin plugin;
    private final LanguageManager lang;
    private final NamespacedKey bookKey;

    public FoodRecipeBookLoot(AeternumSeasonsPlugin plugin, LanguageManager lang) {
        super();
        this.plugin = plugin;
        this.lang = lang;
        this.bookKey = new NamespacedKey(plugin, "food_recipe_book");
    }

    /**
     * 把本监听器注册到 Bukkit 事件系统。
     */
    public void register() {
        Bukkit.getPluginManager().registerEvents(this, this.plugin);
    }

    /**
     * 从 Bukkit 事件系统注销本监听器的全部处理器。
     */
    public void unregister() {
        HandlerList.unregisterAll(this);
    }

    /**
     * 按玩家语言翻译；玩家为 null 时退回服务端默认语言。
     */
    private String trPlayerOrServer(Player player, String key) {
        return player != null ? this.lang.tr(player, key) : this.lang.trServer(key);
    }

    /**
     * 判断字符串是否为 null 或空串。
     */
    private boolean isNullOrEmpty(String text) {
        return text == null || text.isEmpty();
    }

    /**
     * 为分页器规整文本：按行拆分，把空白行替换为颜色重置符 {@code §r} 后再拼接，
     * 避免分页时空行被丢弃。
     */
    private String normalizeForPaginator(String text) {
        if (text == null) {
            return null;
        } else {
            String[] lines = text.split("\n", -1);
            StringBuilder builder = new StringBuilder();

            for (int lineIndex = 0; lineIndex < lines.length; ++lineIndex) {
                String line = lines[lineIndex];
                if (line.trim().isEmpty()) {
                    line = "§r";
                }

                builder.append(line);
                if (lineIndex < lines.length - 1) {
                    builder.append('\n');
                }
            }

            return builder.toString();
        }
    }

    /**
     * 按玩家语言构建一本已分页的成书配方书。
     *
     * @param player 目标玩家，可为 {@code null}（此时使用服务端默认语言）
     * @return 构建好的成书；若无法取得书籍 meta 则返回未修改的书本物品
     */
    private ItemStack buildRecipeBook(Player player) {
        ItemStack book = new ItemStack(Material.WRITTEN_BOOK);
        BookMeta meta = (BookMeta) book.getItemMeta();
        if (meta == null) {
            return book;
        } else {
            String base = "guide_food.";
            meta.setTitle(this.trPlayerOrServer(player, base + "title"));
            meta.setAuthor(this.trPlayerOrServer(player, base + "author"));
            // 22002: 材质包中的食物配方书专用封面
            meta.setCustomModelData(22002);
            meta.getPersistentDataContainer().set(this.bookKey, PersistentDataType.BYTE, (byte) 1);
            BookPaginator paginator = new BookPaginator();
            String page1 = this.normalizeForPaginator(this.trPlayerOrServer(player, base + "page1"));
            String page2 = this.normalizeForPaginator(this.trPlayerOrServer(player, base + "page2"));
            String page3 = this.normalizeForPaginator(this.trPlayerOrServer(player, base + "page3"));
            String page4 = this.normalizeForPaginator(this.trPlayerOrServer(player, base + "page4"));
            String page5 = this.normalizeForPaginator(this.trPlayerOrServer(player, base + "page5"));
            if (!this.isNullOrEmpty(page1)) {
                paginator.addText(page1);
                paginator.newPage();
            }

            if (!this.isNullOrEmpty(page2)) {
                paginator.addText(page2);
                paginator.newPage();
            }

            if (!this.isNullOrEmpty(page3)) {
                paginator.addText(page3);
                paginator.newPage();
            }

            if (!this.isNullOrEmpty(page4)) {
                paginator.addText(page4);
                paginator.newPage();
            }

            if (!this.isNullOrEmpty(page5)) {
                paginator.addText(page5);
            }

            List<String> pages = paginator.build();
            if (!pages.isEmpty()) {
                meta.setPages(pages);
            }

            book.setItemMeta(meta);
            return book;
        }
    }

    /**
     * 监听战利品生成事件：依据战利品表类型决定是否额外加入一本食物配方书。
     *
     * <p>村庄、废弃矿井、林地府邸、要塞宝箱各有不同的掉落概率；若开箱者是玩家，
     * 则用其语言构建书籍内容。</p>
     */
    @EventHandler
    public void onLootGenerate(LootGenerateEvent e) {
        LootTable table = e.getLootTable();
        if (table != null) {
            NamespacedKey key = table.getKey();
            if (key != null) {
                String path = key.getKey();
                List<ItemStack> loot = e.getLoot();
                Random random = ThreadLocalRandom.current();
                Entity sourceEntity = e.getEntity();
                Player playerOrNull;
                if (sourceEntity instanceof Player) {
                    Player player = (Player) sourceEntity;
                    playerOrNull = player;
                } else {
                    playerOrNull = null;
                }

                Player looter = playerOrNull;
                boolean isVillage = VillageFoodLoot.matches(key);
                boolean isMineshaft = "chests/abandoned_mineshaft".equals(path);
                boolean isMansion = "chests/woodland_mansion".equals(path);
                boolean isStronghold = path.startsWith("chests/stronghold_");
                if (isVillage || isMineshaft || isMansion || isStronghold) {
                    double bookChance;
                    if (isVillage) {
                        bookChance = 0.15;
                    } else if (isMineshaft) {
                        bookChance = (double) 0.25F;
                    } else if (isMansion) {
                        bookChance = 0.3;
                    } else {
                        bookChance = 0.4;
                    }

                    if (random.nextDouble() < bookChance) {
                        loot.add(this.buildRecipeBook(looter));
                    }

                }
            }
        }
    }

    /**
     * 立即发放食物配方书：优先放入背包，放不下则掉落在玩家脚下。
     * 用于 /seasonguide food 主动索取，不依赖战利品箱随机掉落。
     */
    public boolean giveGuideNow(Player player) {
        ItemStack book = this.buildRecipeBook(player);
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(book);
        if (!leftover.isEmpty()) {
            player.getWorld().dropItemNaturally(player.getLocation(), book);
        }
        player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0F, 1.1F);
        return true;
    }

    /**
     * 右键食物配方书：直接打开 /season farming guide 的作物指南界面。
     */
    @EventHandler
    public void onUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }

        if (!this.isFoodRecipeBook(event.getItem())) {
            return;
        }

        event.setCancelled(true);
        if (this.plugin.getFarming() != null) {
            this.plugin.getFarming().openGuide(event.getPlayer(), () -> event.getPlayer().performCommand("seasonguide"));
        }
    }

    /**
     * 是否为食物配方书：优先看 PDC 标记；兼容旧版本已发放、只有 22002 模型的成书。
     */
    private boolean isFoodRecipeBook(ItemStack item) {
        if (item == null || item.getType() != Material.WRITTEN_BOOK || !item.hasItemMeta()) {
            return false;
        }

        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return false;
        }

        if (meta.getPersistentDataContainer().has(this.bookKey, PersistentDataType.BYTE)) {
            return true;
        }

        return meta.hasCustomModelData() && meta.getCustomModelData() == 22002;
    }
}
