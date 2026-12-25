package cn.dsfpaper.client;

import cn.dsfpaper.client.mixin.DisplayAccess;
import cn.dsfpaper.client.mixin.ItemDisplayAccess;
import com.mojang.math.Transformation;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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
 * 单机（内置服务端）完整视觉：与服务端插件 Visuals 一一对应。
 * 六张旋转长黄符 / 命中后渐隐 / 10 张黄符环绕 / 向下追踪箭头 /
 * 金色 BossBar + 动态金色边框粒子 + ActionBar「定 X.Xs」/ 自动追踪符咒穿墙跟随瞬移。
 */
public final class DsfPaperVisuals {

    private static final int GOLD = 0xFFFFC828; // 与插件 Color.fromRGB(255,200,40) 一致
    private static final double PER_TICK = 30.0 / 20.0;

    private static final class StripFlight {
        final List<Display.ItemDisplay> strips = new ArrayList<>();
        ServerLevel level;
        Vec3 start, dir;
        double total, traveled, perTick;
        Runnable onHit;
        int phase, fadeIndex, fadeWait;
    }

    private static final class Orbit {
        LivingEntity target;
        final List<Display.ItemDisplay> rings = new ArrayList<>();
        int ticksLeft;
        double angle;
    }

    private static final class Homing {
        Display.ItemDisplay display;
        Entity target;
        Vec3 lastKnown;
        Runnable onHit;
        double perTick;
        int ticks;
    }

    private static final class StunVisual {
        ServerPlayer player;
        long until;
        ServerBossEvent bar;
    }

    private static final List<StripFlight> FLIGHTS = new ArrayList<>();
    private static final List<Orbit> ORBITS = new ArrayList<>();
    private static final List<Homing> HOMINGS = new ArrayList<>();
    private static final Map<UUID, StunVisual> STUN_VISUALS = new HashMap<>();
    private static final Map<UUID, UUID> ARROW_TARGETS = new HashMap<>();
    private static final Map<UUID, Display.ItemDisplay> ARROWS = new HashMap<>();
    private static net.minecraft.server.MinecraftServer SERVER;

    private DsfPaperVisuals() { }

    /** 有图案的纸：用 item_model 组件指向 mod 内置模型 */
    private static ItemStack modelPaper(String model) {
        ItemStack stack = new ItemStack(Items.PAPER);
        stack.set(DataComponents.ITEM_MODEL, Identifier.fromNamespaceAndPath("dsfpaper", model));
        return stack;
    }

