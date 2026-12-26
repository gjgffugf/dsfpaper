package cn.dsfpaper.client.mixin;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Display.TextDisplay 自身的 private setText；父类方法统一放 DisplayAccess */
@Mixin(Display.TextDisplay.class)
public interface TextDisplayAccess {
    @Invoker("setText")
    void dsfpaper$setText(Component component);
}
