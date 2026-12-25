package cn.dsfpaper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class TrackingManager implements Listener {

    private final DsfPaperPlugin plugin;
    private final Set<UUID> enabled = new HashSet<>();
    private final Map<UUID, UUID> current = new HashMap<>();
    private final Map<UUID, Long> cooldown = new HashMap<>();

    TrackingManager(DsfPaperPlugin plugin) { this.plugin = plugin; }

    void start() {
        new BukkitRunnable() {
            @Override public void run() { tick(); }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    /** 追踪指标开关（V 键插件通道 / F 键兜底 / 命令共用） */
    void toggle(Player p) {
        if (enabled.remove(p.getUniqueId())) {
            current.remove(p.getUniqueId());
            plugin.visuals().setArrowTarget(p, null);
            p.sendMessage("§7追踪指标已关闭");
        } else {
            enabled.add(p.getUniqueId());
            p.sendMessage("§6追踪指标已开启：屏幕内玩家头顶显示向下箭头，左键发射自动追踪符咒");
        }
    }

    public Player currentTarget(Player p) {
        UUID id = current.get(p.getUniqueId());
        return id == null ? null : Bukkit.getPlayer(id);
    }

    /** F 键兜底：服务端无法直接监听 V 键，客户端 Mod 可发 dsfpaper:track 通道 */
    @EventHandler(priority = EventPriority.HIGH)
    public void onSwap(PlayerSwapHandItemsEvent e) {
        Player p = e.getPlayer();
        if (plugin.stun().isStunned(p)) return;
        if (!plugin.items().isTrack(p.getInventory().getItemInMainHand())) return;
        e.setCancelled(true);
        toggle(p);
    }

    private void tick() {
        for (UUID id : new HashSet<>(enabled)) {
            Player p = Bukkit.getPlayer(id);
            if (p == null || !p.isOnline()) { enabled.remove(id); continue; }
            Player best = findScreenTarget(p);
            if (best == null) {
                current.remove(id);
                plugin.visuals().setArrowTarget(p, null);
            } else {
                current.put(id, best.getUniqueId());
                plugin.visuals().setArrowTarget(p, best);
            }
        }
    }

    /** 屏幕内、无方块遮挡、离准星最近（角度最小）的玩家 */
    private Player findScreenTarget(Player viewer) {
        Location eye = viewer.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        Player best = null;
        double bestDot = 0.6; // 约 53° 视锥内
        for (Player t : viewer.getWorld().getPlayers()) {
            if (t.equals(viewer) || !t.isOnline()) continue;
            Vector delta = t.getEyeLocation().toVector().subtract(eye.toVector());
            double dist = delta.length();
            if (dist > plugin.range() || dist < 0.001) continue;
            double dot = dir.dot(delta.clone().normalize());
            if (dot <= bestDot) continue;
            if (plugin.blockedBefore(eye, dir, dist, plugin.range())) continue;
            bestDot = dot;
            best = t;
        }
        return best;
    }

    /** 追踪符咒左键：必消耗一张，发射自动追踪符咒，冷却 14 秒 */
    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.LEFT_CLICK_AIR && e.getAction() != Action.LEFT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        ItemStack item = p.getInventory().getItemInMainHand();
        if (!plugin.items().isTrack(item)) return;
        e.setCancelled(true);
        if (plugin.stun().isStunned(p)) return;

        long now = System.currentTimeMillis();
        Long cd = cooldown.get(p.getUniqueId());
        if (cd != null && now < cd) {
            p.sendActionBar(Component.text("追踪符咒冷却 " + String.format("%.1f", (cd - now) / 1000.0) + "s")
                    .color(NamedTextColor.GRAY));
            return;
        }

        DsfPaperPlugin.consumeOne(p, item);
        cooldown.put(p.getUniqueId(), now + plugin.trackCooldown() * 1000L);
        p.setCooldown(Material.ENDER_PEARL, plugin.trackCooldown() * 20);

        Player target = currentTarget(p);
        plugin.visuals().launchHoming(p, target, () -> {
            if (target != null && target.isOnline()) plugin.stun().apply(target, p);
        });
        if (target != null) p.sendMessage("§6符咒已发射，自动追踪 §e" + target.getName());
    }
}
