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
    private static final long TRACK_STUN_MS = 10000L;
    private static final long STUN_CD_MS = 10000L;
    private static final long TRACK_CD_MS = 15000L;
    private static final long EXORCISM_CD_MS = 15000L;
    private static final long EXORCISM_HOLD_MS = 8000L;
    private static final double RANGE = 150.0;
    private static final double BURST_RADIUS = 35.0;
    private static final double CHAIN_RADIUS = 2.0;

    private static final Map<UUID, Mob> FROZEN_MOBS = new HashMap<>();
    private static final Map<UUID, PlayerStun> PLAYER_STUNS = new HashMap<>();
    private static final Map<UUID, Long> FROZEN_UNTIL = new HashMap<>();
    private static final Map<UUID, Long> STUN_CD = new HashMap<>();
    private static final Map<UUID, Long> TRACK_CD = new HashMap<>();
    private static final Map<UUID, Long> EXORCISM_CD = new HashMap<>();
    private static final Set<UUID> TRACKING = new HashSet<>();
    /** /ds debug 开启者：生存模式下也不消耗物品、不进冷却 */
    private static final Set<UUID> DEBUG = new HashSet<>();
    /** 化魔指连锁后临时定住的生物（独立于符咒定身，不会触发结束爆炸） */
    private static final Map<UUID, LivingEntity> EXORCISM_HELD = new HashMap<>();
    private static final Map<UUID, Vec3> EXORCISM_LOCK = new HashMap<>();
    private static final Map<UUID, Long> EXORCISM_UNTIL = new HashMap<>();
    private static final List<Delayed> DELAYED = new ArrayList<>();

    private static final class Delayed {
        int left;
        final Runnable run;
        Delayed(int left, Runnable run) { this.left = left; this.run = run; }
    }

    private static void schedule(int ticks, Runnable run) {
        DELAYED.add(new Delayed(Math.max(1, ticks), run));
    }

    private static final class PlayerStun {
        ServerPlayer player;
        Vec3 lock;
        long until;
    }

    @Override
    public void onInitialize() {
        DsfPaperItems.init();
        DsfPaperPayloads.register();

        // 必须在 mod 初始化期注册：服务端会在 play 握手时把已注册通道通过
        // minecraft:register 告知客户端，客户端 ClientPlayNetworking.canSend 才为 true。
        // 放到 SERVER_STARTED 会晚于内置服务端握手，导致所有通道被判为不可用。
        ServerPlayNetworking.registerGlobalReceiver(DsfPaperPayloads.TrackToggle.TYPE,
                (payload, ctx) -> toggle(ctx.player()));
        ServerPlayNetworking.registerGlobalReceiver(DsfPaperPayloads.Burst.TYPE,
                (payload, ctx) -> burst(ctx.player()));
        ServerPlayNetworking.registerGlobalReceiver(DsfPaperPayloads.Fire.TYPE,
                (payload, ctx) -> fire(ctx.player()));
        // /ds debug：仅 OP（权限等级 2），开启后生存模式免消耗免冷却
        net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) ->
                        dispatcher.register(net.minecraft.commands.Commands.literal("ds")
                                .then(net.minecraft.commands.Commands.literal("debug")
                                        // 1.21.11 权限改为 PermissionProviderCheck；此级即 OP 级
                                        .requires(net.minecraft.commands.Commands.hasPermission(
                                                net.minecraft.commands.Commands.LEVEL_GAMEMASTERS))
                                        .executes(ctx -> {
                                    net.minecraft.commands.CommandSourceStack src = ctx.getSource();
                                    if (!(src.getEntity() instanceof ServerPlayer p)) {
                                        src.sendFailure(Component.literal("§c仅玩家可用"));
                                        return 0;
                                    }
                                    boolean on = DEBUG.add(p.getUUID());
                                    if (!on) DEBUG.remove(p.getUUID());
                                    final String msg = on
                                            ? "§6调试模式已开启：生存模式下使用不消耗物品、不进入冷却"
                                            : "§7调试模式已关闭";
                                    src.sendSuccess(() -> Component.literal(msg), false);
                                    return 1;
                                }))));
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            DsfPaperVisuals.cleanup();
            DsfPaperVisuals.clearServer();
            FROZEN_MOBS.clear();
            FROZEN_UNTIL.clear();
            PLAYER_STUNS.clear();
            STUN_CD.clear();
            TRACK_CD.clear();
            EXORCISM_CD.clear();
            EXORCISM_HELD.clear();
            EXORCISM_LOCK.clear();
            EXORCISM_UNTIL.clear();
            DELAYED.clear();
            DEBUG.clear();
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

        ServerTickEvents.START_SERVER_TICK.register(server -> {
            DsfPaperVisuals.setServer(server); // 不依赖生命周期事件时序
            tick();
        });
        LOG.info("DsfPaper 单运行模式已就绪（完整视觉，离线单人可独立游玩）");
    }

    private static boolean holdingTalisman(Player p, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND) return false;
        ItemStack s = p.getMainHandItem();
        return s.getItem() == DsfPaperItems.STUN || s.getItem() == DsfPaperItems.TRACK
                || s.getItem() == DsfPaperItems.EXORCISM;
    }

    public static boolean isPlayerStunned(Player p) {
        return PLAYER_STUNS.containsKey(p.getUUID());
    }

    /** 创造模式或调试模式：使用不消耗物品；仅调试模式额外免除冷却 */
    private static boolean noConsume(ServerPlayer p) {
        return DEBUG.contains(p.getUUID()) || p.isCreative();
    }

    private static boolean noCooldown(ServerPlayer p) {
        return DEBUG.contains(p.getUUID());
    }

    /** 单次左键使用（与服务端插件左键逻辑一致） */
    private static void fire(ServerPlayer p) {
        ItemStack stack = p.getMainHandItem();
        boolean stun = stack.getItem() == DsfPaperItems.STUN;
        boolean track = stack.getItem() == DsfPaperItems.TRACK;
        boolean exorcism = stack.getItem() == DsfPaperItems.EXORCISM;
        if (!stun && !track && !exorcism) return;
        if (isPlayerStunned(p)) return; // 60+ 短按同样可单发，长按才走大招
        if (exorcism) { fireExorcism(p); return; }

        long now = System.currentTimeMillis();
        boolean freeCd = noCooldown(p);
        boolean freeUse = noConsume(p);
        Map<UUID, Long> cdMap = stun ? STUN_CD : TRACK_CD;
        int seconds = stun ? 10 : 15;
        Long cd = cdMap.get(p.getUUID());
        if (!freeCd && cd != null && now < cd) {
            p.displayClientMessage(Component.literal(
                    "§7" + (stun ? "符咒" : "追踪符咒") + "冷却 "
                            + String.format("%.1fs", (cd - now) / 1000.0)), true);
            return;
        }

        if (!freeUse) stack.shrink(1); // 创造 / 调试不消耗
        if (!freeCd) {
            cdMap.put(p.getUUID(), now + seconds * 1000L);
            // 两套读条用不同物品，互不干扰
            p.getCooldowns().addCooldown(
                    new ItemStack(stun ? Items.ENDER_PEARL : Items.ENDER_EYE), seconds * 20);
        }

        if (stun) {
            LivingEntity target = findAimedLiving(p, RANGE, true);
            Vec3 end = target != null ? target.getEyePosition() : rayEnd(p, 30.0);
            final LivingEntity t = target;
            DsfPaperVisuals.launchStrips(p, end, () -> {
                if (t != null && !t.isRemoved()) applyHit(t, p, STUN_MS);
            });
        } else {
            LivingEntity target = TRACKING.contains(p.getUUID()) ? findScreenTarget(p) : null;
            Vec3 fallback = rayEnd(p, RANGE);
            final LivingEntity t = target;
            DsfPaperVisuals.launchHoming(p, t, fallback, () -> {
                if (t != null && !t.isRemoved()) applyHit(t, p, TRACK_STUN_MS);
            });
            if (t != null) {
                p.displayClientMessage(Component.literal("§6符咒已发射，自动追踪 §e" + t.getName().getString()), false);
            }
        }
    }

    /** 化魔指左键：发射符咒光束，独立冷却，不干扰两套符咒 */
    private static void fireExorcism(ServerPlayer p) {
        long now = System.currentTimeMillis();
        boolean freeCd = noCooldown(p);
        boolean freeUse = noConsume(p);
        Long cd = EXORCISM_CD.get(p.getUUID());
        if (!freeCd && cd != null && now < cd) {
            p.displayClientMessage(Component.literal(
                    "§7化魔指冷却 " + String.format("%.1fs", (cd - now) / 1000.0)), true);
            return;
        }
        ItemStack stack = p.getMainHandItem();
        if (!freeUse) stack.shrink(1); // 创造 / 调试不消耗
        if (!freeCd) {
            EXORCISM_CD.put(p.getUUID(), now + EXORCISM_CD_MS);
            p.getCooldowns().addCooldown(new ItemStack(Items.NETHER_STAR), 15 * 20);
        }

        LivingEntity target = findAimedLiving(p, RANGE, true);
        Vec3 end = target != null ? target.getEyePosition() : rayEnd(p, 30.0);
        final LivingEntity t = target;
        DsfPaperVisuals.launchExorcismBeam(p, end, () -> {
            if (t != null && !t.isRemoved()) exorcismChain(p, t);
        });
    }

    /** 递归连锁：2 格内其它生物继续 2 格连锁，以此类推；用 visited 防死循环 */
    private static void exorcismChain(ServerPlayer caster, LivingEntity first) {
        List<LivingEntity> order = new ArrayList<>();
        Map<UUID, UUID> parentOf = new HashMap<>();
        Set<UUID> seen = new HashSet<>();
        java.util.Deque<LivingEntity> queue = new java.util.ArrayDeque<>();
        order.add(first);
        seen.add(first.getUUID());
        queue.add(first);
        while (!queue.isEmpty() && order.size() < 128) {
            LivingEntity cur = queue.poll();
            Vec3 c = cur.position();
            AABB box = new AABB(c.x - CHAIN_RADIUS, c.y - CHAIN_RADIUS, c.z - CHAIN_RADIUS,
                    c.x + CHAIN_RADIUS, c.y + CHAIN_RADIUS, c.z + CHAIN_RADIUS);
            for (LivingEntity le : cur.level().getEntitiesOfClass(LivingEntity.class, box)) {
                if (le == caster || le == cur || seen.contains(le.getUUID())) continue;
                if (le.isRemoved() || !le.isAlive()) continue;
                if (le.position().distanceTo(c) > CHAIN_RADIUS) continue;
                seen.add(le.getUUID());
                parentOf.put(le.getUUID(), cur.getUUID());
                order.add(le);
                queue.add(le);
            }
        }
        notifyChain(caster, order.size());
        DsfPaperVisuals.chainFx(order, parentOf, () -> finishExorcism(caster, order));
    }

    private static void notifyChain(ServerPlayer caster, int n) {
        caster.displayClientMessage(Component.literal(
                "§6化魔指：连锁 " + n + " 个生物，符咒光链展开中…"), false);
    }

    /** 连锁结束：全部定住，随后每个生物各挨一次天降光柱 */
    private static void finishExorcism(ServerPlayer caster, List<LivingEntity> order) {
        long until = System.currentTimeMillis() + EXORCISM_HOLD_MS;
        int i = 0;
        for (LivingEntity le : order) {
            if (le == caster || le.isRemoved() || !le.isAlive()) continue;
            UUID id = le.getUUID();
            EXORCISM_HELD.put(id, le);
            EXORCISM_LOCK.put(id, le.position());
            EXORCISM_UNTIL.put(id, until);
            if (le instanceof Mob m) m.setNoAi(true);
            le.setDeltaMovement(Vec3.ZERO);
            DsfPaperVisuals.startSphere(le, (int) (EXORCISM_HOLD_MS / 50));
            DsfPaperVisuals.startTimer(le, until);
            final LivingEntity victim = le;
            schedule(i * 3, () -> {
                if (victim.isRemoved() || !victim.isAlive()) return;
                DsfPaperVisuals.skyBeam(victim, () -> slay(victim));
            });
            i++;
        }
    }

    /** 光柱命中：直接斩杀，脚下旋转法阵 + 冲击波 */
    private static void slay(LivingEntity victim) {
        UUID id = victim.getUUID();
        EXORCISM_HELD.remove(id);
        EXORCISM_LOCK.remove(id);
        EXORCISM_UNTIL.remove(id);
        DsfPaperVisuals.stopSphere(victim);
        DsfPaperVisuals.stopTimer(victim);
        if (victim instanceof Mob m) m.setNoAi(false);
        if (victim.isRemoved() || !victim.isAlive()) return;
        ServerLevel level = (ServerLevel) victim.level();
        victim.hurtServer(level, level.damageSources().generic(), Float.MAX_VALUE);
        DsfPaperVisuals.deathCircle(victim);
    }

    /** 符咒命中：本体 + 2 格内其它生物一并被定（不递归连锁） */
    private static void applyHit(LivingEntity target, ServerPlayer caster, long ms) {
        chainStun(target, caster, ms);
        apply(target, caster, ms, true);
    }

    private static void chainStun(LivingEntity center, ServerPlayer caster, long ms) {
        Vec3 c = center.position();
        AABB box = new AABB(c.x - 2, c.y - 2, c.z - 2, c.x + 2, c.y + 2, c.z + 2);
        for (LivingEntity le : center.level().getEntitiesOfClass(LivingEntity.class, box)) {
            if (le == center || le == caster) continue; // 使用者不会被自己符咒定住
            if (le.position().distanceTo(c) > 2.0) continue;
            apply(le, caster, ms, false);
        }
    }

    /** 命中：玩家锁位置/交互/指令（仅视角与聊天可用），生物直接冻结 AI；两种符咒命中定时叠加 */
    private static void apply(LivingEntity target, ServerPlayer caster, long ms) {
        apply(target, caster, ms, true);
    }

    private static void apply(LivingEntity target, ServerPlayer caster, long ms, boolean sound) {
        // 施法者永远不会被自己的符咒定住，但其它玩家照常被定
        if (caster != null && target.getUUID().equals(caster.getUUID())) return;
        UUID id = target.getUUID();
        if (sound) DsfPaperVisuals.playHit((ServerLevel) target.level(), target.position());
        PlayerStun st = PLAYER_STUNS.get(id);
        if (st != null) {
            st.until += ms;
            DsfPaperVisuals.attachPlayerStun(st.player, st.until, ms / 1000.0);
            DsfPaperVisuals.startSphere(st.player, (int) ((st.until - System.currentTimeMillis()) / 50));
            DsfPaperVisuals.updateTimer(st.player, st.until);
            st.player.displayClientMessage(Component.literal(
                    "§6定身时长叠加 +" + (ms / 1000) + "s"), false);
            return;
        }
        Mob old = FROZEN_MOBS.get(id);
        if (old != null) {
            Long until = FROZEN_UNTIL.get(id);
            long base = until == null ? System.currentTimeMillis() : until;
            FROZEN_UNTIL.put(id, base + ms);
            DsfPaperVisuals.startSphere(old, (int) ((base + ms - System.currentTimeMillis()) / 50));
            DsfPaperVisuals.updateTimer(old, base + ms);
            return;
        }
        if (target instanceof ServerPlayer sp) {
            st = new PlayerStun();
            st.player = sp;
            st.lock = sp.position();
            st.until = System.currentTimeMillis() + ms;
            PLAYER_STUNS.put(id, st);
            sp.setNoGravity(true); // 可停在半空
            sp.setDeltaMovement(Vec3.ZERO);
            DsfPaperVisuals.attachPlayerStun(sp, st.until, ms / 1000.0);
            DsfPaperVisuals.startSphere(sp, (int) (ms / 50));
            DsfPaperVisuals.startTimer(sp, st.until);
            sp.displayClientMessage(Component.literal("§6你被定身符咒锁住了！只能转动视角，可以聊天。"), false);
        } else if (target instanceof Mob mob) {
            freeze(mob, ms);
        }
    }

    /** 冻结一个生物（全部 Mob 类型）：AI 关闭即不移动、不攻击、不寻路 */
    private static void freeze(Mob mob, long ms) {
        UUID id = mob.getUUID();
        if (FROZEN_MOBS.containsKey(id)) return;
        mob.setNoAi(true);
        mob.setDeltaMovement(Vec3.ZERO);
        FROZEN_MOBS.put(id, mob);
        FROZEN_UNTIL.put(id, System.currentTimeMillis() + ms);
        DsfPaperVisuals.startSphere(mob, (int) (ms / 50));
        DsfPaperVisuals.startTimer(mob, System.currentTimeMillis() + ms);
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
                DsfPaperVisuals.stopSphere(mob);
                DsfPaperVisuals.stopTimer(mob);
                if (!mob.isRemoved() && mob.isAlive()) explode(mob);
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
                DsfPaperVisuals.stopSphere(st.player);
                DsfPaperVisuals.stopTimer(st.player);
                st.player.displayClientMessage(Component.literal("§7定身结束"), false);
                if (!st.player.isRemoved()) explode(st.player);
                pit.remove();
                continue;
            }
            st.player.setDeltaMovement(Vec3.ZERO);
            if (st.player.position().distanceToSqr(st.lock) > 0.0001) {
                st.player.teleportTo(st.lock.x, st.lock.y, st.lock.z); // 只锁位置，保留视角
            }
        }
        tickExorcismHeld(now);
        tickDelayed();
        tickIndicators(now); // 先更新箭头目标，本 tick 立即生效
        DsfPaperVisuals.tick(now);
    }

    /** 化魔指连锁后的临时定身：压制 AI 并把外力位移拉回锁点，斩杀后由 slay 移除 */
    private static void tickExorcismHeld(long now) {
        Iterator<Map.Entry<UUID, LivingEntity>> it = EXORCISM_HELD.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, LivingEntity> e = it.next();
            UUID id = e.getKey();
            LivingEntity le = e.getValue();
            if (le.isRemoved() || !le.isAlive() || now >= EXORCISM_UNTIL.getOrDefault(id, 0L)) {
                if (le instanceof Mob m && !le.isRemoved()) m.setNoAi(false);
                DsfPaperVisuals.stopSphere(le);
                DsfPaperVisuals.stopTimer(le);
                it.remove();
                EXORCISM_LOCK.remove(id);
                EXORCISM_UNTIL.remove(id);
                continue;
            }
            if (le instanceof Mob m) m.setNoAi(true);
            le.setDeltaMovement(Vec3.ZERO);
            Vec3 lock = EXORCISM_LOCK.get(id);
            if (lock != null && le.position().distanceToSqr(lock) > 0.01) {
                le.teleportTo(lock.x, lock.y, lock.z);
            }
        }
    }

    private static void tickDelayed() {
        Iterator<Delayed> it = DELAYED.iterator();
        while (it.hasNext()) {
            Delayed d = it.next();
            if (--d.left > 0) continue;
            it.remove();
            try { d.run.run(); } catch (Throwable t) { LOG.warn("化魔指延迟任务异常: {}", t.toString()); }
        }
    }

    /** 定身结束：半径 1 格爆开伤害，玩家 2 / 中立或普通动物 4 / 怪物 16 */
    private static void explode(LivingEntity center) {
        ServerLevel level = (ServerLevel) center.level();
        Vec3 c = center.position();
        List<LivingEntity> affected = new ArrayList<>();
        AABB box = new AABB(c.x - 1, c.y - 1, c.z - 1, c.x + 1, c.y + 1, c.z + 1);
        for (LivingEntity le : level.getEntitiesOfClass(LivingEntity.class, box)) {
            if (le == center || le.position().distanceTo(c) > 1.0) continue;
            affected.add(le);
        }
        damageByKind(center, level);
        for (LivingEntity le : affected) damageByKind(le, level);
        // 死亡则符咒散开，没死才用现在的爆点特效
        if (!center.isAlive() || center.isRemoved()) DsfPaperVisuals.scatterTalismans(level, c);
        else DsfPaperVisuals.playExplode(level, c);
        for (LivingEntity le : affected) {
            if (!le.isAlive() || le.isRemoved()) {
                DsfPaperVisuals.scatterTalismans(level, le.position());
            }
        }
    }

    private static void damageByKind(LivingEntity le, ServerLevel level) {
        float dmg;
        if (le instanceof ServerPlayer) dmg = 2.0f;
        else if (le instanceof net.minecraft.world.entity.monster.Enemy) dmg = 16.0f;
        else dmg = 4.0f;
        le.hurtServer(level, level.damageSources().generic(), dmg);
    }

    /** 每 tick 刷新：追踪箭头指向 + 冷却读条提示 + 指标 HUD */
    private static void tickIndicators(long now) {
        net.minecraft.server.MinecraftServer server = DsfPaperVisuals.server();
        if (server == null) return;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (isPlayerStunned(p)) continue; // 「定 X.Xs」由 Visuals 负责
            boolean tracking = TRACKING.contains(p.getUUID());
            LivingEntity target = tracking ? findScreenTarget(p) : null;
            if (tracking) DsfPaperVisuals.setArrowTarget(p, target);

            ItemStack hand = p.getMainHandItem();
            boolean stunHand = hand.getItem() == DsfPaperItems.STUN;
            boolean trackHand = hand.getItem() == DsfPaperItems.TRACK;
            boolean exoHand = hand.getItem() == DsfPaperItems.EXORCISM;
            Long cd = stunHand ? STUN_CD.get(p.getUUID())
                    : trackHand ? TRACK_CD.get(p.getUUID())
                    : exoHand ? EXORCISM_CD.get(p.getUUID()) : null;
            if ((stunHand || trackHand || exoHand) && cd != null && now < cd) {
                String label = stunHand ? "符咒" : trackHand ? "追踪符咒" : "化魔指";
                p.displayClientMessage(Component.literal(
                        "§7" + label + "冷却 "
                                + String.format("%.1fs", (cd - now) / 1000.0)), true);
            } else if (tracking) {
                // 指向信息由客户端固定大小 HUD 绘制，这里只提示开关状态
                p.displayClientMessage(Component.literal("§6追踪指标 开启"), true);
            }
        }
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
        // 大招与短按单发并存：不被单发冷却拦住
        boolean freeCd = noCooldown(p);
        boolean freeUse = noConsume(p);
        if (!freeUse) stack.setCount(0); // 创造 / 调试不消耗整组
        if (!freeCd) {
            STUN_CD.put(p.getUUID(), now + STUN_CD_MS);
            p.getCooldowns().addCooldown(new ItemStack(Items.ENDER_PEARL), 200);
        }
        DsfPaperVisuals.playCast(p);
        DsfPaperVisuals.playHit((ServerLevel) p.level(), p.position());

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
            apply(m, p, STUN_MS, false);
            n++;
        }
        p.displayClientMessage(Component.literal(
                "§6大范围定身：半径 35 格内定住 " + n + " 个生物（消耗一整组）"), false);
        p.displayClientMessage(Component.literal("定 × " + n), true);
    }

    private static boolean isFrozen(Entity e) {
        return FROZEN_MOBS.containsKey(e.getUUID()) || PLAYER_STUNS.containsKey(e.getUUID());
    }

    /** 准心附近（视锥内、无遮挡）按夹角优先、距离轻微加权；准心移到别的生物上立刻换目标 */
    private static LivingEntity findScreenTarget(ServerPlayer viewer) {
        Vec3 eye = viewer.getEyePosition();
        Vec3 dir = viewer.getViewVector(1.0f).normalize();
        double r = RANGE;
        LivingEntity best = null;
        double bestScore = -Double.MAX_VALUE;
        for (LivingEntity t : viewer.level().getEntitiesOfClass(LivingEntity.class,
                new AABB(eye.x - r, eye.y - r, eye.z - r, eye.x + r, eye.y + r, eye.z + r))) {
            if (t == viewer || t.isRemoved()) continue;
            Vec3 delta = t.getEyePosition().subtract(eye);
            double dist = delta.length();
            if (dist > RANGE || dist < 0.001) continue;
            double dot = dir.dot(delta.normalize());
            if (dot < 0.80) continue;
            if (blockedBefore(viewer, eye, t.getEyePosition(), dist)) continue;
            double score = dot - dist * 0.0015;
            if (score > bestScore) { bestScore = score; best = t; }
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
            if (dot < 0.90) continue; // 放大容错
            AABB box = target.getBoundingBox();
            if (!(target instanceof net.minecraft.server.level.ServerPlayer)) {
                // 生物判定箱放大两倍（容错，不增加有效距离）
                box = box.inflate(box.getXsize() * 0.5, box.getYsize() * 0.5, box.getZsize() * 0.5);
            }
            if (box.clip(eye, reach).isEmpty()) continue;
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
