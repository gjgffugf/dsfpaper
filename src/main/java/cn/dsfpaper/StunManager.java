package cn.dsfpaper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.event.player.PlayerToggleSprintEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

public final class StunManager implements Listener {

    private static final class State {
        Player target;
        Player caster;
        Location lock;
        long until;
        BossBar bar;
    }

    private final DsfPaperPlugin plugin;
    private final Map<UUID, State> states = new HashMap<>();
    private final Map<UUID, Long> cooldown = new HashMap<>();

    StunManager(DsfPaperPlugin plugin) { this.plugin = plugin; }

    void start() {
        new BukkitRunnable() {
            @Override public void run() { tick(); }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    public boolean isStunned(Player p) { return states.containsKey(p.getUniqueId()); }

    /** 命中：锁位置、锁交互、锁指令，仅允许转视角与聊天 */
    public void apply(Player target, Player caster) {
        UUID id = target.getUniqueId();
        if (states.containsKey(id)) return;
        State s = new State();
        s.target = target;
        s.caster = caster;
        s.lock = target.getLocation().clone();
        s.until = System.currentTimeMillis() + (long) (plugin.stunSeconds() * 1000.0);
        s.bar = Bukkit.createBossBar("§6定", BarColor.YELLOW, BarStyle.SOLID);
        s.bar.addPlayer(target);
        states.put(id, s);
        setGravity(target, false);
        plugin.visuals().startOrbit(target, (int) (plugin.stunSeconds() * 20));
        target.sendMessage("§6你被定身符咒锁住了！只能转动视角，可以聊天。");
        target.sendActionBar(Component.text("定").color(NamedTextColor.GOLD));
    }

    private void tick() {
        long now = System.currentTimeMillis();
        Iterator<State> it = states.values().iterator();
        while (it.hasNext()) {
            State s = it.next();
            if (!s.target.isOnline() || now >= s.until) {
                release(s);
                it.remove();
                continue;
            }
            double left = (s.until - now) / 1000.0;
            double progress = Math.max(0.0, Math.min(1.0, left / plugin.stunSeconds()));
            s.bar.setProgress(progress);
            s.bar.setTitle("§6定 §e" + String.format("%.1f", left) + "s");
            // 经验值数字上方（action bar）显示「定」与剩余时间
            s.target.sendActionBar(Component.text("定 ").color(NamedTextColor.GOLD)
                    .append(Component.text(String.format("%.1fs", left)).color(NamedTextColor.YELLOW)));
            drawGoldBorder(s.target, now);
        }
    }

    /** 动态金色边框：沿玩家视野四周循环移动的金色粒子 */
    private void drawGoldBorder(Player p, long now) {
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        Vector right = dir.clone().crossProduct(new Vector(0, 1, 0)).normalize();
        Vector up = right.clone().crossProduct(dir).normalize();
        Vector base = eye.toVector().add(dir.clone().multiply(2.0));
        double t = (now / 45.0) % 4.0;
        double x, y;
        if (t < 1) { x = -1.0 + 2.0 * t; y = -0.55; }
        else if (t < 2) { x = 1.0; y = -0.55 + 1.1 * (t - 1); }
        else if (t < 3) { x = 1.0 - 2.0 * (t - 2); y = 0.55; }
        else { x = -1.0; y = 0.55 - 1.1 * (t - 3); }
        Location point = base.clone().add(right.multiply(x)).add(up.multiply(y))
                .toLocation(p.getWorld());
        p.spawnParticle(Particle.DUST, point, 1, 0, 0, 0, 0,
                new Particle.DustOptions(Color.fromRGB(255, 200, 40), 1.2f));
    }

    private void release(State s) {
        if (s.bar != null) s.bar.removeAll();
        setGravity(s.target, true);
        s.target.sendActionBar(Component.empty());
        plugin.visuals().stopOrbit(s.target);
        s.target.sendMessage("§7定身结束");
    }

    void releaseAll() {
        for (State s : states.values()) release(s);
        states.clear();
    }

    private static void setGravity(Player p, boolean gravity) {
        try {
            Method m = p.getClass().getMethod("setGravity", boolean.class);
            m.invoke(p, gravity);
        } catch (Throwable ignored) { }
    }

    private void cancelIf(Player p, Cancellable e) {
        if (isStunned(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMove(PlayerMoveEvent e) {
        State s = states.get(e.getPlayer().getUniqueId());
        if (s == null) return;
        Location to = e.getTo();
        if (to == null) return;
        Location keep = s.lock.clone();
        keep.setYaw(to.getYaw());
        keep.setPitch(to.getPitch());
        e.setTo(keep); // 位置不动，只保留视角变化；可停在半空
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onTeleport(PlayerTeleportEvent e) {
        if (!isStunned(e.getPlayer())) return;
        // 被定前扔出的末影珍珠落地、传送命令等都不改变位置
        switch (e.getCause()) {
            case ENDER_PEARL, CHORUS_FRUIT, COMMAND, PLUGIN -> e.setCancelled(true);
            default -> { }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        if (isStunned(e.getPlayer())) {
            e.setCancelled(true);
            e.getPlayer().sendMessage("§c定身期间不可使用任何指令（聊天不受影响）");
        }
    }

    @EventHandler public void onInteract(PlayerInteractEvent e) { cancelIf(e.getPlayer(), e); }
    @EventHandler public void onInteractEntity(PlayerInteractEntityEvent e) { cancelIf(e.getPlayer(), e); }
    @EventHandler public void onAnimation(PlayerAnimationEvent e) { cancelIf(e.getPlayer(), e); }
    @EventHandler public void onDrop(PlayerDropItemEvent e) { cancelIf(e.getPlayer(), e); }
    @EventHandler public void onSwap(PlayerSwapHandItemsEvent e) { cancelIf(e.getPlayer(), e); }
    @EventHandler public void onSneak(PlayerToggleSneakEvent e) { cancelIf(e.getPlayer(), e); }
    @EventHandler public void onSprint(PlayerToggleSprintEvent e) { cancelIf(e.getPlayer(), e); }
    @EventHandler public void onHeld(PlayerItemHeldEvent e) { cancelIf(e.getPlayer(), e); }

    /** 普通符咒左键：必消耗一张，命中与否都进入冷却 */
    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.LEFT_CLICK_AIR && e.getAction() != Action.LEFT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        ItemStack item = p.getInventory().getItemInMainHand();
        if (!plugin.items().isStun(item)) return;
        e.setCancelled(true);
        if (isStunned(p)) return;

        long now = System.currentTimeMillis();
        Long cd = cooldown.get(p.getUniqueId());
        if (cd != null && now < cd) {
            p.sendActionBar(Component.text("符咒冷却 " + String.format("%.1f", (cd - now) / 1000.0) + "s")
                    .color(NamedTextColor.GRAY));
            return;
        }

        DsfPaperPlugin.consumeOne(p, item);
        cooldown.put(p.getUniqueId(), now + plugin.stunCooldown() * 1000L);
        p.setCooldown(Material.ENDER_PEARL, plugin.stunCooldown() * 20); // 末影珍珠冷却读条

        Player target = plugin.findAimedPlayer(p, plugin.range(), true);
        Location dest = target != null ? target.getEyeLocation() : plugin.rayEnd(p,
                Math.min(plugin.range(), plugin.stripSpeed())); // 未命中时飞 1 秒后散去
        plugin.visuals().launchStrips(p, dest, () -> {
            if (target != null && target.isOnline()) apply(target, p);
        });
    }
}
