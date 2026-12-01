package com.orangevillager61.emeraldcapitalism.behavior;

import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerNavigationTargets;
import com.orangevillager61.emeraldcapitalism.event.ZombieVirusEvents;
import com.orangevillager61.emeraldcapitalism.registry.ECAPEffects;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Makes healthy and turning-phase villagers flee nearby rotting-phase villagers. */
public final class AvoidZombiePlagueBehavior extends ThreatEscapeBehavior<Villager> {

    private static final double DETECTION_RANGE = 8.0D;
    private static final double MIN_SAFE_DISTANCE = 6.0D;
    private static final double ESCAPE_DISTANCE = 6.0D;
    private static final int ESCAPE_SEARCH_RADIUS = 3;
    private static final float SPEED_MODIFIER = 1.3F;

    public AvoidZombiePlagueBehavior() {
        super("emeraldcapitalism:zombie_plague_avoidance", BrainMovementIntent.PLAGUE_AVOIDANCE,
                SPEED_MODIFIER);
    }

    @Override
    public VillagerTask currentTask(AbstractVillager worker) {
        return VillagerTask.FLEEING_PLAGUE;
    }

    @Override
    boolean mayFlee(ServerLevel level, Villager villager) {
        return !isPhaseTwo(villager);
    }

    @Override
    @Nullable
    Villager searchThreat(ServerLevel level, Villager villager) {
        Villager closest = null;
        double closestDistance = Double.MAX_VALUE;
        for (Villager candidate : level.getEntitiesOfClass(Villager.class,
                villager.getBoundingBox().inflate(DETECTION_RANGE),
                candidate -> candidate != villager && candidate.isAlive() && isPhaseTwo(candidate))) {
            double distance = villager.distanceToSqr(candidate);
            if (distance < closestDistance) {
                closest = candidate;
                closestDistance = distance;
            }
        }
        return closest;
    }

    @Override
    boolean isStillThreat(ServerLevel level, Villager villager, Villager threat) {
        return threat.isAlive() && isPhaseTwo(threat);
    }

    @Override
    boolean isWithinFleeRange(Villager villager, Villager threat) {
        return villager.distanceToSqr(threat) < MIN_SAFE_DISTANCE * MIN_SAFE_DISTANCE;
    }

    @Override
    @Nullable
    BlockPos chooseEscape(Villager villager, Villager threat, Vec3 away) {
        BlockPos desired = BlockPos.containing(villager.position().add(away.scale(ESCAPE_DISTANCE)));
        return VillagerNavigationTargets.findStandingTarget(villager, desired, ESCAPE_SEARCH_RADIUS,
                candidate -> {
                    double dx = candidate.getX() + 0.5D - threat.getX();
                    double dz = candidate.getZ() + 0.5D - threat.getZ();
                    return dx * dx + dz * dz >= MIN_SAFE_DISTANCE * MIN_SAFE_DISTANCE;
                });
    }

    private static boolean isPhaseTwo(Villager villager) {
        return ZombieVirusEvents.isPhaseTwo(villager.getEffect(ECAPEffects.ZOMBIE_VIRUS));
    }
}
