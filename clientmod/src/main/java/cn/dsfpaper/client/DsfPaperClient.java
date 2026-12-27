package cn.dsfpaper.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * 客户端入口：唯一注册的监听键仍是 V；左键用原版攻击输入做边沿检测与长按计时。
 * 联机（服务端装插件）：V 键发通道信号；单运行（离线单人）：内置服务端直接处理完整玩法与视觉。
 */
public final class DsfPaperClient implements ClientModInitializer {

    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(
            Identifier.fromNamespaceAndPath("dsfpaperclient", "main"));

    private static KeyMapping trackKey;
    private static boolean prevAttack;
    private static int holdTicks;
    private static boolean burstSent;
    /** 客户端本地指标开关；HUD 指示器由它驱动，不依赖世界内实体 / 粒子 */
    private static boolean trackingEnabled;

    @Override
    public void onInitializeClient() {
        DsfPaperPayloads.register();

        // 唯一监听的按键：V
        trackKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.dsfpaper.track",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_V,
                CATEGORY));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (trackKey.consumeClick()) {
                trackingEnabled = !trackingEnabled;
                // 单机内置服务端与客户端同进程，接收器必然已注册，直接发；
                // 联机时才用 canSend 判断插件是否声明了通道。
                if (client.hasSingleplayerServer()
                        || ClientPlayNetworking.canSend(DsfPaperPayloads.TrackToggle.TYPE)) {
                    safeSend(new DsfPaperPayloads.TrackToggle());
                }
            }
            tickAttack(client);
        });

        HudRenderCallback.EVENT.register((graphics, delta) ->
                drawTrackingHud(Minecraft.getInstance(), graphics));
    }

    /** 固定大小 HUD 向下箭头：不随距离缩放、不做世界内粒子，切换目标零残影 */
    private static void drawTrackingHud(Minecraft client, GuiGraphics g) {
        if (!trackingEnabled || client.player == null || client.level == null) return;
        int cx = g.guiWidth() / 2;
        int y = 10;
        // 向下箭头的固定像素三角形（宽 20、高 10）
        for (int i = 0; i < 10; i++) {
            int half = 10 - i;
            g.fill(cx - half, y + i, cx + half + 1, y + i + 1,
                    i < 2 ? 0xFFFFF2A0 : 0xFFFFC828);
        }
        LivingEntity target = findHudTarget(client);
        String label = target == null ? "无可见目标" : "▼ 指向 " + target.getName().getString();
        g.drawCenteredString(client.font, label, cx, y + 13, 0xFFFFC828);
    }

    /** 与服务端一致的选目标逻辑：准心附近、无遮挡、夹角优先 */
    private static LivingEntity findHudTarget(Minecraft client) {
        Vec3 eye = client.player.getEyePosition();
        Vec3 dir = client.player.getViewVector(1.0f).normalize();
        double r = 150.0;
        LivingEntity best = null;
        double bestScore = -Double.MAX_VALUE;
        AABB box = new AABB(eye.x - r, eye.y - r, eye.z - r,
                eye.x + r, eye.y + r, eye.z + r);
        for (LivingEntity t : client.level.getEntitiesOfClass(LivingEntity.class, box)) {
            if (t == client.player || t.isRemoved()) continue;
            Vec3 delta = t.getEyePosition().subtract(eye);
            double dist = delta.length();
            if (dist > r || dist < 0.001) continue;
            double dot = dir.dot(delta.normalize());
            if (dot < 0.80) continue;
            BlockHitResult hit = client.level.clip(new ClipContext(eye, t.getEyePosition(),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, client.player));
            if (hit.getType() != HitResult.Type.MISS
                    && hit.getLocation().distanceTo(eye) < dist - 0.8) continue;
            double score = dot - dist * 0.0015;
            if (score > bestScore) { bestScore = score; best = t; }
        }
        return best;
    }

    /** 单机绕开通道握手判定，联机保持静默不可用语义 */
    private static <T extends CustomPacketPayload> boolean sendable(
            Minecraft client, CustomPacketPayload.Type<T> type) {
        return client.hasSingleplayerServer() || ClientPlayNetworking.canSend(type);
    }

    private static void safeSend(CustomPacketPayload payload) {
        try {
            ClientPlayNetworking.send(payload);
        } catch (Throwable ignored) {
            // 连接尚未进入 play 阶段等情况下静默忽略，不影响客户端启动
        }
    }

    /** 左键边沿触发单次使用；60+ 普通符咒改为长按 2 秒大招 */
    private static void tickAttack(Minecraft client) {
        if (client.player == null) {
            prevAttack = false; holdTicks = 0; burstSent = false; return;
        }
        ItemStack hand = client.player.getMainHandItem();
        boolean stun = hand.getItem() == DsfPaperItems.STUN;
        boolean track = hand.getItem() == DsfPaperItems.TRACK;
        boolean exorcism = hand.getItem() == DsfPaperItems.EXORCISM;
        boolean down = client.options.keyAttack.isDown();

        if (stun && hand.getCount() >= 60) {
            if (down) {
                if (!burstSent && ++holdTicks >= 40) {
                    burstSent = true;
                    if (sendable(client, DsfPaperPayloads.Burst.TYPE)) {
                        safeSend(new DsfPaperPayloads.Burst());
                    }
                }
            } else {
                // 短按松开：60+ 堆叠同样左键单发，只消耗 1 张
                if (prevAttack && holdTicks > 0 && holdTicks < 40
                        && sendable(client, DsfPaperPayloads.Fire.TYPE)) {
                    safeSend(new DsfPaperPayloads.Fire());
                }
                holdTicks = 0;
                burstSent = false;
            }
            prevAttack = down;
            return;
        }
        holdTicks = 0; burstSent = false;

        if (down && !prevAttack && (stun || track || exorcism)) {
            if (sendable(client, DsfPaperPayloads.Fire.TYPE)) {
                safeSend(new DsfPaperPayloads.Fire());
            }
        }
        prevAttack = down;
    }
}
