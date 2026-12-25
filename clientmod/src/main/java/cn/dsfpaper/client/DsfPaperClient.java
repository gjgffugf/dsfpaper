package cn.dsfpaper.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

/**
 * 客户端入口：唯一注册的监听键仍是 V；另外用原版左键做长按 2 秒大招检测。
 * 联机（服务端装插件）：V 键发通道信号；单运行（离线单人）：内置服务端直接处理玩法。
 */
public final class DsfPaperClient implements ClientModInitializer {

    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(
            Identifier.fromNamespaceAndPath("dsfpaperclient", "main"));

    private static KeyMapping trackKey;
    private static boolean trackingEnabled;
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
                trackingEnabled = !trackingEnabled;
                // 服务端未装插件且非单运行时静默忽略，绝不报错
                if (ClientPlayNetworking.canSend(DsfPaperPayloads.TrackToggle.TYPE)) {
                    ClientPlayNetworking.send(new DsfPaperPayloads.TrackToggle());
                }
            }
            tickHold(client);
            if (trackingEnabled) drawArrow(client);
        });
    }

    /** 手持 60+ 普通符咒长按左键 2 秒（40 tick）触发瞬时大范围定身 */
    private static void tickHold(Minecraft client) {
        if (client.player == null) { holdTicks = 0; burstSent = false; return; }
        ItemStack hand = client.player.getMainHandItem();
        boolean charging = client.options.keyAttack.isDown()
                && hand.getItem() == DsfPaperItems.STUN
                && hand.getCount() >= 60;
        if (!charging) { holdTicks = 0; burstSent = false; return; }
        if (burstSent) return;
        if (++holdTicks >= 40) {
            burstSent = true;
            if (ClientPlayNetworking.canSend(DsfPaperPayloads.Burst.TYPE)) {
                ClientPlayNetworking.send(new DsfPaperPayloads.Burst());
            }
        }
    }

    /** 追踪指标：准星指向的玩家头顶画一个向下的金色箭头 */
    private static void drawArrow(Minecraft client) {
        if (client.level == null || client.player == null) return;
        Entity target = client.crosshairPickEntity;
        if (target == null || target == client.player) return;
        if (target.distanceTo(client.player) > 150.0) return;
        double x = target.getX(), y = target.getY() + 2.4, z = target.getZ();
        for (int i = 0; i < 5; i++) {
            client.level.addParticle(ParticleTypes.END_ROD, x, y + i * 0.16, z, 0, 0, 0);
        }
        client.level.addParticle(ParticleTypes.END_ROD, x - 0.16, y + 0.16, z, 0, 0, 0);
        client.level.addParticle(ParticleTypes.END_ROD, x + 0.16, y + 0.16, z, 0, 0, 0);
        client.level.addParticle(ParticleTypes.END_ROD, x, y - 0.16, z - 0.16, 0, 0, 0);
        client.level.addParticle(ParticleTypes.END_ROD, x, y - 0.16, z + 0.16, 0, 0, 0);
    }
}
