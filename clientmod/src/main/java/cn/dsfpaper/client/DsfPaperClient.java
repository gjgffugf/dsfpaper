package cn.dsfpaper.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

/**
 * 可选客户端 mod：只做一件事 —— 监听 V 键并通知服务端切换追踪指标。
 * 不注册其它按键，不改动游戏逻辑；服务器不装/玩家不装都不影响服务端插件运行。
 */
public final class DsfPaperClient implements ClientModInitializer {

    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(
            Identifier.fromNamespaceAndPath("dsfpaperclient", "main"));

    private static KeyMapping trackKey;

    @Override
    public void onInitializeClient() {
        PayloadTypeRegistry.playC2S().register(TrackTogglePayload.TYPE, TrackTogglePayload.CODEC);

        // 唯一监听的按键：V
        trackKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.dsfpaper.track",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_V,
                CATEGORY));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (trackKey.consumeClick()) {
                // 服务端未安装 DsfPaper 插件时静默忽略，绝不报错/踢人
                if (ClientPlayNetworking.canSend(TrackTogglePayload.TYPE)) {
                    ClientPlayNetworking.send(new TrackTogglePayload());
                }
            }
        });
    }

    /** 发到服务端插件通道 dsfpaper:track 的空切换信号 */
    public record TrackTogglePayload() implements CustomPacketPayload {
        public static final Identifier CHANNEL =
                Identifier.fromNamespaceAndPath("dsfpaper", "track");
        public static final Type<TrackTogglePayload> TYPE = new Type<>(CHANNEL);
        public static final StreamCodec<RegistryFriendlyByteBuf, TrackTogglePayload> CODEC =
                StreamCodec.unit(new TrackTogglePayload());

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
