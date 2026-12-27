package cn.dsfpaper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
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

/**
 * 仙逆风金色环绕特效：旋转金环随光核飞行、命中后 3D 球面长黄符环绕（可见的旋转动画），
 * 粒子只作少量点缀；被定生物头顶用 TextDisplay 显示倒计时（切换数字无残留）。
 */
public final class Visuals {

    private static final Particle.DustOptions GOLD =
            new Particle.DustOptions(Color.fromRGB(255, 200, 40), 1.6f);
    private static final Particle.DustOptions GOLD_BRIGHT =
            new Particle.DustOptions(Color.fromRGB(255, 235, 120), 2.2f);

    /** 沿路径推进的金色能量团（普通符咒 / 追踪符咒共用） */
    private static final class Beam {
        Player caster;
        org.bukkit.World world;
        Location start, cur;
        Vector dir;
        double total, traveled, perTick;
        LivingEntity target;
        Location lastKnown;
        Runnable onHit;
        int phase, fadeWait, fadeIndex, ticks;
        double spin;
        final List<ItemDisplay> halo = new ArrayList<>(); // 发射旋转金环
    }

    /** 3D 球面环绕：10 张长黄符按黄金角分布并整体旋转 */
    private static final class Sphere {
        LivingEntity target;
        final List<ItemDisplay> rings = new ArrayList<>();
        int ticksLeft;
        double phase;
    }

    private static final class Arrow {
        UUID viewer;
        LivingEntity target;
        ItemDisplay display;
    }

    private static final class Timer {
        LivingEntity target;
        TextDisplay display;
        long until;
    }

    /** 生物在定身结束爆炸中死亡：符咒向四周散开 */
    private static final class Scatter {
        Location base;
        final List<ItemDisplay> strips = new ArrayList<>();
        final List<Vector> vel = new ArrayList<>();
        int age;
    }

    private final DsfPaperPlugin plugin;
    private final List<Beam> beams = new ArrayList<>();
    private final List<Sphere> spheres = new ArrayList<>();
    private final Map<UUID, Arrow> arrows = new HashMap<>();
    private final Map<UUID, Timer> timers = new HashMap<>();
    private final List<Scatter> scatters = new ArrayList<>();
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

    // ---------- 音效 ----------

    void playCast(Player caster) {
        Location l = caster.getEyeLocation();
        l.getWorld().playSound(l, Sound.ENTITY_EVOKER_CAST_SPELL, 1.4f, 1.2f);
        l.getWorld().playSound(l, Sound.BLOCK_BEACON_ACTIVATE, 0.8f, 1.6f);
    }

    void playHit(Location l) {
        l.getWorld().playSound(l, Sound.ENTITY_PLAYER_LEVELUP, 1.2f, 1.5f);
        l.getWorld().playSound(l, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 0.7f);
    }

    /** 定身结束的爆开：少量金色粒子 + 爆破音 */
    void playExplode(Location l) {
        l.getWorld().spawnParticle(Particle.DUST, l.clone().add(0, 1, 0), 10,
                0.6, 0.6, 0.6, 0.02, GOLD_BRIGHT);
        l.getWorld().playSound(l, Sound.ENTITY_GENERIC_EXPLODE, 0.9f, 1.4f);
    }

    // ---------- 工具 ----------

