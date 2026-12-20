package com.orangevillager61.emeraldcapitalism.mixin;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.sensing.VillagerHostilesSensor;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.item.CrossbowItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps a pillager with no crossbow in either hand out of {@code NEAREST_HOSTILE}, so villagers
 * neither panic at it nor run from it.
 *
 * <p>Retained invariant: a 1.21.1 pillager's only attack is {@code RangedCrossbowAttackGoal},
 * which needs a held {@link CrossbowItem}. The check matches that goal's, so a re-armed pillager
 * is hostile again at the sensor's next scan. NeoForge offers no per-entity hook for this sensor.</p>
 */
@Mixin(VillagerHostilesSensor.class)
public class VillagerHostilesSensorMixin {

    private VillagerHostilesSensorMixin() {
    }

    @Inject(method = "isMatchingEntity", at = @At("HEAD"), cancellable = true, require = 1)
    private void ignoreUnarmedPillagers(
            //? if >=1.21.4 {
            /*net.minecraft.server.level.ServerLevel level,
            *///?}
            LivingEntity villager,
            LivingEntity target,
            CallbackInfoReturnable<Boolean> cir
    ) {
        if (target instanceof Pillager pillager
                && !pillager.isHolding(stack -> stack.getItem() instanceof CrossbowItem)) {
            cir.setReturnValue(false);
        }
    }
}
