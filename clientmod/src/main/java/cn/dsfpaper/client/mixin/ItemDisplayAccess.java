package cn.dsfpaper.client.mixin;

import net.minecraft.world.entity.Display;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** ItemDisplay#setItemStack 在 1.21.11 为 private，用 Invoker 打开 */
@Mixin(Display.ItemDisplay.class)
public interface ItemDisplayAccess {
    @Invoker("setItemStack")
    void dsfpaper$setItemStack(ItemStack stack);
}
