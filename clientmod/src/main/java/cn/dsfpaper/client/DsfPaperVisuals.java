package cn.dsfpaper.client;

import cn.dsfpaper.client.mixin.DisplayAccess;
import cn.dsfpaper.client.mixin.ItemDisplayAccess;
import cn.dsfpaper.client.mixin.TextDisplayAccess;
import com.mojang.math.Transformation;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 单机（内置服务端）完整视觉：与服务端插件同参数同节奏。
 * 仙逆风旋转金环发射、命中 3D 球面长黄符环绕（可见旋转动画，粒子只点缀）、
 * 头顶 TextDisplay 倒计时（切换数字无残留）、追踪箭头光柱、金色 BossBar 与动态边框。
 */
public final class DsfPaperVisuals {

    private static final int GOLD = 0xFFFFC828;
    private static final int GOLD_BRIGHT = 0xFFFFEB78;
    private static final DustParticleOptions DUST = new DustParticleOptions(GOLD, 1.6f);
    private static final DustParticleOptions DUST_BRIGHT = new DustParticleOptions(GOLD_BRIGHT, 2.2f);
    private static final DustParticleOptions DUST_VIVID =
            new DustParticleOptions(0xFFFF9A20, 2.6f); // 高饱和金橙，增强光柱鲜艳度
    private static final double PER_TICK = 30.0 / 20.0;

    private static final class Beam {
        ServerLevel level;
        Vec3 start, cur, dir;
        double total, traveled, perTick;
        Entity target;
        Vec3 lastKnown;
        Runnable onHit;
        int phase, fadeWait, fadeIndex, ticks;
        double spin;
        final List<Display.ItemDisplay> halo = new ArrayList<>();
    }

    private static final class Sphere {
        LivingEntity target;
        final List<Display.ItemDisplay> rings = new ArrayList<>();
        int ticksLeft;
        double phase;
    }

    private static final class StunVisual {
        ServerPlayer player;
        long until;
        double totalSeconds;
        ServerBossEvent bar;
    }

    private static final class Arrow {
        ServerPlayer viewer;
        Entity target;
        Display.ItemDisplay display; // 头顶箭头实体：不用粒子，切换目标直接换实体，无残影
    }

    private static final class Timer {
        LivingEntity target;
        Display.TextDisplay display;
        long until;
    }

    /** 化魔指：由符咒组成的光束 */
    private static final class ExBeam {
        ServerLevel level;
        Vec3 start, cur, dir;
        double total, traveled, perTick, spin;
        int ticks;
        final List<Display.ItemDisplay> strips = new ArrayList<>();
        Runnable onHit;
    }

    /** 递归连锁的符咒光链，按 BFS 顺序逐段点亮 */
    private static final class ChainFx {
        List<LivingEntity> order;
        Map<UUID, UUID> parentOf;
        int index, wait, tail;
        final List<Display.ItemDisplay> marks = new ArrayList<>();
        Runnable onDone;
    }

    /** 天降光柱：粗细 1 格的圆形光束 */
    private static final class SkyBeam {
        ServerLevel level;
        Vec3 base;
        int age;
        Runnable onHit;
    }

    /** 死亡法阵 + 向外扩散的冲击波 */
    private static final class DeathFx {
        ServerLevel level;
        Vec3 base;
        int age;
        final List<Display.ItemDisplay> runes = new ArrayList<>();
    }

    /** 死亡时符咒向四周散开 */
    private static final class Scatter {
        ServerLevel level;
        Vec3 base;
        int age;
        final List<Display.ItemDisplay> strips = new ArrayList<>();
        final List<Vec3> vel = new ArrayList<>();
    }

    private static final List<Beam> BEAMS = new ArrayList<>();
    private static final List<Sphere> SPHERES = new ArrayList<>();
    private static final Map<UUID, StunVisual> STUN_VISUALS = new HashMap<>();
    private static final Map<UUID, Arrow> ARROW_TARGETS = new HashMap<>();
    private static final Map<UUID, Timer> TIMERS = new HashMap<>();
    private static final List<ExBeam> EX_BEAMS = new ArrayList<>();
    private static final List<ChainFx> CHAIN_FX = new ArrayList<>();
    private static final List<SkyBeam> SKY_BEAMS = new ArrayList<>();
    private static final List<DeathFx> DEATH_FX = new ArrayList<>();
    private static final List<Scatter> SCATTERS = new ArrayList<>();
    private static net.minecraft.server.MinecraftServer SERVER;

