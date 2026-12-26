package cn.dsfpaper;

import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 仙逆风金色粒子特效：发射为旋转光环+放射光带+拖尾，命中为 3D 球形环绕粒子，
 * 追踪为可穿墙的金色光带，箭头为放大的头顶光柱。全部用粒子实现，不残留实体。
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
        Location start;
        Location cur;
        Vector dir;
        double total, traveled, perTick;
        LivingEntity target; // 追踪目标，为空则直线
        Location lastKnown;
        Runnable onHit;
        int phase, fadeWait, fadeIndex, ticks;
        double spin;
    }

    /** 3D 球形环绕粒子 */
    private static final class Sphere {
        LivingEntity target;
        int ticksLeft;
        double phase;
    }

    private static final class Arrow {
        UUID viewer;
        LivingEntity target;
        org.bukkit.entity.ItemDisplay display;
    }

    private final DsfPaperPlugin plugin;
    private final List<Beam> beams = new ArrayList<>();
    private final List<Sphere> spheres = new ArrayList<>();
    private final Map<UUID, Arrow> arrows = new HashMap<>();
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

    /** 发射：低沉法术起手 + 金色泛音 */
    void playCast(Player caster) {
        Location l = caster.getEyeLocation();
        l.getWorld().playSound(l, Sound.ENTITY_EVOKER_CAST_SPELL, 1.4f, 1.2f);
        l.getWorld().playSound(l, Sound.BLOCK_BEACON_ACTIVATE, 0.8f, 1.6f);
    }

    /** 命中：金色升调 + 空间嗡鸣 */
    void playHit(Location l) {
        l.getWorld().playSound(l, Sound.ENTITY_PLAYER_LEVELUP, 1.2f, 1.5f);
        l.getWorld().playSound(l, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 0.7f);
    }

    // ---------- 仙逆风金色粒子核 ----------

    /** 在 center 处画一组金色旋转光环 + 放射光带（垂直 dir 平面） */
    private void goldCore(Location center, Vector dir, double radius, double spin, int spokes) {
        Vector right = dir.clone().crossProduct(new Vector(0, 1, 0));
        if (right.lengthSquared() < 0.001) right = new Vector(1, 0, 0);
        right.normalize();
        Vector up = right.clone().crossProduct(dir).normalize();
        org.bukkit.World w = center.getWorld();
        // 双层旋转环
        for (int ring = 0; ring < 2; ring++) {
            double r = radius * (ring == 0 ? 1.0 : 0.62);
            for (int i = 0; i < 18; i++) {
                double a = spin * (ring == 0 ? 1 : -1.6) + i * Math.PI * 2 / 18;
                Location p = center.clone().add(right.clone().multiply(Math.cos(a) * r))
                        .add(up.clone().multiply(Math.sin(a) * r));
                w.spawnParticle(Particle.DUST, p, 1, 0, 0, 0, 0, ring == 0 ? GOLD : GOLD_BRIGHT);
            }
        }
        // 放射光带（长条感）
        for (int s = 0; s < spokes; s++) {
            double a = spin * 1.3 + s * Math.PI * 2 / spokes;
            for (double d = 0.35; d <= 2.4; d += 0.32) {
                Location p = center.clone().add(right.clone().multiply(Math.cos(a) * radius * d))
                        .add(up.clone().multiply(Math.sin(a) * radius * d))
                        .add(dir.clone().multiply(Math.sin(a * 3 + spin) * 0.18));
                w.spawnParticle(Particle.DUST, p, 1, 0, 0, 0, 0, GOLD);
            }
        }
        // 中心亮点
        w.spawnParticle(Particle.END_ROD, center, 3, 0.1, 0.1, 0.1, 0.02);
    }

    /** 命中瞬间的大爆发：金色球壳 + 放射束 */
    private void burstFx(Location center, Vector dir) {
        org.bukkit.World w = center.getWorld();
        for (int i = 0; i < 40; i++) {
            double a = i * 2.399963; // 黄金角
            double y = 1 - 2.0 * (i + 0.5) / 40;
            double r = Math.sqrt(1 - y * y);
            Location p = center.clone().add(Math.cos(a) * r * 1.5, y * 1.5, Math.sin(a) * r * 1.5);
            w.spawnParticle(Particle.DUST, p, 2, 0.03, 0.03, 0.03, 0, GOLD_BRIGHT);
        }
        goldCore(center, dir, 1.1, 0, 8);
        playHit(center);
    }

    // ---------- 发射 ----------

    /** 普通符咒：金色能量团沿准星/目标方向以 30 格/秒推进，命中后残迹按顺序渐隐 */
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
        beams.add(b);
        playCast(caster);
    }

    /** 追踪符咒：金色光带自动追踪（可穿墙、跟随瞬移），发射一张符咒的模型改成粒子团 */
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
        b.onHit = onHit;
        b.perTick = plugin.stripSpeed() / 20.0;
        beams.add(b);
        playCast(caster);
    }

    // ---------- 球形环绕 ----------

    /** 命中后 3D 球形环绕粒子（替换单向 10 张黄符环绕） */
    void startSphere(LivingEntity target, int ticks) {
        stopSphere(target);
        Sphere s = new Sphere();
        s.target = target;
        s.ticksLeft = ticks;
        spheres.add(s);
    }

    void stopSphere(LivingEntity target) {
        spheres.removeIf(s -> s.target.getUniqueId().equals(target.getUniqueId()));
    }

    private void drawSphere(Sphere s) {
        Location c = s.target.getLocation().clone().add(0, 1.0, 0);
        org.bukkit.World w = c.getWorld();
        double radius = Math.max(1.3, s.target.getHeight() * 0.9);
        int n = 36;
        for (int i = 0; i < n; i++) {
            double a = i * 2.399963 + s.phase; // 黄金角螺旋，随时间整体旋转
            double y = 1 - 2.0 * (i + 0.5) / n;
            double r = Math.sqrt(Math.max(0, 1 - y * y));
            Location p = c.clone().add(Math.cos(a) * r * radius, y * radius, Math.sin(a) * r * radius);
            w.spawnParticle(Particle.DUST, p, 1, 0, 0, 0, 0,
                    (i % 4 == 0) ? GOLD_BRIGHT : GOLD);
        }
        // 赤道 + 倾斜双环，强化 3D 球形感
        for (int ring = 0; ring < 2; ring++) {
            for (int i = 0; i < 20; i++) {
                double a = i * Math.PI * 2 / 20 + s.phase * (ring == 0 ? 1.5 : -1.1);
                double x = Math.cos(a) * radius, z = Math.sin(a) * radius;
                double y = ring == 0 ? 0 : x * 0.55;
                Location p = c.clone().add(x, y, z);
                w.spawnParticle(Particle.END_ROD, p, 1, 0, 0, 0, 0);
            }
        }
        s.phase += 0.12;
    }

    // ---------- 追踪箭头 ----------

    /** 让指示箭头只出现在开启追踪指标的玩家屏幕上 */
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

    /** 目标头顶放大的向下箭头 + 金色光柱（远处也看得清） */
    void setArrowTarget(Player viewer, LivingEntity target) {
        UUID id = viewer.getUniqueId();
        Arrow old = arrows.remove(id);
        if (old != null && old.display != null) old.display.remove();
        if (target == null) return;
        Arrow a = new Arrow();
        a.viewer = id;
        a.target = target;
        org.bukkit.entity.Entity e = target.getWorld().spawnEntity(
                target.getLocation().clone().add(0, 2.4, 0), org.bukkit.entity.EntityType.ITEM_DISPLAY);
        org.bukkit.entity.ItemDisplay d = (org.bukkit.entity.ItemDisplay) e;
        d.setPersistent(false);
        d.setItemStack(plugin.items().arrowItem());
        try {
            d.setTransformation(new org.bukkit.util.Transformation(
                    new org.joml.Vector3f(0, 0, 0),
                    new org.joml.Quaternionf().rotateY(0),
                    new org.joml.Vector3f(3.0f, 3.0f, 3.0f), // 放大 3 倍
                    new org.joml.Quaternionf()));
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
    }

    private void tickBeams() {
        Iterator<Beam> it = beams.iterator();
        while (it.hasNext()) {
            Beam b = it.next();
            if (b.phase == 0) {
                b.ticks++;
                b.spin += 0.28;
                Location dest;
                if (b.target != null) {
                    if (b.target.isValid()) { dest = b.target.getEyeLocation(); b.lastKnown = dest.clone(); }
                    else dest = b.lastKnown;
                    if (dest == null || dest.getWorld() != b.world) { it.remove(); continue; }
                } else {
                    b.traveled += b.perTick;
                    dest = b.start.clone().add(b.dir.clone().multiply(b.total));
                }
                Vector v = dest.toVector().subtract(b.cur.toVector());
                double remaining = v.length();
                if (remaining < 1.3 || (b.target == null && b.traveled >= b.total)) {
                    burstFx(dest, b.dir.lengthSquared() > 0 ? b.dir : new Vector(0, 1, 0));
                    if (b.onHit != null) b.onHit.run();
                    b.phase = 1;
                    b.total = b.cur.toVector().distance(b.start.toVector());
                    continue;
                }
                b.dir = v.clone().normalize();
                b.cur.add(b.dir.clone().multiply(Math.min(b.perTick, remaining)));
                // 主光核 + 拖尾残迹
                goldCore(b.cur, b.dir, 0.9, b.spin, 6);
                for (int t = 1; t <= 3; t++) {
                    Location trail = b.cur.clone().subtract(b.dir.clone().multiply(t * 0.6));
                    b.world.spawnParticle(Particle.DUST, trail, 2, 0.12, 0.12, 0.12, 0, GOLD);
                }
                if (b.ticks > 400) { b.phase = 1; }
            } else {
                // 从使用者位置沿路径按顺序渐隐的残迹
                if (++b.fadeWait % 3 == 0) {
                    double d = b.total * (b.fadeIndex + 1) / 10.0;
                    Location p = b.start.clone().add(b.dir.clone().multiply(d));
                    b.world.spawnParticle(Particle.END_ROD, p, 4, 0.15, 0.15, 0.15, 0.02);
                    if (++b.fadeIndex >= 10 || b.total <= 0) it.remove();
                }
            }
        }
    }

    private void tickSpheres() {
        Iterator<Sphere> it = spheres.iterator();
        while (it.hasNext()) {
            Sphere s = it.next();
            if (--s.ticksLeft <= 0 || !s.target.isValid()) { it.remove(); continue; }
            drawSphere(s);
        }
    }

    private void tickArrows() {
        Iterator<Map.Entry<UUID, Arrow>> it = arrows.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Arrow> e = it.next();
            Arrow a = e.getValue();
            Player viewer = Bukkit.getPlayer(a.viewer);
            if (viewer == null || !viewer.isOnline() || !a.target.isValid()
                    || viewer.getWorld() != a.target.getWorld()) {
                if (a.display != null) a.display.remove();
                it.remove();
                continue;
            }
            Location c = a.target.getLocation().clone().add(0, 2.4, 0);
            if (a.display == null || a.display.isDead()) {
                org.bukkit.entity.Entity en = c.getWorld().spawnEntity(
                        c, org.bukkit.entity.EntityType.ITEM_DISPLAY);
                a.display = (org.bukkit.entity.ItemDisplay) en;
                a.display.setPersistent(false);
                a.display.setItemStack(plugin.items().arrowItem());
                try {
                    a.display.setTransformation(new org.bukkit.util.Transformation(
                            new org.joml.Vector3f(), new org.joml.Quaternionf(),
                            new org.joml.Vector3f(3, 3, 3), new org.joml.Quaternionf()));
                } catch (Throwable ignored) { }
                makeViewerOnly(a.display, viewer);
            }
            double bob = Math.sin(System.currentTimeMillis() / 200.0) * 0.18;
            a.display.teleport(c.clone().add(0, bob, 0));
            // 金色光柱：远距离也能看到指示器
            for (int i = 0; i < 6; i++) {
                c.getWorld().spawnParticle(Particle.DUST,
                        c.clone().add(0, 0.4 + i * 0.5, 0), 2, 0.05, 0.05, 0.05, 0, GOLD_BRIGHT);
            }
        }
    }

    void cleanup() {
        if (task != null) task.cancel();
        for (Arrow a : arrows.values()) if (a.display != null) a.display.remove();
        beams.clear(); spheres.clear(); arrows.clear();
    }
}
