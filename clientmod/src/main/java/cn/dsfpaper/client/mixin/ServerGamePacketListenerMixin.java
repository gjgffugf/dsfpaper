package cn.dsfpaper.client.mixin;

import cn.dsfpaper.client.DsfPaperMod;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 被定期间不可使用任何指令，但普通聊天消息不受影响 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerMixin {

    @Shadow
    public ServerPlayer player;

    @Inject(method = "handleChatCommand", at = @At("HEAD"), cancellable = true)
    private void dsfpaper$chatCommand(CallbackInfo ci) {
        if (player != null && DsfPaperMod.isPlayerStunned(player)) {
            ci.cancel();
            player.displayClientMessage(
                    Component.literal("§c定身期间不可使用任何指令（聊天不受影响）"), false);
        }
    }

    @Inject(method = "handleSignedChatCommand", at = @At("HEAD"), cancellable = true)
    private void dsfpaper$signedChatCommand(CallbackInfo ci) {
        if (player != null && DsfPaperMod.isPlayerStunned(player)) {
            ci.cancel();
            player.displayClientMessage(
                    Component.literal("§c定身期间不可使用任何指令（聊天不受影响）"), false);
        }
    }
}