    private DsfPaperVisuals() { }

    public static void setServer(net.minecraft.server.MinecraftServer server) { SERVER = server; }
    public static void clearServer() { SERVER = null; }
    public static net.minecraft.server.MinecraftServer server() { return SERVER; }

    // ---------- 音效 ----------

    public static void playCast(ServerPlayer p) {
        Vec3 v = p.getEyePosition();
        ServerLevel l = (ServerLevel) p.level();
        l.playSound(null, v.x, v.y, v.z, SoundEvents.EVOKER_CAST_SPELL, SoundSource.PLAYERS, 1.4f, 1.2f);
        l.playSound(null, v.x, v.y, v.z, SoundEvents.BEACON_ACTIVATE, SoundSource.PLAYERS, 0.8f, 1.6f);
    }

    public static void playHit(ServerLevel level, Vec3 v) {
        level.playSound(null, v.x, v.y, v.z, SoundEvents.PLAYER_LEVELUP, SoundSource.PLAYERS, 1.2f, 1.5f);
        level.playSound(null, v.x, v.y, v.z, SoundEvents.ENDERMAN_TELEPORT, SoundSource.PLAYERS, 1.0f, 0.7f);
    }

    /** 定身结束爆开：少量金色粒子 + 爆破音 */
    public static void playExplode(ServerLevel level, Vec3 v) {
        particle(level, DUST_BRIGHT, v.add(0, 1, 0), 10, 0.6);
        level.playSound(null, v.x, v.y, v.z, SoundEvents.GENERIC_EXPLODE, SoundSource.PLAYERS, 0.9f, 1.4f);
    }

