package dev.onemace.mixin;

import dev.onemace.OneMace;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Hoppers, hopper minecarts and droppers all move items through this one method
 * (including hoppers sucking up dropped item entities). Refuse to move a Mace.
 */
@Mixin(HopperBlockEntity.class)
public abstract class HopperBlockEntityMixin {

    @Inject(
        method = "transfer(Lnet/minecraft/inventory/Inventory;Lnet/minecraft/inventory/Inventory;Lnet/minecraft/item/ItemStack;Lnet/minecraft/util/math/Direction;)Lnet/minecraft/item/ItemStack;",
        at = @At("HEAD"),
        cancellable = true
    )
    private static void onemace$refuseMace(Inventory from, Inventory to, ItemStack stack, Direction side,
                                           CallbackInfoReturnable<ItemStack> cir) {
        if (OneMace.isMaceLike(stack)) {
            cir.setReturnValue(stack); // nothing moved
        }
    }
}
