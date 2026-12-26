package cn.dsfpaper.client.mixin;

import com.mojang.math.Transformation;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Display 父类上的 private 方法，用 Invoker 打开。
 * 注意：setBillboardConstraints 定义在 Display 而非 Display.TextDisplay；
 * 挂到子类 mixin 会因为找不到候选方法导致整个游戏启动崩溃。
 * 子类实例可通过继承的 mixin 接口直接 cast 调用。
 */
@Mixin(Display.class)
public interface DisplayAccess {
    @Invoker("setTransformation")
    void dsfpaper$setTransformation(Transformation transformation);

    @Invoker("setBillboardConstraints")
    void dsfpaper$setBillboard(Display.BillboardConstraints constraints);
}
