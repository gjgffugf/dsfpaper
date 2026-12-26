package cn.dsfpaper.client.mixin;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** TextDisplay 的文本与朝向方法在 1.21.11 为 private，用 Invoker 打开 */
@Mixin(Display.TextDisplay.class)
public interface TextDisplayAccess {
    @Invoker("setText")
    void dsfpaper$setText(Component component);

    @Invoker("setBillboardConstraints")
    void dsfpaper$setBillboard(Display.BillboardConstraints constraints);
}