    private ItemDisplay spawnItem(Location loc) {
        ItemDisplay d = (ItemDisplay) loc.getWorld().spawnEntity(loc, org.bukkit.entity.EntityType.ITEM_DISPLAY);
        d.setPersistent(false);
        d.setItemStack(plugin.items().stripItem());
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

    /** 少量金色点缀粒子：一个 10 点旋转环 */
    private void goldRing(Location center, Vector dir, double radius, double spin) {
        Vector right = dir.clone().crossProduct(new Vector(0, 1, 0));
        if (right.lengthSquared() < 0.001) right = new Vector(1, 0, 0);
        right.normalize();
        Vector up = right.clone().crossProduct(dir).normalize();
        org.bukkit.World w = center.getWorld();
        for (int i = 0; i < 10; i++) {
            double a = spin + i * Math.PI * 2 / 10;
            Location p = center.clone().add(right.clone().multiply(Math.cos(a) * radius))
                    .add(up.clone().multiply(Math.sin(a) * radius));
            w.spawnParticle(Particle.DUST, p, 1, 0, 0, 0, 0, GOLD);
        }
    }

    /** 命中瞬间：小范围金色球壳 + 金环（粒子数量刻意压低） */
    private void burstFx(Location center, Vector dir) {
        org.bukkit.World w = center.getWorld();
        for (int i = 0; i < 14; i++) {
            double a = i * 2.399963;
            double y = 1 - 2.0 * (i + 0.5) / 14;
            double r = Math.sqrt(Math.max(0, 1 - y * y));
            w.spawnParticle(Particle.DUST,
                    center.clone().add(Math.cos(a) * r * 1.3, y * 1.3, Math.sin(a) * r * 1.3),
                    1, 0, 0, 0, 0, GOLD_BRIGHT);
        }
        goldRing(center, dir, 1.1, 0);
    }

    // ---------- 发射：旋转金环 + 少量粒子 ----------

    void launchStrips(Player caster, Location end, Runnable onHit) {
        Location start = caster.getEyeLocation();
        Vector delta = end.toVector().subtract(start.toVector());
        double total = delta.length();
        if (total < 0.5) { if (onHit != null) onHit.run(); burstFx(end, new Vector(0, 1, 0)); return; }
        Beam b = new Beam();
        b.caster = caster;
        b.world = start.getWorld();
        b.start = start.clone();
        b.cur = start.clone();
        b.dir = delta.normalize();
        b.total = total;
        b.perTick = plugin.stripSpeed() / 20.0;
        b.onHit = onHit;
        for (int i = 0; i < 6; i++) b.halo.add(spawnItem(start));
        beams.add(b);
        playCast(caster);
    }

    void launchHoming(Player caster, LivingEntity target, Runnable onHit) {
        Location start = caster.getEyeLocation();
        Beam b = new Beam();
        b.caster = caster;
        b.world = start.getWorld();
        b.start = start.clone();
        b.cur = start.clone();
        b.dir = caster.getEyeLocation().getDirection().normalize();
        b.target = target;
        b.lastKnown = target != null ? target.getEyeLocation() : plugin.rayEnd(caster, plugin.range());
        if (target == null) b.total = plugin.range();
        b.onHit = onHit;
        b.perTick = plugin.stripSpeed() / 20.0;
        for (int i = 0; i < 6; i++) b.halo.add(spawnItem(start));
        beams.add(b);
        playCast(caster);
    }

    private void clearHalo(Beam b) {
        for (ItemDisplay d : b.halo) d.remove();
        b.halo.clear();
    }

    // ---------- 命中：3D 球面旋转黄符 ----------

    /** 命中后 3D 球面环绕动画（10 张长黄符，黄金角分布并整体旋转），粒子仅点缀 */
    void startSphere(LivingEntity target, int ticks) {
        stopSphere(target);
        Sphere s = new Sphere();
        s.target = target;
        s.ticksLeft = ticks;
        for (int i = 0; i < 10; i++) s.rings.add(spawnItem(target.getLocation()));
        spheres.add(s);
    }

    void stopSphere(LivingEntity target) {
        Iterator<Sphere> it = spheres.iterator();
        while (it.hasNext()) {
            Sphere s = it.next();
            if (!s.target.getUniqueId().equals(target.getUniqueId())) continue;
            for (ItemDisplay d : s.rings) d.remove();
            it.remove();
        }
    }

    private void drawSphere(Sphere s) {
        Location c = s.target.getLocation().clone().add(0, s.target.getHeight() * 0.5, 0);
        double radius = Math.max(1.3, s.target.getHeight() * 0.85);
        Vector dir = new Vector(0, 1, 0);
        for (int i = 0; i < s.rings.size(); i++) {
            double a = i * 2.399963 + s.phase; // 黄金角球面 + 整体旋转
            double y = 1 - 2.0 * (i + 0.5) / s.rings.size();
            double r = Math.sqrt(Math.max(0, 1 - y * y));
            Location p = c.clone().add(Math.cos(a) * r * radius, y * radius, Math.sin(a) * r * radius);
            ItemDisplay d = s.rings.get(i);
            d.teleport(p);
            spin(d, (float) (a * 1.6), 1.0f);
        }
        // 极少量点缀粒子，让旋转轨迹有丝绸感
        goldRing(c, dir, radius, s.phase);
        s.phase += 0.14;
    }

    /** 生物在定身结束爆炸中死亡：符咒向四周散开（替代普通爆点） */
    void scatterTalismans(Location loc) {
        Scatter s = new Scatter();
        s.base = loc.clone().add(0, 0.8, 0);
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI * 2 / 8;
            s.strips.add(spawnItem(s.base.clone()));
            s.vel.add(new Vector(Math.cos(a) * 0.46, 0.18 + (i % 3) * 0.05,
                    Math.sin(a) * 0.46));
        }
        scatters.add(s);
    }