    /** 生物在定身结束爆炸中死亡：符咒向四周散开（替代普通爆点） */
    public static void scatterTalismans(ServerLevel level, Vec3 center) {
        Scatter s = new Scatter();
        s.level = level;
        s.base = center.add(0, 0.8, 0);
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI * 2 / 8;
            s.strips.add(spawnItem(level, s.base));
            s.vel.add(new Vec3(Math.cos(a) * 0.46, 0.18 + (i % 3) * 0.05, Math.sin(a) * 0.46));
        }
        SCATTERS.add(s);
    }

    // ---------- 粒子 / 实体工具 ----------

    private static void particle(ServerLevel l, ParticleOptions o, Vec3 p, int count, double spread) {
        l.sendParticles(o, p.x, p.y, p.z, count, spread, spread, spread, 0);
    }

    private static ItemStack modelPaper(String model) {
        ItemStack stack = new ItemStack(Items.PAPER);
        stack.set(DataComponents.ITEM_MODEL, Identifier.fromNamespaceAndPath("dsfpaper", model));
        return stack;
    }

    private static Display.ItemDisplay spawnItem(ServerLevel level, Vec3 pos) {
        Display.ItemDisplay d = new Display.ItemDisplay(EntityType.ITEM_DISPLAY, level);
        ((ItemDisplayAccess) d).dsfpaper$setItemStack(modelPaper("long_talisman"));
        d.setNoGravity(true);
        d.setPos(pos.x, pos.y, pos.z);
        level.addFreshEntity(d);
        return d;
    }

    private static void spin(Display.ItemDisplay d, float radians, float scale) {
        ((DisplayAccess) d).dsfpaper$setTransformation(new Transformation(
                new Vector3f(),
                new Quaternionf().rotateY(radians),
                new Vector3f(scale, scale, scale),
                new Quaternionf()));
    }

    /** 少量金色点缀：一个 10 点旋转环 */
    private static void goldRing(ServerLevel l, Vec3 center, Vec3 dir, double radius, double spin) {
        Vec3 right = dir.cross(new Vec3(0, 1, 0));
        if (right.lengthSqr() < 0.001) right = new Vec3(1, 0, 0);
        right = right.normalize();
        Vec3 up = right.cross(dir).normalize();
        for (int i = 0; i < 10; i++) {
            double a = spin + i * Math.PI * 2 / 10;
            particle(l, DUST, center.add(right.scale(Math.cos(a) * radius))
                    .add(up.scale(Math.sin(a) * radius)), 1, 0);
        }
    }

    /** 命中瞬间：小范围金色球壳 + 金环（粒子压低） */
    private static void burstFx(ServerLevel l, Vec3 center, Vec3 dir) {
        for (int i = 0; i < 14; i++) {
            double a = i * 2.399963;
            double y = 1 - 2.0 * (i + 0.5) / 14;
            double r = Math.sqrt(Math.max(0, 1 - y * y));
            particle(l, DUST_BRIGHT,
                    center.add(Math.cos(a) * r * 1.3, y * 1.3, Math.sin(a) * r * 1.3), 1, 0);
        }
        goldRing(l, center, dir, 1.1, 0);
    }

    // ---------- 发射：旋转金环 ----------

    public static void launchStrips(ServerPlayer caster, Vec3 end, Runnable onHit) {
        ServerLevel level = (ServerLevel) caster.level();
        Vec3 start = caster.getEyePosition();
        Vec3 delta = end.subtract(start);
        double total = delta.length();
        if (total < 0.5) { if (onHit != null) onHit.run(); burstFx(level, end, new Vec3(0, 1, 0)); return; }
        Beam b = new Beam();
        b.level = level;
        b.start = start;
        b.cur = start;
        b.dir = delta.normalize();
        b.total = total;
        b.perTick = PER_TICK;
        b.onHit = onHit;
        for (int i = 0; i < 6; i++) b.halo.add(spawnItem(level, start));
        BEAMS.add(b);
        playCast(caster);
    }

    public static void launchHoming(ServerPlayer caster, Entity target, Vec3 fallback, Runnable onHit) {
        ServerLevel level = (ServerLevel) caster.level();
        Beam b = new Beam();
        b.level = level;
        b.start = caster.getEyePosition();
        b.cur = b.start;
        b.target = target;
        b.lastKnown = target != null ? target.getEyePosition() : fallback;
        if (target == null) {
            Vec3 d = fallback.subtract(b.start);
            b.total = Math.max(0.5, d.length());
            b.dir = d.normalize();
        } else {
            b.dir = caster.getViewVector(1.0f).normalize();
        }
        b.onHit = onHit;
        b.perTick = PER_TICK;
        for (int i = 0; i < 6; i++) b.halo.add(spawnItem(level, b.start));
        BEAMS.add(b);
        playCast(caster);
    }

    private static void clearHalo(Beam b) {
        for (Display.ItemDisplay d : b.halo) d.discard();
        b.halo.clear();
    }

    // ---------- 化魔指：符咒光束 / 连锁光链 / 天降光柱 / 死亡法阵 ----------

    /** 由符咒组成的光束：8 张长黄符沿飞行方向排成丝绸状光带，边自转边推进 */
    public static void launchExorcismBeam(ServerPlayer caster, Vec3 end, Runnable onHit) {
        ServerLevel level = (ServerLevel) caster.level();
        Vec3 start = caster.getEyePosition();
        Vec3 delta = end.subtract(start);
        double total = delta.length();
        if (total < 0.5) { if (onHit != null) onHit.run(); burstFx(level, end, new Vec3(0, 1, 0)); return; }
        ExBeam b = new ExBeam();
        b.level = level;
        b.start = start;
        b.cur = start;
        b.dir = delta.normalize();
        b.total = total;
        b.perTick = PER_TICK * 1.5; // 化魔指发射速度提升 1.5 倍（45 格/秒）
        b.onHit = onHit;
        for (int i = 0; i < 12; i++) b.strips.add(spawnItem(level, start));
        EX_BEAMS.add(b);
        playCast(caster);
    }

    /** 递归连锁光链：按 BFS 顺序逐段点亮，结束后回调（此时才定身并降下光柱） */
    public static void chainFx(List<LivingEntity> order, Map<UUID, UUID> parentOf, Runnable onDone) {
        ChainFx c = new ChainFx();
        c.order = order;
        c.parentOf = parentOf;
        c.onDone = onDone;
        CHAIN_FX.add(c);
    }

    /** 从天上打下来的圆形光柱：粗细 1 格（半径 0.5），每个生物各挨一次 */
    public static void skyBeam(LivingEntity target, Runnable onHit) {
        SkyBeam s = new SkyBeam();
        s.level = (ServerLevel) target.level();
        s.base = target.position();
        s.onHit = onHit;
        SKY_BEAMS.add(s);
    }

    /** 被斩杀的生物脚下旋转法阵 + 冲击波向外散开 */
    public static void deathCircle(LivingEntity target) {
        DeathFx d = new DeathFx();
        d.level = (ServerLevel) target.level();
        d.base = target.position();
        for (int i = 0; i < 8; i++) d.runes.add(spawnItem(d.level, d.base));
        DEATH_FX.add(d);
    }

    // ---------- 3D 球面旋转环绕 ----------

    public static void startSphere(LivingEntity target, int ticks) {
        stopSphere(target);
        Sphere s = new Sphere();
        s.target = target;
        s.ticksLeft = ticks;
        ServerLevel l = (ServerLevel) target.level();
        Vec3 c = target.position();
        for (int i = 0; i < 10; i++) s.rings.add(spawnItem(l, c));
        SPHERES.add(s);
    }

    public static void stopSphere(LivingEntity target) {
        Iterator<Sphere> it = SPHERES.iterator();
        while (it.hasNext()) {
            Sphere s = it.next();
            if (!s.target.getUUID().equals(target.getUUID())) continue;
            for (Display.ItemDisplay d : s.rings) d.discard();
            it.remove();
        }
    }

    private static void drawSphere(Sphere s) {
        ServerLevel l = (ServerLevel) s.target.level();
        Vec3 c = s.target.position().add(0, s.target.getBbHeight() * 0.5, 0);
        double radius = Math.max(1.3, s.target.getBbHeight() * 0.85);
        int n = s.rings.size();
        for (int i = 0; i < n; i++) {
            double a = i * 2.399963 + s.phase; // 黄金角球面 + 整体旋转
            double y = 1 - 2.0 * (i + 0.5) / n;
            double r = Math.sqrt(Math.max(0, 1 - y * y));
            Display.ItemDisplay d = s.rings.get(i);
            d.teleportTo(c.x + Math.cos(a) * r * radius,
                    c.y + y * radius, c.z + Math.sin(a) * r * radius);
            spin(d, (float) (a * 1.6), 1.0f);
        }
        goldRing(l, c, new Vec3(0, 1, 0), radius, s.phase); // 少量点缀
        s.phase += 0.14;
    }

    // ---------- 头顶倒计时（TextDisplay，切换数字无残留） ----------

    public static void startTimer(LivingEntity target, long until) {
        stopTimer(target);
        ServerLevel l = (ServerLevel) target.level();
        Vec3 c = target.position().add(0, target.getBbHeight() + 0.65, 0);
        Display.TextDisplay d = new Display.TextDisplay(EntityType.TEXT_DISPLAY, l);
        ((DisplayAccess) d).dsfpaper$setBillboard(Display.BillboardConstraints.CENTER);
        ((TextDisplayAccess) d).dsfpaper$setText(timerText(until));
        d.setNoGravity(true);
        d.setPos(c.x, c.y, c.z);
        l.addFreshEntity(d);
        Timer t = new Timer();
        t.target = target;
        t.display = d;
        t.until = until;
        TIMERS.put(target.getUUID(), t);
    }

    public static void updateTimer(LivingEntity target, long until) {
        Timer t = TIMERS.get(target.getUUID());
        if (t != null) { t.until = until; t.target = target; }
    }

    public static void stopTimer(LivingEntity target) {
        Timer t = TIMERS.remove(target.getUUID());
        if (t != null) t.display.discard();
    }

    private static Component timerText(long until) {
        return Component.literal("定 " + String.format("%.1fs",
                Math.max(0, until - System.currentTimeMillis()) / 1000.0))
                .withStyle(ChatFormatting.GOLD);
    }

    private static void tickExBeams() {
        Iterator<ExBeam> it = EX_BEAMS.iterator();
        while (it.hasNext()) {
            ExBeam b = it.next();
            b.ticks++;
            b.spin += 0.35;
            b.traveled += b.perTick;
            if (b.traveled >= b.total || b.ticks > 400) {
                Vec3 end = b.start.add(b.dir.scale(b.total));
                burstFx(b.level, end, b.dir);
                for (Display.ItemDisplay d : b.strips) d.discard();
                if (b.onHit != null) b.onHit.run();
                it.remove();
                continue;
            }
            b.cur = b.start.add(b.dir.scale(b.traveled));
            Vec3 right = b.dir.cross(new Vec3(0, 1, 0));
            if (right.lengthSqr() < 0.001) right = new Vec3(1, 0, 0);
            right = right.normalize();
            Vec3 up = right.cross(b.dir).normalize();
            for (int i = 0; i < b.strips.size(); i++) {
                double a = b.spin + i * 0.7;
                Vec3 p = b.cur.add(b.dir.scale(-i * 0.28))
                        .add(right.scale(Math.cos(a) * 0.34))
                        .add(up.scale(Math.sin(a) * 0.34));
                Display.ItemDisplay d = b.strips.get(i);
                d.teleportTo(p.x, p.y, p.z);
                spin(d, (float) a, 1.35f);
            }
            goldRing(b.level, b.cur, b.dir, 0.75, b.spin);
            goldRing(b.level, b.cur, b.dir, 0.45, -b.spin * 1.4);
        }
    }

    private static void tickChainFx() {
        Iterator<ChainFx> it = CHAIN_FX.iterator();
        while (it.hasNext()) {
            ChainFx c = it.next();
            if (c.index < c.order.size() && ++c.wait % 2 == 0) {
                LivingEntity child = c.order.get(c.index);
                UUID pid = c.parentOf.get(child.getUUID());
                if (pid != null && !child.isRemoved()) {
                    LivingEntity parent = null;
                    for (LivingEntity le : c.order) if (le.getUUID().equals(pid)) { parent = le; break; }
                    if (parent != null && !parent.isRemoved()) {
                        ServerLevel l = (ServerLevel) child.level();
                        Vec3 a = parent.position().add(0, 0.9, 0);
                        Vec3 b = child.position().add(0, 0.9, 0);
                        for (int i = 0; i <= 6; i++) {
                            particle(l, DUST_BRIGHT, a.add(b.subtract(a).scale(i / 6.0)), 1, 0);
                        }
                        Vec3 mid = a.add(b.subtract(a).scale(0.5));
                        Display.ItemDisplay mark = spawnItem(l, mid);
                        mark.teleportTo(mid.x, mid.y, mid.z);
                        spin(mark, (float) (c.index * 0.8), 0.8f);
                        c.marks.add(mark);
                        l.playSound(null, mid.x, mid.y, mid.z,
                                SoundEvents.PLAYER_LEVELUP, SoundSource.PLAYERS, 0.25f, 2.0f);
                    }
                }
                c.index++;
            }
            if (c.index >= c.order.size() && ++c.tail >= 8) {
                for (Display.ItemDisplay d : c.marks) d.discard();
                if (c.onDone != null) c.onDone.run();
                it.remove();
            }
        }
    }

    /** 天降光柱：高 48 格、半径 1 格（2 格粗）的鲜艳金色圆形光束 */
    private static void tickSkyBeams() {
        Iterator<SkyBeam> it = SKY_BEAMS.iterator();
        while (it.hasNext()) {
            SkyBeam s = it.next();
            s.age++;
            double top = s.base.y + 48;
            double bottom = top - (top - s.base.y) * Math.min(1.0, s.age / 8.0);
            for (double y = bottom; y <= top; y += 1.2) {
                for (int ring = 0; ring < 2; ring++) {
                    double radius = ring == 0 ? 1.0 : 0.55;
                    for (int i = 0; i < 20; i++) {
                        double a = i * Math.PI * 2 / 20 + (ring == 0 ? 0 : Math.PI / 20);
                        particle(s.level, ring == 0
                                        ? (i % 2 == 0 ? DUST_VIVID : DUST_BRIGHT) : DUST,
                                new Vec3(s.base.x + Math.cos(a) * radius, y,
                                        s.base.z + Math.sin(a) * radius), 1, 0);
                    }
                }
                // 中心高亮核
                particle(s.level, ParticleTypes.END_ROD,
                        new Vec3(s.base.x, y, s.base.z), 1, 0);
            }
            particle(s.level, DUST_BRIGHT, new Vec3(s.base.x, bottom + 0.3, s.base.z), 6, 0.2);
            if (s.age >= 8) {
                playHit(s.level, s.base);
                if (s.onHit != null) s.onHit.run();
                it.remove();
            }
        }
    }

    private static void tickDeathFx() {
        Iterator<DeathFx> it = DEATH_FX.iterator();
        while (it.hasNext()) {
            DeathFx d = it.next();
            d.age++;
            if (d.age <= 12) {
                // 脚下旋转法阵
                for (int i = 0; i < d.runes.size(); i++) {
                    double a = i * Math.PI * 2 / d.runes.size() + d.age * 0.18;
                    Vec3 p = d.base.add(Math.cos(a) * 1.0, 0.06, Math.sin(a) * 1.0);
                    d.runes.get(i).teleportTo(p.x, p.y, p.z);
                    spin(d.runes.get(i), (float) (a + d.age * 0.2), 1.0f);
                }
                goldRing(d.level, d.base.add(0, 0.08, 0), new Vec3(0, 1, 0), 1.0, d.age * 0.18);
            } else {
                if (!d.runes.isEmpty()) {
                    for (Display.ItemDisplay r : d.runes) r.discard();
                    d.runes.clear();
                }
                // 冲击波向外散开
                double r = 0.5 + (d.age - 12) * 0.28;
                for (int i = 0; i < 20; i++) {
                    double a = i * Math.PI * 2 / 20;
                    particle(d.level, DUST_BRIGHT,
                            d.base.add(Math.cos(a) * r, 0.12, Math.sin(a) * r), 1, 0);
                }
            }
            if (d.age >= 24) it.remove();
        }
    }

    private static void tickScatters() {
        Iterator<Scatter> it = SCATTERS.iterator();
        while (it.hasNext()) {
            Scatter s = it.next();
            s.age++;
            for (int i = 0; i < s.strips.size(); i++) {
                Vec3 p = s.base.add(s.vel.get(i).scale(s.age));
                s.strips.get(i).teleportTo(p.x, p.y, p.z);
                spin(s.strips.get(i), (float) (s.age * 0.3 + i), 1.0f);
            }
            if (s.age >= 9) {
                for (Display.ItemDisplay d : s.strips) d.discard();
                it.remove();
            }
        }
    }

    private static void tickTimers(long now) {
        Iterator<Map.Entry<UUID, Timer>> it = TIMERS.entrySet().iterator();
        while (it.hasNext()) {
            Timer t = it.next().getValue();
            if (t.target.isRemoved() || t.display.isRemoved() || now >= t.until) {
                t.display.discard();
                it.remove();
                continue;
            }
            Vec3 c = t.target.position().add(0, t.target.getBbHeight() + 0.65, 0);
            t.display.teleportTo(c.x, c.y, c.z);
            ((TextDisplayAccess) t.display).dsfpaper$setText(timerText(t.until));
        }
    }

    // ---------- 玩家定身 HUD ----------

    public static void attachPlayerStun(ServerPlayer player, long until, double seconds) {
        UUID id = player.getUUID();
        StunVisual v = STUN_VISUALS.get(id);
        if (v != null) { v.until = until; v.totalSeconds += seconds; return; }
        v = new StunVisual();
        v.player = player;
        v.until = until;
        v.totalSeconds = seconds;
        v.bar = new ServerBossEvent(Component.literal("定").withStyle(ChatFormatting.GOLD),
                BossEvent.BossBarColor.YELLOW, BossEvent.BossBarOverlay.PROGRESS);
        v.bar.addPlayer(player);
        STUN_VISUALS.put(id, v);
    }

    public static void detachPlayerStun(ServerPlayer player) {
        StunVisual v = STUN_VISUALS.remove(player.getUUID());
        if (v == null) return;
        v.bar.removeAllPlayers();
        player.displayClientMessage(Component.empty(), true);
    }

    // ---------- 追踪箭头：目标头顶的 Display 实体，固定屏幕大小、无残影 ----------

    private static Vec3 arrowPos(Entity t, long now) {
        double y = t.getY() + t.getBbHeight() + 1.1 + Math.sin(now / 200.0) * 0.12;
        return new Vec3(t.getX(), y, t.getZ());
    }

    /** 按距离补偿缩放：屏幕像素大小恒定，不属于远小近大 */
    private static float arrowScale(double distance) {
        return (float) Math.max(0.6, Math.min(18.0, distance * 0.09));
    }

    public static void setArrowTarget(ServerPlayer viewer, Entity target) {
        UUID id = viewer.getUUID();
        Arrow old = ARROW_TARGETS.get(id);
        if (target == null) {
            if (old != null && old.display != null) old.display.discard();
            ARROW_TARGETS.remove(id);
            return;
        }
        if (old != null && old.target != null && old.display != null
                && !old.display.isRemoved()
                && old.target.getUUID().equals(target.getUUID())) {
            old.viewer = viewer;
            old.target = target; // 目标不变，复用实体，不产生任何残影
            return;
        }
        if (old != null && old.display != null) old.display.discard();
        Arrow a = new Arrow();
        a.viewer = viewer;
        a.target = target;
        ServerLevel l = (ServerLevel) viewer.level();
        Vec3 c = arrowPos(target, System.currentTimeMillis());
        Display.ItemDisplay d = new Display.ItemDisplay(EntityType.ITEM_DISPLAY, l);
        ((ItemDisplayAccess) d).dsfpaper$setItemStack(modelPaper("track_arrow"));
        ((DisplayAccess) d).dsfpaper$setBillboard(Display.BillboardConstraints.CENTER);
        d.setNoGravity(true);
        d.setPos(c.x, c.y, c.z);
        l.addFreshEntity(d);
        a.display = d;
        ARROW_TARGETS.put(id, a);
    }

    private static void tickArrows(long now) {
        Iterator<Map.Entry<UUID, Arrow>> it = ARROW_TARGETS.entrySet().iterator();
        while (it.hasNext()) {
            Arrow a = it.next().getValue();
            if (a.viewer.isRemoved() || a.target.isRemoved()
                    || a.viewer.level() != a.target.level()
                    || a.display == null || a.display.isRemoved()) {
                if (a.display != null) a.display.discard();
                it.remove();
                continue;
            }
            Vec3 c = arrowPos(a.target, now);
            a.display.teleportTo(c.x, c.y, c.z);
            double dist = a.viewer.getEyePosition().distanceTo(c);
            float s = arrowScale(dist);
            ((DisplayAccess) a.display).dsfpaper$setTransformation(new Transformation(
                    new Vector3f(), new Quaternionf(), new Vector3f(s, s, s), new Quaternionf()));
        }
    }

    // ---------- tick ----------

    public static void tick(long now) {
        tickBeams();
        tickSpheres();
        tickStunVisuals(now);
        tickArrows(now); // 头顶箭头 Display 实体：每 tick 按距离补偿缩放，切换无粒子残影
        tickTimers(now);
        tickExBeams();
        tickChainFx();
        tickSkyBeams();
        tickDeathFx();
        tickScatters();
    }

    private static void tickBeams() {
        Iterator<Beam> it = BEAMS.iterator();
        while (it.hasNext()) {
            Beam b = it.next();
            if (b.phase == 0) {
                b.ticks++;
                b.spin += 0.30;
                Vec3 dest;
                if (b.target != null) {
                    if (!b.target.isRemoved()) { dest = b.target.getEyePosition(); b.lastKnown = dest; }
                    else dest = b.lastKnown;
                    if (dest == null) { clearHalo(b); it.remove(); continue; }
                } else {
                    b.traveled += b.perTick;
                    dest = b.start.add(b.dir.scale(b.total));
                }
                Vec3 v = dest.subtract(b.cur);
                double remaining = v.length();
                if (remaining < 1.3 || (b.target == null && b.traveled >= b.total)) {
                    Vec3 d = b.dir.lengthSqr() > 0 ? b.dir : new Vec3(0, 1, 0);
                    burstFx(b.level, dest, d);
                    clearHalo(b);
                    if (b.onHit != null) b.onHit.run();
                    b.phase = 1;
                    b.total = b.cur.distanceTo(b.start);
                    continue;
                }
                b.dir = v.normalize();
                b.cur = b.cur.add(b.dir.scale(Math.min(b.perTick, remaining)));
                // 旋转金环：3 张长黄符在垂直飞行方向的平面上环绕
                Vec3 right = b.dir.cross(new Vec3(0, 1, 0));
                if (right.lengthSqr() < 0.001) right = new Vec3(1, 0, 0);
                right = right.normalize();
                Vec3 up = right.cross(b.dir).normalize();
                for (int i = 0; i < b.halo.size(); i++) {
                    double a = b.spin + i * Math.PI * 2 / b.halo.size();
                    Vec3 p = b.cur.add(right.scale(Math.cos(a) * 0.95))
                            .add(up.scale(Math.sin(a) * 0.95));
                    b.halo.get(i).teleportTo(p.x, p.y, p.z);
                    spin(b.halo.get(i), (float) (a * 1.5), 1.0f);
                }
                goldRing(b.level, b.cur, b.dir, 0.9, -b.spin);
                if (b.ticks > 400) { clearHalo(b); b.phase = 1; }
            } else {
                if (++b.fadeWait % 4 == 0) {
                    Vec3 p = b.start.add(b.dir.scale(b.total * (b.fadeIndex + 1) / 8.0));
                    particle(b.level, ParticleTypes.END_ROD, p, 2, 0.1);
                    if (++b.fadeIndex >= 8 || b.total <= 0) it.remove();
                }
            }
        }
    }

    private static void tickSpheres() {
        Iterator<Sphere> it = SPHERES.iterator();
        while (it.hasNext()) {
            Sphere s = it.next();
            if (--s.ticksLeft <= 0 || s.target.isRemoved() || !s.target.isAlive()) {
                for (Display.ItemDisplay d : s.rings) d.discard();
                it.remove();
                continue;
            }
            drawSphere(s);
        }
    }

    private static void tickStunVisuals(long now) {
        Iterator<Map.Entry<UUID, StunVisual>> it = STUN_VISUALS.entrySet().iterator();
        while (it.hasNext()) {
            StunVisual v = it.next().getValue();
            if (v.player.isRemoved() || now >= v.until) {
                v.bar.removeAllPlayers();
                v.player.displayClientMessage(Component.empty(), true);
                it.remove();
                continue;
            }
            double left = (v.until - now) / 1000.0;
            v.bar.setProgress((float) Math.max(0.0, Math.min(1.0, left / Math.max(0.1, v.totalSeconds))));
            v.bar.setName(Component.literal("定 ").withStyle(ChatFormatting.GOLD)
                    .append(Component.literal(String.format("%.1fs", left)).withStyle(ChatFormatting.YELLOW)));
            v.player.displayClientMessage(Component.literal("定 ").withStyle(ChatFormatting.GOLD)
                    .append(Component.literal(String.format("%.1fs", left)).withStyle(ChatFormatting.YELLOW)), true);
            drawGoldBorder(v.player, now);
        }
    }

    /** 动态金色边框：沿玩家视野四周循环移动的金色粒子 */
    private static void drawGoldBorder(ServerPlayer p, long now) {
        Vec3 dir = p.getViewVector(1.0f).normalize();
        Vec3 right = dir.cross(new Vec3(0, 1, 0)).normalize();
        Vec3 up = right.cross(dir).normalize();
        Vec3 base = p.getEyePosition().add(dir.scale(2.0));
        double t = (now / 45.0) % 4.0;
        double x, y;
        if (t < 1) { x = -1.0 + 2.0 * t; y = -0.55; }
        else if (t < 2) { x = 1.0; y = -0.55 + 1.1 * (t - 1); }
        else if (t < 3) { x = 1.0 - 2.0 * (t - 2); y = 0.55; }
        else { x = -1.0; y = 0.55 - 1.1 * (t - 3); }
        Vec3 point = base.add(right.scale(x)).add(up.scale(y));
        particle((ServerLevel) p.level(), new DustParticleOptions(GOLD, 1.2f), point, 1, 0);
    }

    public static void cleanup() {
        for (Beam b : BEAMS) clearHalo(b);
        for (Sphere s : SPHERES) for (Display.ItemDisplay d : s.rings) d.discard();
        for (Timer t : TIMERS.values()) t.display.discard();
        for (Arrow a : ARROW_TARGETS.values()) if (a.display != null) a.display.discard();
        for (StunVisual v : STUN_VISUALS.values()) v.bar.removeAllPlayers();
        for (ExBeam b : EX_BEAMS) for (Display.ItemDisplay d : b.strips) d.discard();
        for (ChainFx c : CHAIN_FX) for (Display.ItemDisplay d : c.marks) d.discard();
        for (DeathFx d : DEATH_FX) for (Display.ItemDisplay r : d.runes) r.discard();
        for (Scatter s : SCATTERS) for (Display.ItemDisplay d : s.strips) d.discard();
        BEAMS.clear(); SPHERES.clear(); ARROW_TARGETS.clear();
        STUN_VISUALS.clear(); TIMERS.clear();
        EX_BEAMS.clear(); CHAIN_FX.clear(); SKY_BEAMS.clear();
        DEATH_FX.clear(); SCATTERS.clear();
    }
}
