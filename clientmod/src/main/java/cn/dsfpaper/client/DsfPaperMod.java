package cn.dsfpaper.client;

import com.mojang.logging.LogUtils;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 单运行入口：不装服务端插件时，离线单人游戏（内置服务端）也能完整游玩，
 * 视觉与服务端插件完全一致：六张旋转长黄符、10 张环绕、追踪箭头、
 * 金色 BossBar + 动态边框 + ActionBar 剩余时间，以及定住所有生物与堆叠大招。
 */
public final class DsfPaperMod implements ModInitializer {

    private static final Logger LOG = LogUtils.getLogger();
    private static final long STUN_MS = 7000L;
    private static final double RANGE = 150.0;
    private static final double BURST_RADIUS = 35.0;

    private static final Map<UUID, Mob> FROZEN_MOBS = new HashMap<>();
    private static final Map<UUID, PlayerStun> PLAYER_STUNS = new HashMap<>();
    private static final Map<UUID, Long> FROZEN_UNTIL = new HashMap<>();
    private static final Map<UUID, Long> COOLDOWN = new HashMap<>();
    private static final Set<UUID> TRACKING = new HashSet<>();
    private static boolean receiversRegistered;

    private static final class PlayerStun {
        ServerPlayer player;
        Vec3 lock;
        long until;
    }

