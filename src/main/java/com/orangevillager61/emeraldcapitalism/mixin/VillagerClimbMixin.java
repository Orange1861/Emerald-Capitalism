package com.orangevillager61.emeraldcapitalism.mixin;

import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerLadderTraversal;
import net.minecraft.world.entity.npc.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Villagers recognize climbable blocks but have no input that moves them up or down. This runs
 * {@link VillagerLadderTraversal} after the AI step, where the navigator has set its waypoint and
 * the move control has not yet acted on it.
 */
@Mixin(Villager.class)
public abstract class VillagerClimbMixin {

    @Unique
    private final VillagerLadderTraversal emeraldcapitalism$ladder = new VillagerLadderTraversal();

    @Inject(method = "customServerAiStep", at = @At("TAIL"))
    private void emeraldcapitalism$traverseLadders(CallbackInfo ci) {
        emeraldcapitalism$ladder.tick((Villager) (Object) this);
    }
}
