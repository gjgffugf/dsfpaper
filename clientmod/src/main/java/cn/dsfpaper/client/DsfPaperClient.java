package cn.dsfpaper.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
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
                // 服务端未装插件且非单运行时静默忽略，绝不报错
                if (ClientPlayNetworking.canSend(DsfPaperPayloads.TrackToggle.TYPE)) {
                    ClientPlayNetworking.send(new DsfPaperPayloads.TrackToggle());
                }
            }
            tickAttack(client);
        });
    }

    /** 左键边沿触发单次使用；60+ 普通符咒改为长按 2 秒大招 */
    private static void tickAttack(Minecraft client) {
        if (client.player == null) {
            prevAttack = false; holdTicks = 0; burstSent = false; return;
        }
        ItemStack hand = client.player.getMainHandItem();
        boolean stun = hand.getItem() == DsfPaperItems.STUN;
        boolean track = hand.getItem() == DsfPaperItems.TRACK;
        boolean down = client.options.keyAttack.isDown();

        if (stun && hand.getCount() >= 60) {
            if (client.options.keyAttack.isDown()) {
                if (burstSent) return;
                if (++holdTicks >= 40) {
                    burstSent = true;
                    if (ClientPlayNetworking.canSend(DsfPaperPayloads.Burst.TYPE)) {
                        ClientPlayNetworking.send(new DsfPaperPayloads.Burst());
                    }
                }
            } else { holdTicks = 0; burstSent = false; }
            prevAttack = down;
            return;
        }
        holdTicks = 0; burstSent = false;

        if (down && !prevAttack && (stun || track)) {
            if (ClientPlayNetworking.canSend(DsfPaperPayloads.Fire.TYPE)) {
                ClientPlayNetworking.send(new DsfPaperPayloads.Fire());
            }
        }
        prevAttack = down;
    }
}
