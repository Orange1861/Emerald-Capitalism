package com.orangevillager61.emeraldcapitalism.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.pathfinder.Path;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Holds a villager's path recompute to the route it is following. Vanilla recomputes toward the
 * target of the last path the navigator computed, followed or not, and a villager's POI searches
 * compute paths they never follow. A door moving on the way could so turn a villager round toward
 * some other village's bell.
 */
@Mixin(PathNavigation.class)
public abstract class VillagerPathRecomputeMixin {

    @Shadow
    @Final
    protected Mob mob;

    @Shadow
    @Nullable
    protected Path path;

    @Shadow
    protected boolean hasDelayedRecomputation;

    @Shadow
    @Nullable
    private BlockPos targetPos;

    @Shadow
    private int reachRange;

    /** The accuracy the followed path was computed with; a later search overwrites vanilla's. */
    @Unique
    private int emeraldcapitalism$routeReachRange;

    @Inject(method = "moveTo(Lnet/minecraft/world/level/pathfinder/Path;D)Z", at = @At("HEAD"))
    private void emeraldcapitalism$rememberReachRange(@Nullable Path followed, double speed,
                                                      CallbackInfoReturnable<Boolean> callback) {
        emeraldcapitalism$routeReachRange = reachRange;
    }

    @Inject(method = "recomputePath", at = @At("HEAD"), cancellable = true)
    private void emeraldcapitalism$recomputeTheFollowedRoute(CallbackInfo callback) {
        if (!(mob instanceof Villager)) {
            return;
        }
        if (path == null) {
            // Nothing is followed, so there is nothing to recompute.
            hasDelayedRecomputation = false;
            callback.cancel();
            return;
        }
        targetPos = path.getTarget();
        reachRange = emeraldcapitalism$routeReachRange;
    }
}
