package cn.dsfpaper.client;

import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 单机（内置服务端）完整视觉：与服务端插件同参数同节奏。
 * 仙逆风金色粒子发射特效、命中 3D 球形环绕粒子、放大追踪箭头光柱、
 * 金色 BossBar + 动态金色边框 + ActionBar「定 X.Xs」。
 */
public final class DsfPaperVisuals {

    private static final int GOLD = 0xFFFFC828;
    private static final int GOLD_BRIGHT = 0xFFFFEB78;
    private static final DustParticleOptions DUST = new DustParticleOptions(GOLD, 1.6f);
    private static final DustParticleOptions DUST_BRIGHT = new DustParticleOptions(GOLD_BRIGHT, 2.2f);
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
    }

    private static final class Sphere {
        LivingEntity target;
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
    }

    private static final List<Beam> BEAMS = new ArrayList<>();
    private static final List<Sphere> SPHERES = new ArrayList<>();
    private static final Map<UUID, StunVisual> STUN_VISUALS = new HashMap<>();
    private static final Map<UUID, Arrow> ARROW_TARGETS = new HashMap<>();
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

    // ---------- 粒子工具 ----------

    private static void particle(ServerLevel l, ParticleOptions o, Vec3 p, int count, double spread) {
        l.sendParticles(o, p.x, p.y, p.z, count, spread, spread, spread, 0);
    }

    /** 仙逆风金色光核：双层旋转环 + 放射光带 + 中心亮点（垂直于 dir 平面） */
    private static void goldCore(ServerLevel l, Vec3 center, Vec3 dir, double radius, double spin, int spokes) {
        Vec3 right = dir.cross(new Vec3(0, 1, 0));
        if (right.lengthSqr() < 0.001) right = new Vec3(1, 0, 0);
        right = right.normalize();
        Vec3 up = right.cross(dir).normalize();
        for (int ring = 0; ring < 2; ring++) {
            double r = radius * (ring == 0 ? 1.0 : 0.62);
            for (int i = 0; i < 18; i++) {
                double a = spin * (ring == 0 ? 1 : -1.6) + i * Math.PI * 2 / 18;
                Vec3 p = center.add(right.scale(Math.cos(a) * r)).add(up.scale(Math.sin(a) * r));
                particle(l, ring == 0 ? DUST : DUST_BRIGHT, p, 1, 0);
            }
        }
        for (int s = 0; s < spokes; s++) {
            double a = spin * 1.3 + s * Math.PI * 2 / spokes;
            for (double d = 0.35; d <= 2.4; d += 0.32) {
                Vec3 p = center.add(right.scale(Math.cos(a) * radius * d))
                        .add(up.scale(Math.sin(a) * radius * d))
                        .add(dir.scale(Math.sin(a * 3 + spin) * 0.18));
                particle(l, DUST, p, 1, 0);
            }
        }
        particle(l, ParticleTypes.END_ROD, center, 3, 0.1);
    }

    /** 命中瞬间大爆发：金色球壳 + 放射束 + 音效 */
    private static void burstFx(ServerLevel l, Vec3 center, Vec3 dir) {
        for (int i = 0; i < 40; i++) {
            double a = i * 2.399963;
            double y = 1 - 2.0 * (i + 0.5) / 40;
            double r = Math.sqrt(Math.max(0, 1 - y * y));
            particle(l, DUST_BRIGHT, center.add(Math.cos(a) * r * 1.5, y * 1.5, Math.sin(a) * r * 1.5),
                    2, 0.03);
        }
        goldCore(l, center, dir, 1.1, 0, 8);
    }

    // ---------- 发射 ----------

    /** 普通符咒：金色能量团沿准星/目标方向以 30 格/秒推进，命中后残迹按顺序渐隐 */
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
        BEAMS.add(b);
        playCast(caster);
    }

    /** 追踪符咒：金色光带自动追踪，可穿墙、跟随瞬移 */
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
        BEAMS.add(b);
        playCast(caster);
    }

    // ---------- 3D 球形环绕 ----------

    /** 命中后 3D 球形环绕粒子（替换单向 10 张黄符环绕） */
    public static void startSphere(LivingEntity target, int ticks) {
        stopSphere(target);
        Sphere s = new Sphere();
        s.target = target;
        s.ticksLeft = ticks;
        SPHERES.add(s);
    }

    public static void stopSphere(LivingEntity target) {
        SPHERES.removeIf(s -> s.target.getUUID().equals(target.getUUID()));
    }

    private static void drawSphere(Sphere s) {
        ServerLevel l = (ServerLevel) s.target.level();
        Vec3 c = s.target.position().add(0, 1.0, 0);
        double radius = Math.max(1.3, s.target.getBbHeight() * 0.9);
        int n = 36;
        for (int i = 0; i < n; i++) {
            double a = i * 2.399963 + s.phase;
            double y = 1 - 2.0 * (i + 0.5) / n;
            double r = Math.sqrt(Math.max(0, 1 - y * y));
            particle(l, i % 4 == 0 ? DUST_BRIGHT : DUST,
                    c.add(Math.cos(a) * r * radius, y * radius, Math.sin(a) * r * radius), 1, 0);
        }
        for (int ring = 0; ring < 2; ring++) {
            for (int i = 0; i < 20; i++) {
                double a = i * Math.PI * 2 / 20 + s.phase * (ring == 0 ? 1.5 : -1.1);
                double x = Math.cos(a) * radius, z = Math.sin(a) * radius;
                double y = ring == 0 ? 0 : x * 0.55;
                particle(l, ParticleTypes.END_ROD, c.add(x, y, z), 1, 0);
            }
        }
        s.phase += 0.12;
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

    // ---------- 追踪箭头（放大 + 光柱，远处可见） ----------

    public static void setArrowTarget(ServerPlayer viewer, Entity target) {
        UUID id = viewer.getUUID();
        if (target == null) { ARROW_TARGETS.remove(id); return; }
        Arrow a = new Arrow();
        a.viewer = viewer;
        a.target = target;
        ARROW_TARGETS.put(id, a);
    }

    private static void drawArrow(Arrow a, long now) {
        ServerPlayer viewer = a.viewer;
        Entity t = a.target;
        if (viewer.isRemoved() || t.isRemoved() || viewer.level() != t.level()) return;
        ServerLevel l = (ServerLevel) viewer.level();
        double x = t.getX(), y = t.getY() + t.getBbHeight() + 1.8, z = t.getZ();
        double bob = Math.sin(now / 200.0) * 0.18;
        y += bob;
        // 向下的大箭头（放大 3 倍，远处也看得清）
        for (int i = 0; i <= 6; i++) {
            double d = i * 0.45;
            particle(l, DUST_BRIGHT, new Vec3(x - d, y + d * 0.9, z), 2, 0);
            particle(l, DUST_BRIGHT, new Vec3(x + d, y + d * 0.9, z), 2, 0);
        }
        particle(l, DUST_BRIGHT, new Vec3(x, y - 0.3, z), 4, 0.15);
        // 金色光柱
        for (int i = 0; i < 8; i++) {
            particle(l, DUST, new Vec3(x, y + 0.5 + i * 0.55, z), 2, 0.05);
        }
    }

    // ---------- tick ----------

    public static void tick(long now) {
        tickBeams();
        tickSpheres();
        tickStunVisuals(now);
        for (Arrow a : new ArrayList<>(ARROW_TARGETS.values())) drawArrow(a, now);
    }

    private static void tickBeams() {
        Iterator<Beam> it = BEAMS.iterator();
        while (it.hasNext()) {
            Beam b = it.next();
            if (b.phase == 0) {
                b.ticks++;
                b.spin += 0.28;
                Vec3 dest;
                if (b.target != null) {
                    if (!b.target.isRemoved()) { dest = b.target.getEyePosition(); b.lastKnown = dest; }
                    else dest = b.lastKnown;
                    if (dest == null) { it.remove(); continue; }
                } else {
                    b.traveled += b.perTick;
                    dest = b.start.add(b.dir.scale(b.total));
                }
                Vec3 v = dest.subtract(b.cur);
                double remaining = v.length();
                if (remaining < 1.3 || (b.target == null && b.traveled >= b.total)) {
                    Vec3 d = b.dir.lengthSqr() > 0 ? b.dir : new Vec3(0, 1, 0);
                    burstFx(b.level, dest, d);
                    if (b.onHit != null) b.onHit.run();
                    b.phase = 1;
                    b.total = b.cur.distanceTo(b.start);
                    continue;
                }
                b.dir = v.normalize();
                b.cur = b.cur.add(b.dir.scale(Math.min(b.perTick, remaining)));
                goldCore(b.level, b.cur, b.dir, 0.9, b.spin, 6);
                for (int t = 1; t <= 3; t++) {
                    particle(b.level, DUST, b.cur.subtract(b.dir.scale(t * 0.6)), 2, 0.12);
                }
                if (b.ticks > 400) b.phase = 1;
            } else {
                if (++b.fadeWait % 3 == 0) {
                    Vec3 p = b.start.add(b.dir.scale(b.total * (b.fadeIndex + 1) / 10.0));
                    particle(b.level, ParticleTypes.END_ROD, p, 4, 0.15);
                    if (++b.fadeIndex >= 10 || b.total <= 0) it.remove();
                }
            }
        }
    }

    private static void tickSpheres() {
        Iterator<Sphere> it = SPHERES.iterator();
        while (it.hasNext()) {
            Sphere s = it.next();
            if (--s.ticksLeft <= 0 || s.target.isRemoved() || !s.target.isAlive()) { it.remove(); continue; }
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
        for (StunVisual v : STUN_VISUALS.values()) v.bar.removeAllPlayers();
        BEAMS.clear(); SPHERES.clear(); ARROW_TARGETS.clear(); STUN_VISUALS.clear();
    }
}
