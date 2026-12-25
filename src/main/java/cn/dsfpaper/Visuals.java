package cn.dsfpaper;

import org.bukkit.Bukkit;
import org.bukkit.entity.EntityType;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 全部视觉均由 ItemDisplay 实体实现，不改动玩家背包 */
public final class Visuals {

    private static final class StripFlight {
        final List<ItemDisplay> strips = new ArrayList<>();
        Location start;
        Vector dir;
        double total, traveled, perTick;
        Runnable onHit;
        int phase; // 0 飞行 1 渐隐
        int fadeIndex, fadeWait;
    }

    private static final class Orbit {
        LivingEntity target;
        final List<ItemDisplay> rings = new ArrayList<>();
        int ticksLeft;
        double angle;
    }

    private static final class Homing {
        ItemDisplay display;
        Player target;
        Location lastKnown;
        Runnable onHit;
        double perTick;
        int ticks;
    }

    private final DsfPaperPlugin plugin;
    private final List<StripFlight> flights = new ArrayList<>();
    private final List<Orbit> orbits = new ArrayList<>();
    private final List<Homing> homings = new ArrayList<>();
    private final Map<UUID, UUID> arrowTargets = new HashMap<>();
    private final Map<UUID, ItemDisplay> arrows = new HashMap<>();
    private BukkitRunnable task;

    Visuals(DsfPaperPlugin plugin) { this.plugin = plugin; }

    void start() {
        task = new BukkitRunnable() {
            @Override public void run() {
                try { tick(); } catch (Throwable t) { plugin.getLogger().warning("视觉刷新异常: " + t); }
            }
        };
        task.runTaskTimer(plugin, 0L, 1L);
    }

    private ItemDisplay spawnDisplay(Location loc, ItemStack item) {
        Entity e = loc.getWorld().spawnEntity(loc, EntityType.ITEM_DISPLAY);
        ItemDisplay d = (ItemDisplay) e;
        d.setPersistent(false);
        d.setItemStack(item);
        return d;
    }

    private static void spin(ItemDisplay d, float radians, float scale) {
        try {
            d.setTransformation(new Transformation(
                    new Vector3f(0, 0, 0),
                    new Quaternionf().rotateY(radians),
                    new Vector3f(scale, scale, scale),
                    new Quaternionf()));
        } catch (Throwable ignored) { }
    }

    /** 六张长黄符边旋转边飞向准星/目标位置，命中后从使用者位置按顺序渐隐 */
    void launchStrips(Player caster, Location end, Runnable onHit) {
        Location start = caster.getEyeLocation();
        Vector delta = end.clone().toVector().subtract(start.toVector());
        double total = delta.length();
        if (total < 0.5) { if (onHit != null) onHit.run(); return; }
        StripFlight f = new StripFlight();
        f.start = start.clone();
        f.dir = delta.normalize();
        f.total = total;
        f.perTick = plugin.stripSpeed() / 20.0;
        f.onHit = onHit;
        ItemStack strip = plugin.items().stripItem();
        for (int i = 0; i < 6; i++) {
            f.strips.add(spawnDisplay(start.clone().add(f.dir.clone().multiply(-i * 0.45)), strip));
        }
        flights.add(f);
    }

    /** 追踪符咒：一张符咒自动追踪，可穿墙，目标瞬移后立即改向 */
    void launchHoming(Player caster, Player target, Runnable onHit) {
        Location start = caster.getEyeLocation();
        Homing h = new Homing();
        h.display = spawnDisplay(start, plugin.items().createTrack());
        h.target = target;
        h.lastKnown = target != null ? target.getEyeLocation() : plugin.rayEnd(caster, plugin.range());
        h.onHit = onHit;
        h.perTick = plugin.stripSpeed() / 20.0;
        homings.add(h);
    }

    /** 命中后目标周围环绕 10 张黄符 */
    void startOrbit(LivingEntity target, int ticks) {
        stopOrbit(target);
        Orbit o = new Orbit();
        o.target = target;
        o.ticksLeft = ticks;
        ItemStack strip = plugin.items().stripItem();
        for (int i = 0; i < 10; i++) o.rings.add(spawnDisplay(target.getLocation(), strip));
        orbits.add(o);
    }

    void stopOrbit(LivingEntity target) {
        Iterator<Orbit> it = orbits.iterator();
        while (it.hasNext()) {
            Orbit o = it.next();
            if (!o.target.getUniqueId().equals(target.getUniqueId())) continue;
            for (ItemDisplay d : o.rings) d.remove();
            it.remove();
        }
    }

    /** 让指示箭头只出现在开启追踪指标的玩家屏幕上 */
    private void makeViewerOnly(ItemDisplay display, Player viewer) {
        try {
            Method m = display.getClass().getMethod("setVisibleByDefault", boolean.class);
            m.invoke(display, false);
        } catch (Throwable ignored) { }
        try {
            Method m = viewer.getClass().getMethod("showEntity", Plugin.class, Entity.class);
            m.invoke(viewer, plugin, display);
        } catch (Throwable ignored) { }
    }