    private void tickScatters() {
        Iterator<Scatter> it = scatters.iterator();
        while (it.hasNext()) {
            Scatter s = it.next();
            s.age++;
            for (int i = 0; i < s.strips.size(); i++) {
                ItemDisplay d = s.strips.get(i);
                d.teleport(s.base.clone().add(s.vel.get(i).clone().multiply(s.age)));
                spin(d, (float) (s.age * 0.3 + i), 1.0f);
            }
            if (s.age >= 9) {
                for (ItemDisplay d : s.strips) d.remove();
                it.remove();
            }
        }
    }

    // ---------- 头顶倒计时（TextDisplay，切换数字无残留） ----------

    void startTimer(LivingEntity target, long until) {
        stopTimer(target);
        Location loc = target.getLocation().add(0, target.getHeight() + 0.65, 0);
        TextDisplay d = (TextDisplay) loc.getWorld().spawnEntity(
                loc, org.bukkit.entity.EntityType.TEXT_DISPLAY);
        d.setPersistent(false);
        try {
            d.setBillboard(Display.Billboard.CENTER);
            d.setSeeThrough(false);
            d.setLineWidth(80);
            d.text(Component.text("定 " + String.format("%.1fs", (until - System.currentTimeMillis()) / 1000.0))
                    .color(NamedTextColor.GOLD));
        } catch (Throwable ignored) { }
        Timer t = new Timer();
        t.target = target;
        t.display = d;
        t.until = until;
        timers.put(target.getUniqueId(), t);
    }

    void updateTimer(LivingEntity target, long until) {
        Timer t = timers.get(target.getUniqueId());
        if (t != null) { t.until = until; t.target = target; }
    }

    void stopTimer(LivingEntity target) {
        Timer t = timers.remove(target.getUniqueId());
        if (t != null) t.display.remove();
    }

