package cn.dsfpaper.client;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** V 键切换 / 长按大招两个 C2S 信号，进程内只注册一次 */
public final class DsfPaperPayloads {

    private static boolean registered;

    private DsfPaperPayloads() { }

    public static synchronized void register() {
        if (registered) return;
        registered = true;
        PayloadTypeRegistry.playC2S().register(TrackToggle.TYPE, TrackToggle.CODEC);
        PayloadTypeRegistry.playC2S().register(Burst.TYPE, Burst.CODEC);
        PayloadTypeRegistry.playC2S().register(Fire.TYPE, Fire.CODEC);
    }

    /** 发到 dsfpaper:track 的空切换信号（V 键） */
    public record TrackToggle() implements CustomPacketPayload {
        public static final Identifier CHANNEL = Identifier.fromNamespaceAndPath("dsfpaper", "track");
        public static final Type<TrackToggle> TYPE = new Type<>(CHANNEL);
        public static final StreamCodec<RegistryFriendlyByteBuf, TrackToggle> CODEC =
                StreamCodec.unit(new TrackToggle());

        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** 单次左键使用信号（联机由插件接管，单机由内置服务端处理） */
    public record Fire() implements CustomPacketPayload {
        public static final Identifier CHANNEL = Identifier.fromNamespaceAndPath("dsfpaper", "fire");
        public static final Type<Fire> TYPE = new Type<>(CHANNEL);
        public static final StreamCodec<RegistryFriendlyByteBuf, Fire> CODEC =
                StreamCodec.unit(new Fire());

        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** 长按 2 秒后的瞬时大范围定身信号 */
    public record Burst() implements CustomPacketPayload {
        public static final Identifier CHANNEL = Identifier.fromNamespaceAndPath("dsfpaper", "burst");
        public static final Type<Burst> TYPE = new Type<>(CHANNEL);
        public static final StreamCodec<RegistryFriendlyByteBuf, Burst> CODEC =
                StreamCodec.unit(new Burst());

        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }
}
