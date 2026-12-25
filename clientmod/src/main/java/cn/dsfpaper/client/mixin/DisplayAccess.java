package cn.dsfpaper.client.mixin;

import com.mojang.math.Transformation;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Display#setTransformation 在 1.21.11 为 private，用 Invoker 打开 */
@Mixin(Display.class)
public interface DisplayAccess {
    @Invoker("setTransformation")
    void dsfpaper$setTransformation(Transformation transformation);
}
