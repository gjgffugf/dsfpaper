package cn.dsfpaper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.HashSet;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.UUID;

public final class TrackingManager implements Listener {

    private final DsfPaperPlugin plugin;
    private final Set<UUID> enabled = new HashSet<>();
    private final Map<UUID, UUID> current = new HashMap<>();
    /** 只管追踪符咒自己的冷却，与普通符咒互不干扰 */
    private final Map<UUID, Long> cooldown = new HashMap<>();

    TrackingManager(DsfPaperPlugin plugin) { this.plugin = plugin; }

    void start() {
        new BukkitRunnable() {
            @Override public void run() { tick(); }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    /** 追踪指标开关（客户端 mod 的 V 键通道 / 命令共用；不监听其它按键） */
    void toggle(Player p) {
        if (enabled.remove(p.getUniqueId())) {
            current.remove(p.getUniqueId());
            plugin.visuals().setArrowTarget(p, null);
            p.sendMessage("§7追踪指标已关闭");
        } else {
            enabled.add(p.getUniqueId());
            p.sendMessage("§6追踪指标已开启：准星附近最近的生物头顶显示向下箭头，左键发射自动追踪符咒");
        }
    }

    public LivingEntity currentTarget(Player p) {
        UUID id = current.get(p.getUniqueId());
        if (id == null) return null;
        org.bukkit.entity.Entity e = Bukkit.getEntity(id);
        return e instanceof LivingEntity le ? le : null;
    }

    private void tick() {
        for (UUID id : new HashSet<>(enabled)) {
            Player p = Bukkit.getPlayer(id);
            if (p == null || !p.isOnline()) { enabled.remove(id); continue; }
            LivingEntity best = findScreenTarget(p);
            if (best == null) {
                current.remove(id);
                plugin.visuals().setArrowTarget(p, null);
            } else {
                current.put(id, best.getUniqueId());
                plugin.visuals().setArrowTarget(p, best);
            }
        }
    }

    /**
     * 准心附近（视锥内、无方块遮挡）的玩家或生物中，优先选离玩家最近的。
     * 箭头放大 3 倍 + 金色光柱，远处也看得清。
     */
    private LivingEntity findScreenTarget(Player viewer) {
        Location eye = viewer.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        LivingEntity best = null;
        double bestDist = Double.MAX_VALUE;
        for (LivingEntity t : viewer.getWorld().getLivingEntities()) {
            if (t.equals(viewer) || !t.isValid()) continue;
            Vector delta = t.getEyeLocation().toVector().subtract(eye.toVector());
            double dist = delta.length();
            if (dist > plugin.range() || dist < 0.001) continue;
            if (dir.dot(delta.clone().normalize()) < 0.80) continue; // 准心附近视锥
            if (plugin.blockedBefore(eye, dir, dist, plugin.range())) continue;
            if (dist < bestDist) { bestDist = dist; best = t; }
        }
        return best;
    }

    /** 追踪符咒左键：必消耗一张，发射自动追踪符咒，独立冷却 15 秒 */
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
        // 用末影之眼读条，避免覆盖普通符咒的末影珍珠读条（两套冷却互不干扰）
        p.setCooldown(Material.ENDER_EYE, plugin.trackCooldown() * 20);

        LivingEntity target = currentTarget(p);
        plugin.visuals().launchHoming(p, target, () -> {
            if (target != null && target.isValid()) plugin.stun().apply(target, p, plugin.trackStunSeconds());
        });
        if (target != null) p.sendMessage("§6符咒已发射，自动追踪 §e" + target.getName());
    }
}
