package cn.dsfpaper.client;

import com.mojang.logging.LogUtils;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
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
 * 单运行入口：不装服务端插件时，离线单人游戏（内置服务端）也能完整游玩。
 * 定住所有生物（Mob.setNoAi）、普通/追踪符咒单次使用、V 键指标、长按 2 秒大范围定身。
 */
public final class DsfPaperMod implements ModInitializer {

    private static final Logger LOG = LogUtils.getLogger();
    private static final long STUN_MS = 7000L;
    private static final double RANGE = 150.0;
    private static final double BURST_RADIUS = 35.0;

    private static final Map<UUID, Mob> FROZEN_ENTITIES = new HashMap<>();
    private static final Map<UUID, Long> FROZEN_UNTIL = new HashMap<>();
    private static final Map<UUID, Long> COOLDOWN = new HashMap<>();
    private static final Set<UUID> TRACKING = new HashSet<>();
    private static boolean receiversRegistered;

    @Override
    public void onInitialize() {
        DsfPaperItems.init();
        DsfPaperPayloads.register();

        // 只在真正有服务端（单机内置服务端 / 专用服务器）时注册接收器
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (receiversRegistered) return;
            receiversRegistered = true;
            ServerPlayNetworking.registerGlobalReceiver(DsfPaperPayloads.TrackToggle.TYPE,
                    (payload, ctx) -> toggle(ctx.player()));
            ServerPlayNetworking.registerGlobalReceiver(DsfPaperPayloads.Burst.TYPE,
                    (payload, ctx) -> burst(ctx.player()));
        });

        // 左键对准生物：取消原版攻击，改为消耗 1 张符咒冻结 AI
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hitResult) -> {
            if (level.isClientSide()) return InteractionResult.PASS; // 交给内置服务端处理
            return onAttack(player, hand, entity);
        });

        ServerTickEvents.START_SERVER_TICK.register(server -> tick());
        LOG.info("DsfPaper 单运行模式已就绪（离线单人可独立游玩）");
    }

    private static InteractionResult onAttack(Player player, InteractionHand hand, Entity entity) {
        if (hand != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
        ItemStack stack = player.getMainHandItem();
        boolean stun = stack.getItem() == DsfPaperItems.STUN;
        boolean track = stack.getItem() == DsfPaperItems.TRACK;
        if (!stun && !track) return InteractionResult.PASS;
        if (!(entity instanceof Mob mob)) return InteractionResult.PASS;
        if (player.distanceTo(entity) > RANGE) return InteractionResult.FAIL;

        long now = System.currentTimeMillis();
        Long cd = COOLDOWN.get(player.getUUID());
        int seconds = stun ? 10 : 14;
        if (cd != null && now < cd) return InteractionResult.FAIL;

        stack.shrink(1); // 未命中生物不会走到这里，命中才消耗
        COOLDOWN.put(player.getUUID(), now + seconds * 1000L);
        freeze(mob);
        player.displayClientMessage(Component.literal("§6符咒命中，定住 7 秒"), false);
        return InteractionResult.FAIL; // 取消原版攻击伤害
    }

    /** 冻结一个生物（全部 Mob 类型）：AI 关闭即不移动、不攻击、不寻路 */
    public static void freeze(Mob mob) {
        UUID id = mob.getUUID();
        if (FROZEN_ENTITIES.containsKey(id)) return;
        mob.setNoAi(true);
        mob.setDeltaMovement(Vec3.ZERO);
        FROZEN_ENTITIES.put(id, mob);
        FROZEN_UNTIL.put(id, System.currentTimeMillis() + STUN_MS);
    }

    private static void tick() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, Mob>> it = FROZEN_ENTITIES.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Mob> e = it.next();
            Mob mob = e.getValue();
            Long until = FROZEN_UNTIL.get(e.getKey());
            if (until == null || now >= until || mob.isRemoved() || !mob.isAlive()) {
                if (!mob.isRemoved()) mob.setNoAi(false);
                FROZEN_UNTIL.remove(e.getKey());
                it.remove();
                continue;
            }
            mob.setNoAi(true);
            mob.setDeltaMovement(Vec3.ZERO);
        }
    }

    private static void toggle(ServerPlayer p) {
        boolean on;
        if (!TRACKING.add(p.getUUID())) { TRACKING.remove(p.getUUID()); on = false; }
        else on = true;
        p.displayClientMessage(Component.literal(
                on ? "§6追踪指标已开启（V 键切换）" : "§7追踪指标已关闭"), false);
    }

    /** 长按 2 秒大招：半径 35 格，60-63 按堆叠数量定，64 全定；追踪符咒不生效 */
    private static void burst(ServerPlayer p) {
        ItemStack stack = p.getMainHandItem();
        if (stack.getItem() != DsfPaperItems.STUN) return; // 追踪符咒不生效
        int amount = stack.getCount();
        if (amount < 60) return;

        long now = System.currentTimeMillis();
        Long cd = COOLDOWN.get(p.getUUID());
        if (cd != null && now < cd) return;
        stack.setCount(0); // 直接使用一整组
        COOLDOWN.put(p.getUUID(), now + 10_000L);

        Vec3 c = p.position();
        double r = BURST_RADIUS;
        AABB box = new AABB(c.x - r, c.y - r, c.z - r, c.x + r, c.y + r, c.z + r);
        List<Mob> list = new ArrayList<>(p.level().getEntitiesOfClass(Mob.class, box));
        list.removeIf(m -> m.distanceTo(p) > r || FROZEN_ENTITIES.containsKey(m.getUUID()));
        list.sort(Comparator.comparingDouble(m -> m.distanceTo(p)));

        int limit = amount >= 64 ? list.size() : amount;
        int n = 0;
        for (Mob m : list) {
            if (n >= limit) break;
            freeze(m);
            n++;
        }
        p.displayClientMessage(Component.literal(
                "§6大范围定身：半径 35 格内定住 " + n + " 个生物（消耗一整组）"), false);
    }
}