    /** 目标头顶的向下箭头；传 null 移除 */
    void setArrowTarget(Player viewer, Player target) {
        UUID id = viewer.getUniqueId();
        if (target == null) {
            arrowTargets.remove(id);
            ItemDisplay old = arrows.remove(id);
            if (old != null) old.remove();
        } else {
            arrowTargets.put(id, target.getUniqueId());
        }
    }

    private void tick() {
        tickStrips();
        tickOrbits();
        tickHomings();
        tickArrows();
    }

    private void tickStrips() {
        Iterator<StripFlight> it = flights.iterator();
        while (it.hasNext()) {
            StripFlight f = it.next();
            if (f.phase == 0) {
                f.traveled += f.perTick;
                for (int i = 0; i < f.strips.size(); i++) {
                    double d = Math.max(0, Math.min(f.total, f.traveled - i * 0.45));
                    ItemDisplay disp = f.strips.get(i);
                    disp.teleport(f.start.clone().add(f.dir.clone().multiply(d)));
                    spin(disp, (float) (System.currentTimeMillis() / 90.0 + i * 0.6), 1.0f);
                }
                if (f.traveled >= f.total) {
                    if (f.onHit != null) f.onHit.run();
                    f.phase = 1;
                    for (int i = 0; i < f.strips.size(); i++) {
                        f.strips.get(i).teleport(
                                f.start.clone().add(f.dir.clone().multiply(f.total * (i + 1) / 7.0)));
                    }
                }
            } else {
                if (++f.fadeWait % 4 == 0) {
                    if (f.fadeIndex < f.strips.size()) {
                        ItemDisplay d = f.strips.get(f.fadeIndex++);
                        Location loc = d.getLocation();
                        loc.getWorld().spawnParticle(Particle.END_ROD, loc, 6,
                                0.15, 0.15, 0.15, 0.02);
                        d.remove();
                    } else {
                        it.remove();
                    }
                }
            }
        }
    }

    private void tickOrbits() {
        Iterator<Orbit> it = orbits.iterator();
        while (it.hasNext()) {
            Orbit o = it.next();
            if (--o.ticksLeft <= 0 || !o.target.isValid()) {
                for (ItemDisplay d : o.rings) d.remove();
                it.remove();
                continue;
            }
            for (int i = 0; i < o.rings.size(); i++) {
                double a = o.angle + i * (Math.PI * 2 / o.rings.size());
                Location loc = o.target.getLocation().clone().add(
                        Math.cos(a) * 1.3, 0.9 + Math.sin(a * 2) * 0.25, Math.sin(a) * 1.3);
                o.rings.get(i).teleport(loc);
                spin(o.rings.get(i), (float) a, 1.0f);
            }
            o.angle += 0.16;
        }
    }

    private void tickHomings() {
        Iterator<Homing> it = homings.iterator();
        while (it.hasNext()) {
            Homing h = it.next();
            Location cur = h.display.getLocation();
            Location dest;
            if (h.target != null && h.target.isOnline()) {
                dest = h.target.getEyeLocation();
                h.lastKnown = dest.clone(); // 跟随瞬移
            } else {
                dest = h.lastKnown;
            }
            if (dest == null || dest.getWorld() == null || dest.getWorld() != cur.getWorld()) {
                h.display.remove(); it.remove(); continue;
            }
            Vector v = dest.clone().toVector().subtract(cur.toVector());
            if (v.length() < 1.3) {
                if (h.onHit != null) h.onHit.run();
                h.display.remove(); it.remove(); continue;
            }
            h.display.teleport(cur.clone().add(v.normalize().multiply(h.perTick)));
            spin(h.display, (float) (h.ticks * 0.35), 1.0f);
            if (++h.ticks > 220) { h.display.remove(); it.remove(); }
        }
    }

    private void tickArrows() {
        for (Map.Entry<UUID, UUID> entry : new HashMap<>(arrowTargets).entrySet()) {
            UUID viewerId = entry.getKey();
            Player viewer = Bukkit.getPlayer(viewerId);
            Player target = Bukkit.getPlayer(entry.getValue());
            ItemDisplay arrow = arrows.get(viewerId);
            if (viewer == null || !viewer.isOnline() || target == null || !target.isOnline()
                    || target.getWorld() != viewer.getWorld()) {
                if (arrow != null) { arrow.remove(); arrows.remove(viewerId); }
                continue;
            }
            if (arrow == null || arrow.isDead()) {
                arrow = spawnDisplay(target.getLocation().add(0, 1.9, 0), plugin.items().arrowItem());
                makeViewerOnly(arrow, viewer);
                arrows.put(viewerId, arrow);
            }
            double bob = Math.sin(System.currentTimeMillis() / 200.0) * 0.12;
            arrow.teleport(target.getLocation().clone().add(0, 1.9 + bob, 0));
            spin(arrow, (float) (System.currentTimeMillis() / 400.0), 1.0f);
        }
    }

    void cleanup() {
        if (task != null) task.cancel();
        for (StripFlight f : flights) for (ItemDisplay d : f.strips) d.remove();
        for (Orbit o : orbits) for (ItemDisplay d : o.rings) d.remove();
        for (Homing h : homings) h.display.remove();
        for (ItemDisplay d : arrows.values()) d.remove();
        flights.clear(); orbits.clear(); homings.clear(); arrows.clear(); arrowTargets.clear();
    }
}
