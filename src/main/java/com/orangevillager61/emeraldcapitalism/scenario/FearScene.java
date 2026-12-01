package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.Config;
import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import com.orangevillager61.emeraldcapitalism.registry.ECAPEffects;
import com.orangevillager61.emeraldcapitalism.util.EntityCreation;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * {@code villager_fear}: one villager flees a boat, a rotting villager, and a hostile player, in
 * idle, work, and meet hours, and drops its escape target once the threat is gone. The pen has no
 * job site, because walking back to one would override boat avoidance. Callers:
 * {@link ScenarioRunner} for {@code /ecapscenario} and for the automated standing check.
 */
final class FearScene extends PenScene {

    static final String ID = "villager_fear";
    private static final long IDLE_TIME = 500L;
    private static final BlockPos BELL = new BlockPos(14, 1, 14);
    private static final BlockPos SPAWN = new BlockPos(9, 1, 9);
    /** The pen's south-west corner, with a rotting villager diagonally across from it. */
    private static final BlockPos CORNER = new BlockPos(1, 1, 1);
    private static final BlockPos CORNER_THREAT = new BlockPos(3, 1, 3);
    private static final double THREAT_OFFSET = 1.5D;
    /** Inside the flee range, but clear of the reach at which a boat takes a villager aboard. */
    private static final double BOAT_OFFSET = 3.0D;
    private static final double BOAT_SAFE_DISTANCE = 4.5D;
    private static final double PLAGUE_SAFE_DISTANCE = 6.0D;
    private static final double PLAYER_SAFE_DISTANCE = 8.0D;
    private static final int HOSTILE_OPINION = -1_000_000;
    private static final Set<String> FLIGHT_OWNERS = Set.of(
            "emeraldcapitalism:boat_avoidance",
            "emeraldcapitalism:zombie_plague_avoidance",
            "emeraldcapitalism:hostile_player_flee");

    private final Villager resident;
    private final boolean boatAvoidanceBefore;
    @Nullable
    private Entity boat;
    @Nullable
    private Villager infected;
    @Nullable
    private Player hostilePlayer;
    private int opinionChange;
    /** Set once the hostile-player flight was seen, so standing far away does not pass. */
    private boolean fledPlayer;

    FearScene(ServerLevel level, BlockPos origin) {
        super(ID, level, origin);
        boatAvoidanceBefore = Config.enableBoatAvoidance;
        Config.enableBoatAvoidance = true;
        place(BELL, Blocks.BELL);
        resident = spawnActor("resident", VillagerProfession.NONE, SPAWN);

        check("ready", 200, 1, () -> true);
        check("boat", 300, 1, () -> boat != null && resident.distanceTo(boat) >= BOAT_SAFE_DISTANCE);
        check("plague", 300, 1, () -> infected != null
                && resident.distanceTo(infected) >= PLAGUE_SAFE_DISTANCE);
        // Starting in the corner, the way out leads past the threat; standing still fails.
        check("corner", 300, 1, () -> infected != null && resident.distanceTo(infected) >= PLAGUE_SAFE_DISTANCE);
        check("hostile", 600, 1, () -> {
            fledPlayer |= "emeraldcapitalism:hostile_player_flee".equals(walkOwner());
            return fledPlayer && hostilePlayer != null
                    && resident.distanceTo(hostilePlayer) >= PLAYER_SAFE_DISTANCE;
        });
        check("calm", 300, 3, () -> boat == null && infected == null && hostilePlayer == null
                && !isFlightTarget(walkOwner()));
        startsOnRelease("ready");
    }

    private static boolean isFlightTarget(@Nullable String owner) {
        // An immutable set rejects a null lookup.
        return owner != null && FLIGHT_OWNERS.contains(owner);
    }