    @Override
    public void onInitialize() {
        DsfPaperItems.init();
        DsfPaperPayloads.register();

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            DsfPaperVisuals.setServer(server);
            if (receiversRegistered) return;
            receiversRegistered = true;
            ServerPlayNetworking.registerGlobalReceiver(DsfPaperPayloads.TrackToggle.TYPE,
                    (payload, ctx) -> toggle(ctx.player()));
            ServerPlayNetworking.registerGlobalReceiver(DsfPaperPayloads.Burst.TYPE,
                    (payload, ctx) -> burst(ctx.player()));
            ServerPlayNetworking.registerGlobalReceiver(DsfPaperPayloads.Fire.TYPE,
                    (payload, ctx) -> fire(ctx.player()));
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            DsfPaperVisuals.cleanup();
            DsfPaperVisuals.clearServer();
            FROZEN_MOBS.clear();
            FROZEN_UNTIL.clear();
            PLAYER_STUNS.clear();
            COOLDOWN.clear();
            TRACKING.clear();
        });

        // 手持符咒左键点实体/方块：取消原版攻击，不重复消耗
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hitResult) ->
                holdingTalisman(player, hand) ? InteractionResult.FAIL : InteractionResult.PASS);
        AttackBlockCallback.EVENT.register((player, level, hand, pos, direction) ->
                holdingTalisman(player, hand) ? InteractionResult.FAIL : InteractionResult.PASS);

        // 被定玩家：锁左右键
        UseItemCallback.EVENT.register((player, level, hand) ->
                isPlayerStunned(player) ? InteractionResult.FAIL : InteractionResult.PASS);
        UseBlockCallback.EVENT.register((player, level, hand, hitResult) ->
                isPlayerStunned(player) ? InteractionResult.FAIL : InteractionResult.PASS);
        UseEntityCallback.EVENT.register((player, level, hand, entity, hitResult) ->
                isPlayerStunned(player) ? InteractionResult.FAIL : InteractionResult.PASS);

        ServerTickEvents.START_SERVER_TICK.register(server -> tick());
        LOG.info("DsfPaper 单运行模式已就绪（完整视觉，离线单人可独立游玩）");
    }

    private static boolean holdingTalisman(Player p, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND) return false;
        ItemStack s = p.getMainHandItem();
        return s.getItem() == DsfPaperItems.STUN || s.getItem() == DsfPaperItems.TRACK;
    }

    public static boolean isPlayerStunned(Player p) {
        return PLAYER_STUNS.containsKey(p.getUUID());
    }

    /** 单次左键使用（与服务端插件左键逻辑一致） */
    private static void fire(ServerPlayer p) {
        ItemStack stack = p.getMainHandItem();
        boolean stun = stack.getItem() == DsfPaperItems.STUN;
        boolean track = stack.getItem() == DsfPaperItems.TRACK;
        if (!stun && !track) return;
        if (stun && stack.getCount() >= 60) return; // 60+ 交给长按大招
        if (isPlayerStunned(p)) return;

        long now = System.currentTimeMillis();
        Long cd = COOLDOWN.get(p.getUUID());
        int seconds = stun ? 10 : 14;
        if (cd != null && now < cd) return;

        stack.shrink(1); // 无论命中与否都消耗 1 张
        COOLDOWN.put(p.getUUID(), now + seconds * 1000L);
        p.getCooldowns().addCooldown(new ItemStack(Items.ENDER_PEARL), seconds * 20); // 末影珍珠读条

        if (stun) {
            LivingEntity target = findAimedLiving(p, RANGE, true);
            Vec3 end = target != null ? target.getEyePosition() : rayEnd(p, 30.0);
            final LivingEntity t = target;
            DsfPaperVisuals.launchStrips(p, end, () -> {
                if (t != null && !t.isRemoved()) apply(t, p);
            });
        } else {
            ServerPlayer target = TRACKING.contains(p.getUUID()) ? findScreenTarget(p) : null;
            Vec3 fallback = rayEnd(p, RANGE);
            final ServerPlayer t = target;
            DsfPaperVisuals.launchHoming(p, t, fallback, () -> {
                if (t != null && !t.isRemoved()) apply(t, p);
            });
            if (t != null) {
                p.displayClientMessage(Component.literal("§6符咒已发射，自动追踪 §e" + t.getName().getString()), false);
            }
        }
    }

    /** 命中：玩家锁位置/交互/指令（仅视角与聊天可用），生物直接冻结 AI */
    private static void apply(LivingEntity target, ServerPlayer caster) {
        UUID id = target.getUUID();
        if (FROZEN_MOBS.containsKey(id) || PLAYER_STUNS.containsKey(id)) return;
        if (target instanceof ServerPlayer sp) {
            PlayerStun st = new PlayerStun();
            st.player = sp;
            st.lock = sp.position();
            st.until = System.currentTimeMillis() + STUN_MS;
            PLAYER_STUNS.put(id, st);
            sp.setNoGravity(true); // 可停在半空
            sp.setDeltaMovement(Vec3.ZERO);
            DsfPaperVisuals.attachPlayerStun(sp, st.until);
            DsfPaperVisuals.startOrbit(sp, (int) (STUN_MS / 50));
            sp.displayClientMessage(Component.literal("§6你被定身符咒锁住了！只能转动视角，可以聊天。"), false);
        } else if (target instanceof Mob mob) {
            freeze(mob);
        }
    }

    /** 冻结一个生物（全部 Mob 类型）：AI 关闭即不移动、不攻击、不寻路 */
    private static void freeze(Mob mob) {
        UUID id = mob.getUUID();
        if (FROZEN_MOBS.containsKey(id)) return;
        mob.setNoAi(true);
        mob.setDeltaMovement(Vec3.ZERO);
        FROZEN_MOBS.put(id, mob);
        FROZEN_UNTIL.put(id, System.currentTimeMillis() + STUN_MS);
        DsfPaperVisuals.startOrbit(mob, (int) (STUN_MS / 50));
    }

    private static void tick() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, Mob>> it = FROZEN_MOBS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Mob> e = it.next();
            Mob mob = e.getValue();
            if (now >= FROZEN_UNTIL.getOrDefault(e.getKey(), 0L) || mob.isRemoved() || !mob.isAlive()) {
                if (!mob.isRemoved()) mob.setNoAi(false);
                FROZEN_UNTIL.remove(e.getKey());
                DsfPaperVisuals.stopOrbit(mob);
                it.remove();
                continue;
            }
            mob.setNoAi(true);
            mob.setDeltaMovement(Vec3.ZERO);
        }
        Iterator<Map.Entry<UUID, PlayerStun>> pit = PLAYER_STUNS.entrySet().iterator();
        while (pit.hasNext()) {
            PlayerStun st = pit.next().getValue();
            if (st.player.isRemoved() || now >= st.until) {
                st.player.setNoGravity(false);
                DsfPaperVisuals.detachPlayerStun(st.player);
                DsfPaperVisuals.stopOrbit(st.player);
                st.player.displayClientMessage(Component.literal("§7定身结束"), false);
                pit.remove();
                continue;
            }
            st.player.setDeltaMovement(Vec3.ZERO);
            if (st.player.position().distanceToSqr(st.lock) > 0.0001) {
                st.player.teleportTo(st.lock.x, st.lock.y, st.lock.z); // 只锁位置，保留视角
            }
        }
        DsfPaperVisuals.tick(now);

        // 追踪指标：屏幕内、无遮挡、离准星最近的玩家，头顶显示向下箭头
        for (UUID id : new HashSet<>(TRACKING)) {
            ServerPlayer viewer = viewerOf(id);
            if (viewer == null) continue;
            DsfPaperVisuals.setArrowTarget(viewer, findScreenTarget(viewer));
        }
    }

    private static ServerPlayer viewerOf(UUID id) {
        net.minecraft.server.MinecraftServer server = DsfPaperVisuals.server();
        return server == null ? null : server.getPlayerList().getPlayer(id);
    }

    private static void toggle(ServerPlayer p) {
        if (!TRACKING.add(p.getUUID())) {
            TRACKING.remove(p.getUUID());
            DsfPaperVisuals.setArrowTarget(p, null);
            p.displayClientMessage(Component.literal("§7追踪指标已关闭"), false);
        } else {
            p.displayClientMessage(Component.literal("§6追踪指标已开启（V 键切换）"), false);
        }
    }

    /** 长按 2 秒大招：半径 35 格，60-63 按堆叠数量定，64 全定；消耗整组 */
    private static void burst(ServerPlayer p) {
        ItemStack stack = p.getMainHandItem();
        if (stack.getItem() != DsfPaperItems.STUN) return; // 追踪符咒不生效
        int amount = stack.getCount();
        if (amount < 60 || isPlayerStunned(p)) return;

        long now = System.currentTimeMillis();
        Long cd = COOLDOWN.get(p.getUUID());
        if (cd != null && now < cd) return;
        stack.setCount(0); // 直接使用一整组
        COOLDOWN.put(p.getUUID(), now + 10_000L);
        p.getCooldowns().addCooldown(new ItemStack(Items.ENDER_PEARL), 200);

        Vec3 c = p.position();
        double r = BURST_RADIUS;
        AABB box = new AABB(c.x - r, c.y - r, c.z - r, c.x + r, c.y + r, c.z + r);
        List<Mob> list = new ArrayList<>(((ServerLevel) p.level()).getEntitiesOfClass(Mob.class, box));
        list.removeIf(m -> m.distanceTo(p) > r || isFrozen(m));
        list.sort(Comparator.comparingDouble(m -> m.distanceTo(p)));

        int limit = amount >= 64 ? list.size() : amount;
        int n = 0;
        for (Mob m : list) {
            if (n >= limit) break;
            apply(m, p);
            n++;
        }
        p.displayClientMessage(Component.literal(
                "§6大范围定身：半径 35 格内定住 " + n + " 个生物（消耗一整组）"), false);
        p.displayClientMessage(Component.literal("定 × " + n), true);
    }

    private static boolean isFrozen(Entity e) {
        return FROZEN_MOBS.containsKey(e.getUUID()) || PLAYER_STUNS.containsKey(e.getUUID());
    }

    /** 屏幕内、无遮挡、离准星最近（夹角最小）的玩家 */
    private static ServerPlayer findScreenTarget(ServerPlayer viewer) {
        Vec3 eye = viewer.getEyePosition();
        Vec3 dir = viewer.getViewVector(1.0f).normalize();
        ServerPlayer best = null;
        double bestDot = 0.6;
        net.minecraft.server.MinecraftServer server = DsfPaperVisuals.server();
        if (server == null) return null;
        for (ServerPlayer t : server.getPlayerList().getPlayers()) {
            if (t == viewer || t.isRemoved() || t.level() != viewer.level()) continue;
            Vec3 delta = t.getEyePosition().subtract(eye);
            double dist = delta.length();
            if (dist > RANGE || dist < 0.001) continue;
            double dot = dir.dot(delta.normalize());
            if (dot <= bestDot || blockedBefore(viewer, eye, t.getEyePosition(), dist)) continue;
            bestDot = dot;
            best = t;
        }
        return best;
    }

    /** 找出准星对准的任意生物（含玩家），要求无方块遮挡 */
    private static LivingEntity findAimedLiving(ServerPlayer shooter, double maxDistance, boolean requireSight) {
        Vec3 eye = shooter.getEyePosition();
        Vec3 dir = shooter.getViewVector(1.0f).normalize();
        Vec3 reach = eye.add(dir.scale(maxDistance));
        LivingEntity best = null;
        double bestAngle = Double.MAX_VALUE;
        for (LivingEntity target : ((ServerLevel) shooter.level()).getEntitiesOfClass(LivingEntity.class,
                new AABB(eye.x - maxDistance, eye.y - maxDistance, eye.z - maxDistance,
                        eye.x + maxDistance, eye.y + maxDistance, eye.z + maxDistance))) {
            if (target == shooter) continue;
            Vec3 delta = target.getEyePosition().subtract(eye);
            double dist = delta.length();
            if (dist > maxDistance || dist < 0.001) continue;
            double dot = dir.dot(delta.normalize());
            if (dot < 0.98) continue;
            if (target.getBoundingBox().clip(eye, reach).isEmpty()) continue;
            if (requireSight && blockedBefore(shooter, eye, target.getEyePosition(), dist)) continue;
            double angle = Math.acos(Math.min(1.0, Math.max(-1.0, dot)));
            if (angle < bestAngle) { bestAngle = angle; best = target; }
        }
        return best;
    }

    private static boolean blockedBefore(ServerPlayer shooter, Vec3 eye, Vec3 dest, double dist) {
        BlockHitResult hit = ((ServerLevel) shooter.level()).clip(new ClipContext(eye, dest,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, shooter));
        if (hit.getType() == HitResult.Type.MISS) return false;
        return hit.getLocation().distanceTo(eye) < dist - 0.8;
    }

    private static Vec3 rayEnd(ServerPlayer p, double maxDistance) {
        Vec3 eye = p.getEyePosition();
        Vec3 dir = p.getViewVector(1.0f).normalize();
        BlockHitResult hit = ((ServerLevel) p.level()).clip(new ClipContext(eye, eye.add(dir.scale(maxDistance)),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p));
        if (hit.getType() != HitResult.Type.MISS) return hit.getLocation();
        return eye.add(dir.scale(maxDistance));
    }
}