    private static Display.ItemDisplay spawn(ServerLevel level, Vec3 pos, ItemStack item) {
        Display.ItemDisplay d = new Display.ItemDisplay(EntityType.ITEM_DISPLAY, level);
        ((ItemDisplayAccess) d).dsfpaper$setItemStack(item);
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

    /** 六张长黄符边旋转边飞向准星/目标，命中后从使用者位置按顺序渐隐 */
    public static void launchStrips(ServerPlayer caster, Vec3 end, Runnable onHit) {
        ServerLevel level = (ServerLevel) caster.level();
        Vec3 start = caster.getEyePosition();
        Vec3 delta = end.subtract(start);
        double total = delta.length();
        if (total < 0.5) { if (onHit != null) onHit.run(); return; }
        StripFlight f = new StripFlight();
        f.level = level;
        f.start = start;
        f.dir = delta.normalize();
        f.total = total;
        f.perTick = PER_TICK;
        f.onHit = onHit;
        ItemStack strip = modelPaper("long_talisman");
        for (int i = 0; i < 6; i++) {
            f.strips.add(spawn(level, start.add(f.dir.scale(-i * 0.45)), strip));
        }
        FLIGHTS.add(f);
    }

    /** 追踪符咒：一张符咒自动追踪，可穿墙，目标瞬移后立即改向 */
    public static void launchHoming(ServerPlayer caster, Entity target, Vec3 fallback, Runnable onHit) {
        ServerLevel level = (ServerLevel) caster.level();
        Homing h = new Homing();
        h.display = spawn(level, caster.getEyePosition(), modelPaper("track_talisman"));
        h.target = target;
        h.lastKnown = target != null ? target.getEyePosition() : fallback;
        h.onHit = onHit;
        h.perTick = PER_TICK;
        HOMINGS.add(h);
    }

    /** 命中后目标周围环绕 10 张黄符 */
    public static void startOrbit(LivingEntity target, int ticks) {
        stopOrbit(target);
        ServerLevel level = levelOf(target);
        if (level == null) return;
        Orbit o = new Orbit();
        o.target = target;
        o.ticksLeft = ticks;
        ItemStack strip = modelPaper("long_talisman");
        for (int i = 0; i < 10; i++) o.rings.add(spawn(level, target.position(), strip));
        ORBITS.add(o);
    }

    public static void stopOrbit(LivingEntity target) {
        Iterator<Orbit> it = ORBITS.iterator();
        while (it.hasNext()) {
            Orbit o = it.next();
            if (!o.target.getUUID().equals(target.getUUID())) continue;
            for (Display.ItemDisplay d : o.rings) d.discard();
            it.remove();
        }
    }

    /** 玩家被定：金色 BossBar + 动态边框 + ActionBar 剩余时间 */
    public static void attachPlayerStun(ServerPlayer player, long until) {
        UUID id = player.getUUID();
        if (STUN_VISUALS.containsKey(id)) return;
        StunVisual v = new StunVisual();
        v.player = player;
        v.until = until;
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

    /** 目标头顶的向下箭头；传 null 移除 */
    public static void setArrowTarget(ServerPlayer viewer, ServerPlayer target) {
        UUID id = viewer.getUUID();
        if (target == null) {
            ARROW_TARGETS.remove(id);
            Display.ItemDisplay old = ARROWS.remove(id);
            if (old != null) old.discard();
        } else {
            ARROW_TARGETS.put(id, target.getUUID());
        }
    }

    public static void tick(long now) {
        tickStrips(now);
        tickOrbits();
        tickHomings(now);
        tickStunVisuals(now);
        tickArrows(now);
    }

    private static void tickStrips(long now) {
        Iterator<StripFlight> it = FLIGHTS.iterator();
        while (it.hasNext()) {
            StripFlight f = it.next();
            if (f.phase == 0) {
                f.traveled += f.perTick;
                for (int i = 0; i < f.strips.size(); i++) {
                    double d = Math.max(0, Math.min(f.total, f.traveled - i * 0.45));
                    Display.ItemDisplay disp = f.strips.get(i);
                    disp.teleportTo(f.start.x + f.dir.x * d, f.start.y + f.dir.y * d,
                            f.start.z + f.dir.z * d);
                    spin(disp, (float) (now / 90.0 + i * 0.6), 1.0f);
                }
                if (f.traveled >= f.total) {
                    if (f.onHit != null) f.onHit.run();
                    f.phase = 1;
                    for (int i = 0; i < f.strips.size(); i++) {
                        double d = f.total * (i + 1) / 7.0;
                        f.strips.get(i).teleportTo(f.start.x + f.dir.x * d,
                                f.start.y + f.dir.y * d, f.start.z + f.dir.z * d);
                    }
                }
            } else {
                if (++f.fadeWait % 4 == 0) {
                    if (f.fadeIndex < f.strips.size()) {
                        Display.ItemDisplay d = f.strips.get(f.fadeIndex++);
                        Vec3 p = d.position();
                        f.level.sendParticles(ParticleTypes.END_ROD, p.x, p.y, p.z,
                                6, 0.15, 0.15, 0.15, 0.02);
                        d.discard();
                    } else {
                        it.remove();
                    }
                }
            }
        }
    }

    private static void tickOrbits() {
        Iterator<Orbit> it = ORBITS.iterator();
        while (it.hasNext()) {
            Orbit o = it.next();
            if (--o.ticksLeft <= 0 || o.target.isRemoved() || !o.target.isAlive()) {
                for (Display.ItemDisplay d : o.rings) d.discard();
                it.remove();
                continue;
            }
            Vec3 c = o.target.position();
            for (int i = 0; i < o.rings.size(); i++) {
                double a = o.angle + i * (Math.PI * 2 / o.rings.size());
                o.rings.get(i).teleportTo(c.x + Math.cos(a) * 1.3,
                        c.y + 0.9 + Math.sin(a * 2) * 0.25,
                        c.z + Math.sin(a) * 1.3);
                spin(o.rings.get(i), (float) a, 1.0f);
            }
            o.angle += 0.16;
        }
    }

    private static void tickHomings(long now) {
        Iterator<Homing> it = HOMINGS.iterator();
        while (it.hasNext()) {
            Homing h = it.next();
            Vec3 cur = h.display.position();
            Vec3 dest;
            if (h.target != null && !h.target.isRemoved()) {
                dest = h.target.getEyePosition();
                h.lastKnown = dest; // 跟随瞬移
            } else {
                dest = h.lastKnown;
            }
            if (dest == null) { h.display.discard(); it.remove(); continue; }
            Vec3 v = dest.subtract(cur);
            if (v.length() < 1.3) {
                if (h.onHit != null) h.onHit.run();
                h.display.discard();
                it.remove();
                continue;
            }
            Vec3 step = v.normalize().scale(h.perTick);
            h.display.teleportTo(cur.x + step.x, cur.y + step.y, cur.z + step.z);
            spin(h.display, (float) (h.ticks * 0.35), 1.0f);
            if (++h.ticks > 220) { h.display.discard(); it.remove(); }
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
            double progress = Math.max(0.0, Math.min(1.0, left / 7.0));
            v.bar.setProgress((float) progress);
            v.bar.setName(Component.literal("定 ").withStyle(ChatFormatting.GOLD)
                    .append(Component.literal(String.format("%.1fs", left))
                            .withStyle(ChatFormatting.YELLOW)));
            v.player.displayClientMessage(Component.literal("定 ").withStyle(ChatFormatting.GOLD)
                    .append(Component.literal(String.format("%.1fs", left))
                            .withStyle(ChatFormatting.YELLOW)), true);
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
        ((ServerLevel) p.level()).sendParticles(new DustParticleOptions(GOLD, 1.2f),
                point.x, point.y, point.z, 1, 0, 0, 0, 0);
    }

    private static void tickArrows(long now) {
        for (Map.Entry<UUID, UUID> entry : new HashMap<>(ARROW_TARGETS).entrySet()) {
            UUID viewerId = entry.getKey();
            ServerPlayer viewer = viewerOf(viewerId);
            ServerPlayer target = viewerOf(entry.getValue());
            Display.ItemDisplay arrow = ARROWS.get(viewerId);
            if (viewer == null || target == null || viewer.isRemoved() || target.isRemoved()
                    || viewer.level() != target.level()) {
                if (arrow != null) { arrow.discard(); ARROWS.remove(viewerId); }
                continue;
            }
            if (arrow == null || arrow.isRemoved()) {
                arrow = spawn((ServerLevel) viewer.level(),
                        new Vec3(target.getX(), target.getY() + 2.5, target.getZ()),
                        modelPaper("track_arrow"));
                ARROWS.put(viewerId, arrow);
            }
            double bob = Math.sin(now / 200.0) * 0.12;
            arrow.teleportTo(target.getX(), target.getY() + target.getBbHeight() + 0.6 + bob,
                    target.getZ());
            spin(arrow, (float) (now / 400.0), 1.0f);
        }
    }

    /** 从实体取服务端世界（简单封装，避免重复 cast） */
    private static ServerLevel levelOf(Entity e) {
        return e.level() instanceof ServerLevel sl ? sl : null;
    }

    public static void setServer(net.minecraft.server.MinecraftServer server) {
        SERVER = server;
    }

    public static void clearServer() {
        SERVER = null;
    }

    public static net.minecraft.server.MinecraftServer server() {
        return SERVER;
    }

    private static ServerPlayer viewerOf(UUID id) {
        return SERVER == null ? null : SERVER.getPlayerList().getPlayer(id);
    }

    public static void cleanup() {
        for (StripFlight f : FLIGHTS) for (Display.ItemDisplay d : f.strips) d.discard();
        for (Orbit o : ORBITS) for (Display.ItemDisplay d : o.rings) d.discard();
        for (Homing h : HOMINGS) h.display.discard();
        for (Display.ItemDisplay d : ARROWS.values()) d.discard();
        for (StunVisual v : STUN_VISUALS.values()) v.bar.removeAllPlayers();
        FLIGHTS.clear(); ORBITS.clear(); HOMINGS.clear();
        ARROWS.clear(); ARROW_TARGETS.clear(); STUN_VISUALS.clear();
    }
}