    @Nullable
    private String walkOwner() {
        return BrainMovementIntent.ownerOf(
                resident.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null));
    }

    @Override
    public List<String> actions() {
        return List.of("boat", "plague", "corner", "hostile", "calm", "idle", "work", "meet");
    }

    @Override
    @Nullable
    protected String perform(String actionId) {
        return switch (actionId) {
            case "boat" -> {
                calm();
                // From the middle there is open floor on every side to walk away into.
                Vec3 centre = Vec3.atBottomCenterOf(at(SPAWN));
                resident.stopRiding();
                resident.teleportTo(centre.x, centre.y, centre.z);
                Vec3 pos = centre.add(BOAT_OFFSET, 0.0D, 0.0D);
//? if >=1.21.4 {
                /*Boat spawned = EntityCreation.create(EntityType.OAK_BOAT, level);
*///?} else {
                Boat spawned = EntityCreation.create(EntityType.BOAT, level);
                //?}
                spawned.moveTo(pos.x, pos.y, pos.z, 0.0F, 0.0F);
                level.addFreshEntity(spawned);
                boat = spawned;
                begin("boat");
                yield "a boat has appeared; watching for the resident to walk away";
            }
            case "plague" -> {
                calm();
                spawnInfected(besideResident());
                begin("plague");
                yield "a rotting villager has appeared; watching for the resident to walk away";
            }
            case "corner" -> {
                calm();
                Vec3 corner = Vec3.atBottomCenterOf(at(CORNER));
                resident.stopRiding();
                resident.teleportTo(corner.x, corner.y, corner.z);
                spawnInfected(Vec3.atBottomCenterOf(at(CORNER_THREAT)));
                begin("corner");
                yield "the resident is in the corner with a rotting villager across from it; watching for it to"
                        + " run past and reach open ground";
            }
            case "calm" -> {
                calm();
                begin("calm");
                yield "all threats are gone; watching for the escape target to be dropped";
            }
            case "idle" -> setTime(IDLE_TIME, "IDLE");
            case "work" -> setTime(WORK_TIME, "WORK");
            default -> setTime(MixedVillageScene.MEET_TIME, "MEET");
        };
    }

    @Override
    String performAsPlayer(String actionId, @Nullable Player player) {
        if (!"hostile".equals(actionId)) {
            return perform(actionId);
        }
        if (player == null) {
            return "hostile needs a player to make hostile";
        }
        calm();
        hostilePlayer = player;
        int before = village.getOpinionModifier(player.getUUID());
        opinionChange = village.adjustOpinionModifier(player.getUUID(), HOSTILE_OPINION) - before;
        fledPlayer = false;
        begin("hostile");
        return "this village is now hostile to you; approach the resident in survival or creative";
    }

    private void spawnInfected(Vec3 pos) {
        infected = EntityCreation.create(EntityType.VILLAGER, level);
        infected.moveTo(pos.x, pos.y, pos.z, 0.0F, 0.0F);
        infected.setNoAi(true);
        infected.setInvulnerable(true);
        infected.addEffect(new MobEffectInstance(ECAPEffects.ZOMBIE_VIRUS,
                MobEffectInstance.INFINITE_DURATION, 0, false, false, true));
        level.addFreshEntity(infected);
    }

    private String setTime(long time, String activity) {
        level.setDayTime(time);
        return "time set to " + time + " (" + activity + ")";
    }

    /** A spot next to the resident on the wall side, so the way out leads into the open pen. */
    private Vec3 besideResident() {
        Vec3 centre = Vec3.atBottomCenterOf(at(SPAWN));
        Vec3 outward = new Vec3(resident.getX() - centre.x, 0.0D, resident.getZ() - centre.z);
        Vec3 direction = outward.lengthSqr() < 0.25D ? new Vec3(1.0D, 0.0D, 0.0D) : outward.normalize();
        double x = Math.max(origin.getX() + 1.5D, Math.min(origin.getX() + SIZE - 1.5D,
                resident.getX() + direction.x * THREAT_OFFSET));
        double z = Math.max(origin.getZ() + 1.5D, Math.min(origin.getZ() + SIZE - 1.5D,
                resident.getZ() + direction.z * THREAT_OFFSET));
        return new Vec3(x, origin.getY() + 1.0D, z);
    }

    private void calm() {
        if (boat != null) {
            boat.discard();
            boat = null;
        }
        if (infected != null) {
            infected.discard();
            infected = null;
        }
        if (hostilePlayer != null) {
            village.adjustOpinionModifier(hostilePlayer.getUUID(), -opinionChange);
            hostilePlayer = null;
        }
    }

    @Override
    protected String describe(Villager villager) {
        return format("safetyIntent", String.valueOf(walkOwner()),
                "boatDistance", distanceTo(boat), "rottingDistance", distanceTo(infected),
                "playerDistance", distanceTo(hostilePlayer));
    }

    private String distanceTo(@Nullable Entity threat) {
        return threat == null ? "none" : String.format(Locale.ROOT, "%.1f", resident.distanceTo(threat));
    }

    @Override
    protected void removeRecords(VillageRegistryData registry) {
        calm();
        Config.enableBoatAvoidance = boatAvoidanceBefore;
    }
}
