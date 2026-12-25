package cn.dsfpaper;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.lang.reflect.Method;
import java.util.List;

/** 本质物品 id 均为 minecraft:paper，仅靠 PDC 与模型组件区分，不影响原版纸的用途 */
public final class TalismanItems {

    static final int CMD_STUN = 1001;
    static final int CMD_TRACK = 1002;
    static final int CMD_STRIP = 1003;
    static final int CMD_ARROW = 1004;

    private final DsfPaperPlugin plugin;

    TalismanItems(DsfPaperPlugin plugin) { this.plugin = plugin; }

    public ItemStack createStun() {
        return build("stun", "§6定身符咒",
                List.of("§7左键掷出六张黄符，定住准星玩家 7 秒", "§8DsfPaper"),
                CMD_STUN, "stun_talisman");
    }

    public ItemStack createTrack() {
        return build("track", "§6追踪 · 定身符咒",
                List.of("§7开启追踪指标后左键，自动追踪目标", "§8DsfPaper"),
                CMD_TRACK, "track_talisman");
    }

    /** 飞行/环绕用的长黄符（不会进入玩家背包） */
    ItemStack stripItem() {
        return build("strip", "§6黄符", List.of(), CMD_STRIP, "long_talisman");
    }

    /** 追踪指标：目标头顶的向下箭头 */
    ItemStack arrowItem() {
        return build("arrow", "§6追踪指标", List.of(), CMD_ARROW, "track_arrow");
    }

    private ItemStack build(String type, String name, List<String> lore, int cmd, String model) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return item;
        meta.setDisplayName(name);
        if (!lore.isEmpty()) meta.setLore(lore);
        meta.setCustomModelData(cmd);
        meta.getPersistentDataContainer().set(plugin.typeKey(), PersistentDataType.STRING, type);
        item.setItemMeta(meta);
        applyItemModel(item, model);
        return item;
    }

    /** 1.21.4+ 的 item_model 组件；旧版本自动回退到 custom_model_data */
    private static void applyItemModel(ItemStack item, String model) {
        try {
            Method m = ItemStack.class.getMethod("setItemModel", NamespacedKey.class);
            m.invoke(item, new NamespacedKey("dsfpaper", model));
        } catch (Throwable ignored) {
            // 老版本由资源包的 custom_model_data 覆盖表提供模型
        }
    }

    public String typeOf(ItemStack item) {
        if (item == null || item.getType() != Material.PAPER) return null;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return null;
        return meta.getPersistentDataContainer().get(plugin.typeKey(), PersistentDataType.STRING);
    }

    public boolean isStun(ItemStack item) { return "stun".equals(typeOf(item)); }
    public boolean isTrack(ItemStack item) { return "track".equals(typeOf(item)); }
}