    private void tickTimers() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, Timer>> it = timers.entrySet().iterator();
        while (it.hasNext()) {
            Timer t = it.next().getValue();
            if (!t.target.isValid() || t.display.isDead() || now >= t.until) {
                t.display.remove();
                it.remove();
                continue;
            }
            t.display.teleport(t.target.getLocation().add(0, t.target.getHeight() + 0.65, 0));
            try {
                t.display.text(Component.text("定 "
                                + String.format("%.1fs", (t.until - now) / 1000.0))
                        .color(NamedTextColor.GOLD));
            } catch (Throwable ignored) { }
        }
    }

    // ---------- 追踪箭头 ----------

    /** 屏幕像素大小恒定：Display 实体缩放随距离线性放大，抵消透视远小近大 */
    private static float arrowScale(double distance) {
        return (float) Math.max(0.6, Math.min(18.0, distance * 0.09));
    }

    private void makeViewerOnly(org.bukkit.entity.Entity display, Player viewer) {
        try {
            Method m = display.getClass().getMethod("setVisibleByDefault", boolean.class);
            m.invoke(display, false);
        } catch (Throwable ignored) { }
        try {
            Method m = viewer.getClass().getMethod("showEntity", Plugin.class, org.bukkit.entity.Entity.class);
            m.invoke(viewer, plugin, display);
        } catch (Throwable ignored) { }
    }

    /** 目标头顶的向下箭头 Display 实体；按距离补偿缩放，远近看一样大，切换直接换实体无残影 */
    void setArrowTarget(Player viewer, LivingEntity target) {
        UUID id = viewer.getUniqueId();
        Arrow old = arrows.get(id);
        if (target == null) {
            if (old != null) { if (old.display != null) old.display.remove(); arrows.remove(id); }
            return;
        }
        if (old != null && old.target.getUniqueId().equals(target.getUniqueId())
                && old.display != null && !old.display.isDead()) return;
        if (old != null && old.display != null) old.display.remove();
        Arrow a = new Arrow();
        a.viewer = id;
        a.target = target;
        Location c = target.getLocation().clone().add(0, 2.4, 0);
        ItemDisplay d = (ItemDisplay) c.getWorld().spawnEntity(c, org.bukkit.entity.EntityType.ITEM_DISPLAY);
        d.setPersistent(false);
        d.setItemStack(plugin.items().arrowItem());
        try {
            d.setBillboard(Display.Billboard.CENTER); // 始终正对观察者
            float s = arrowScale(viewer.getEyeLocation().distance(c));
            d.setTransformation(new Transformation(
                    new Vector3f(), new Quaternionf(),
                    new Vector3f(s, s, s), new Quaternionf()));
        } catch (Throwable ignored) { }
        makeViewerOnly(d, viewer);
        a.display = d;
        arrows.put(id, a);
    }

    // ---------- tick ----------

    private void tick() {
        tickBeams();
        tickSpheres();
        tickArrows();
        tickTimers();
        tickScatters();
    }

    private void tickBeams() {
        Iterator<Beam> it = beams.iterator();
        while (it.hasNext()) {
            Beam b = it.next();
            if (b.phase == 0) {
                b.ticks++;
                b.spin += 0.30;
                Location dest;
                if (b.target != null) {
                    if (b.target.isValid()) { dest = b.target.getEyeLocation(); b.lastKnown = dest.clone(); }
                    else dest = b.lastKnown;
                    if (dest == null || dest.getWorld() != b.world) { clearHalo(b); it.remove(); continue; }
                } else {
                    b.traveled += b.perTick;
                    dest = b.start.clone().add(b.dir.clone().multiply(b.total));
                }
                Vector v = dest.toVector().subtract(b.cur.toVector());
                double remaining = v.length();
                if (remaining < 1.3 || (b.target == null && b.traveled >= b.total)) {
                    b.dir = b.dir.lengthSquared() > 0 ? b.dir.clone() : new Vector(0, 1, 0);
                    burstFx(dest, b.dir);
                    clearHalo(b);
                    if (b.onHit != null) b.onHit.run();
                    b.phase = 1;
                    b.total = b.cur.toVector().distance(b.start.toVector());
                    continue;
                }
                b.dir = v.clone().normalize();
                b.cur.add(b.dir.clone().multiply(Math.min(b.perTick, remaining)));
                // 旋转金环：3 张长黄符在垂直飞行方向的平面上环绕，随光核推进
                Vector right = b.dir.clone().crossProduct(new Vector(0, 1, 0));
                if (right.lengthSquared() < 0.001) right = new Vector(1, 0, 0);
                right.normalize();
                Vector up = right.clone().crossProduct(b.dir).normalize();
                for (int i = 0; i < b.halo.size(); i++) {
                    double a = b.spin + i * Math.PI * 2 / b.halo.size();
                    Location p = b.cur.clone().add(right.clone().multiply(Math.cos(a) * 0.95))
                            .add(up.clone().multiply(Math.sin(a) * 0.95));
                    b.halo.get(i).teleport(p);
                    spin(b.halo.get(i), (float) (a * 1.5), 1.0f);
                }
                goldRing(b.cur, b.dir, 0.9, -b.spin); // 少量点缀
                if (b.ticks > 400) { clearHalo(b); b.phase = 1; }
            } else {
                if (++b.fadeWait % 4 == 0) {
                    Location p = b.start.clone().add(b.dir.clone().multiply(
                            b.total * (b.fadeIndex + 1) / 8.0));
                    b.world.spawnParticle(Particle.END_ROD, p, 2, 0.1, 0.1, 0.1, 0.02);
                    if (++b.fadeIndex >= 8 || b.total <= 0) it.remove();
                }
            }
        }
    }

    private void tickSpheres() {
        Iterator<Sphere> it = spheres.iterator();
        while (it.hasNext()) {
            Sphere s = it.next();
            if (--s.ticksLeft <= 0 || !s.target.isValid()) {
                for (ItemDisplay d : s.rings) d.remove();
                it.remove();
                continue;
            }
            drawSphere(s);
        }
    }

    private void tickArrows() {
        Iterator<Map.Entry<UUID, Arrow>> it = arrows.entrySet().iterator();
        while (it.hasNext()) {
            Arrow a = it.next().getValue();
            Player viewer = Bukkit.getPlayer(a.viewer);
            if (viewer == null || !viewer.isOnline() || !a.target.isValid()
                    || viewer.getWorld() != a.target.getWorld() || a.display == null || a.display.isDead()) {
                if (a.display != null) a.display.remove();
                it.remove();
                continue;
            }
            Location c = a.target.getLocation().clone().add(0, 2.4, 0);
            double bob = Math.sin(System.currentTimeMillis() / 200.0) * 0.18;
            a.display.teleport(c.clone().add(0, bob, 0));
            // 每 tick 按距离补偿缩放：箭头挂在生物头顶，但屏幕大小固定、无粒子残影
            try {
                float s = arrowScale(viewer.getEyeLocation().distance(c));
                a.display.setTransformation(new Transformation(
                        new Vector3f(), new Quaternionf(),
                        new Vector3f(s, s, s), new Quaternionf()));
            } catch (Throwable ignored) { }
        }
    }

    void cleanup() {
        if (task != null) task.cancel();
        for (Beam b : beams) clearHalo(b);
        for (Sphere s : spheres) for (ItemDisplay d : s.rings) d.remove();
        for (Arrow a : arrows.values()) if (a.display != null) a.display.remove();
        for (Timer t : timers.values()) t.display.remove();
        for (Scatter s : scatters) for (ItemDisplay d : s.strips) d.remove();
        beams.clear(); spheres.clear(); arrows.clear(); timers.clear(); scatters.clear();
    }
}
