package cn.dsfpaper.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

/**
 * 客户端入口：唯一注册的监听键仍是 V；左键用原版攻击输入做边沿检测与长按计时。
 * 联机（服务端装插件）：V 键发通道信号；单运行（离线单人）：内置服务端直接处理完整玩法与视觉。
 * 追踪箭头画在目标生物头顶，由内置服务端 / 插件用 Display 实体承载（不用粒子，切换无残影）。
 */
public final class DsfPaperClient implements ClientModInitializer {

    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(
            Identifier.fromNamespaceAndPath("dsfpaperclient", "main"));

    private static KeyMapping trackKey;
    private static boolean prevAttack;
    private static int holdTicks;
    private static boolean burstSent;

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
                // 单机内置服务端与客户端同进程，接收器必然已注册，直接发；
                // 联机时才用 canSend 判断插件是否声明了通道。
                if (client.hasSingleplayerServer()
                        || ClientPlayNetworking.canSend(DsfPaperPayloads.TrackToggle.TYPE)) {
                    safeSend(new DsfPaperPayloads.TrackToggle());
                }
            }
            tickAttack(client);
        });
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
