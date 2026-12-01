package com.orangevillager61.emeraldcapitalism.behavior;

import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerNavigationTargets;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.village.VillageHostility;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Makes villagers flee visible hostile players while preferring to stay in their village. */
public final class FleeHostileVillagePlayerBehavior extends ThreatEscapeBehavior<ServerPlayer> {

    private static final double DETECTION_RANGE = 16.0D;
    private static final double MIN_SAFE_DISTANCE = 8.0D;
    private static final double ESCAPE_DISTANCE = 8.0D;
    private static final float SPEED_MODIFIER = 1.35F;
    private static final int ESCAPE_SEARCH_RADIUS = 4;

    @Nullable
    private VillageRecord village;

    public FleeHostileVillagePlayerBehavior() {
        super("emeraldcapitalism:hostile_player_flee", BrainMovementIntent.HOSTILE_PLAYER_FLEE,
                SPEED_MODIFIER);
    }

    @Override
    public VillagerTask currentTask(AbstractVillager worker) {
        return VillagerTask.FLEEING_HOSTILE_PLAYER;
    }

    @Override
    boolean mayFlee(ServerLevel level, Villager villager) {
        // The village is fixed for the length of one flight, so leaving it does not end the flight.
        if (village == null || getStatus() == Status.STOPPED) {
            village = VillageHostility.findVillage(level, villager.blockPosition());
        }
        return village != null;
    }

    @Override
    @Nullable
    ServerPlayer searchThreat(ServerLevel level, Villager villager) {
        return village == null ? null : VillageHostility.findClosestVisibleHostilePlayer(
                level, village, villager, DETECTION_RANGE);
    }

    @Override
    boolean isStillThreat(ServerLevel level, Villager villager, ServerPlayer threat) {
        return village != null
                && VillageHostility.isHostilePlayer(level, village, threat)
                && villager.hasLineOfSight(threat)
                && villager.distanceToSqr(threat) <= DETECTION_RANGE * DETECTION_RANGE;
    }

    @Override
    boolean isWithinFleeRange(Villager villager, ServerPlayer threat) {
        // A visible hostile player anywhere in detection range keeps the villager moving.
        return true;
    }

    @Override
    @Nullable
    BlockPos chooseEscape(Villager villager, ServerPlayer threat, Vec3 away) {
        if (village == null) {
            return null;
        }
        Vec3 preferred = villager.position().add(away.scale(ESCAPE_DISTANCE));
        AABB bounds = village.getBoundingBox();
        BlockPos inside = VillagerNavigationTargets.findStandingTarget(villager,
                clampToVillage(bounds, preferred), ESCAPE_SEARCH_RADIUS,
                candidate -> isInsideVillage(bounds, candidate) && isSafeFrom(candidate, threat));
        if (inside != null) {
            return inside;
        }
        return VillagerNavigationTargets.findStandingTarget(villager, BlockPos.containing(preferred),
                ESCAPE_SEARCH_RADIUS, candidate -> isSafeFrom(candidate, threat));
    }

    @Override
    void forgetThreatContext() {
        village = null;
    }

    private static boolean isSafeFrom(BlockPos target, ServerPlayer threat) {
        double dx = target.getX() + 0.5D - threat.getX();
        double dz = target.getZ() + 0.5D - threat.getZ();
        return dx * dx + dz * dz >= MIN_SAFE_DISTANCE * MIN_SAFE_DISTANCE;
    }

    private static boolean isInsideVillage(AABB bounds, BlockPos target) {
        return bounds.contains(target.getX() + 0.5D, target.getY() + 0.5D, target.getZ() + 0.5D);
    }

    private static BlockPos clampToVillage(AABB bounds, Vec3 target) {
        double minX = bounds.minX + 0.5D;
        double maxX = Math.max(minX, bounds.maxX - 0.5D);
        double minY = bounds.minY + 0.5D;
        double maxY = Math.max(minY, bounds.maxY - 0.5D);
        double minZ = bounds.minZ + 0.5D;
        double maxZ = Math.max(minZ, bounds.maxZ - 0.5D);
        return BlockPos.containing(
                clamp(target.x, minX, maxX),
                clamp(target.y, minY, maxY),
                clamp(target.z, minZ, maxZ));
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
