package cn.dsfpaper;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;

import java.util.Arrays;

/** 全部使用 ExactChoice，保证只有普通纸/缓慢药水/忠诚附魔书能参与合成 */
public final class Recipes {

    // 四个边中格在 3x3 中的坐标：上中、左中、右中、下中
    private static final int[][] EDGE = {{0, 1}, {1, 0}, {1, 2}, {2, 1}};

    private final DsfPaperPlugin plugin;

    Recipes(DsfPaperPlugin plugin) { this.plugin = plugin; }

    void register() {
        ItemStack slow = slowPotion();
        ItemStack book = loyaltyBook();
        RecipeChoice slowC = new RecipeChoice.ExactChoice(slow);
        RecipeChoice bookC = new RecipeChoice.ExactChoice(book);
        RecipeChoice paperC = new RecipeChoice.ExactChoice(new ItemStack(Material.PAPER));

        // 定身符咒：四角金锭、中间纸、四个边中格任选一格放 1 瓶缓慢药水
        for (int i = 0; i < 4; i++) {
            char[] edges = blankEdges();
            edges[i] = 'S';
            addShaped("stun_" + i, shapeFor(edges), plugin.items().createStun(), slowC, bookC, paperC);
        }

        // 追踪符咒：四角金锭、中间纸、四个边中格里无序摆放缓慢药水与忠诚附魔书
        int n = 0;
        for (int s = 0; s < 4; s++) {
            for (int l = 0; l < 4; l++) {
                if (s == l) continue;
                char[] edges = blankEdges();
                edges[s] = 'S';
                edges[l] = 'L';
                addShaped("track_" + (n++), shapeFor(edges), plugin.items().createTrack(), slowC, bookC, paperC);
            }
        }

        // 升级：普通符咒 + 忠诚附魔书（无序摆放）
        ShapelessRecipe upgrade = new ShapelessRecipe(
                new NamespacedKey(plugin, "track_upgrade"), plugin.items().createTrack());
        upgrade.addIngredient(new RecipeChoice.ExactChoice(plugin.items().createStun()));
        upgrade.addIngredient(bookC);
        Bukkit.addRecipe(upgrade);

        plugin.getLogger().info("已注册 " + (4 + n) + " 个有序配方 + 1 个无序升级配方");
    }

    private static char[] blankEdges() {
        char[] c = new char[4];
        Arrays.fill(c, ' ');
        return c;
    }

    private static String[] shapeFor(char[] edges) {
        char[][] grid = new char[3][3];
        for (char[] row : grid) Arrays.fill(row, ' ');
        grid[0][0] = 'G'; grid[0][2] = 'G';
        grid[2][0] = 'G'; grid[2][2] = 'G';
        grid[1][1] = 'P';
        for (int i = 0; i < 4; i++) grid[EDGE[i][0]][EDGE[i][1]] = edges[i];
        return new String[]{new String(grid[0]), new String(grid[1]), new String(grid[2])};
    }

    private void addShaped(String key, String[] shape, ItemStack result,
                           RecipeChoice slow, RecipeChoice book, RecipeChoice paper) {
        ShapedRecipe recipe = new ShapedRecipe(new NamespacedKey(plugin, key), result);
        recipe.shape(shape);
        recipe.setIngredient('G', Material.GOLD_INGOT);
        recipe.setIngredient('P', paper);
        String joined = String.join("", shape);
        if (joined.indexOf('S') >= 0) recipe.setIngredient('S', slow);
        if (joined.indexOf('L') >= 0) recipe.setIngredient('L', book);
        Bukkit.addRecipe(recipe);
    }

    private static ItemStack slowPotion() {
        ItemStack potion = new ItemStack(Material.POTION);
        PotionMeta meta = (PotionMeta) potion.getItemMeta();
        if (meta != null) {
            meta.setBasePotionType(PotionType.SLOWNESS);
            potion.setItemMeta(meta);
        }
        return potion;
    }

    private static ItemStack loyaltyBook() {
        ItemStack item = new ItemStack(Material.ENCHANTED_BOOK);
        EnchantmentStorageMeta meta = (EnchantmentStorageMeta) item.getItemMeta();
        if (meta != null) {
            try {
                Enchantment loyalty = RegistryAccess.registryAccess()
                        .getRegistry(RegistryKey.ENCHANTMENT)
                        .get(NamespacedKey.minecraft("loyalty"));
                if (loyalty != null) meta.addStoredEnchant(loyalty, 1, true);
            } catch (Throwable ignored) {
                // 极旧 API 回退：仍生成一本附魔书，ExactChoice 按物品匹配
            }
            item.setItemMeta(meta);
        }
        return item;
    }
}
