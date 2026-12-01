package com.orangevillager61.emeraldcapitalism.test;

import com.mojang.authlib.GameProfile;
import com.orangevillager61.emeraldcapitalism.Config;
import com.orangevillager61.emeraldcapitalism.behavior.AvoidBoatBehavior;
import com.orangevillager61.emeraldcapitalism.behavior.AvoidZombiePlagueBehavior;
import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import com.orangevillager61.emeraldcapitalism.behavior.FleeHostileVillagePlayerBehavior;
import com.orangevillager61.emeraldcapitalism.entity.ai.MovementRequestHandle;
import com.orangevillager61.emeraldcapitalism.entity.ai.MovementRequestManager;
import com.orangevillager61.emeraldcapitalism.entity.ai.MovementRequestSpec;
import com.orangevillager61.emeraldcapitalism.registry.ECAPEffects;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.UUID;

/**
 * Step 8 coverage for plague avoidance and hostile-player flee on the Brain movement intent.
 *
 * <p>The "naturally" tests are natural AI: vanilla AI and {@code MoveToTargetSink} do the whole
 * escape. The others are component tests that drive the behaviors directly, and are labeled so.
 */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class FearIntentGameTests {

    private static final String PLAGUE = "emeraldcapitalism:zombie_plague_avoidance";
    private static final String HOSTILE = "emeraldcapitalism:hostile_player_flee";
    private static final String BOAT = "emeraldcapitalism:boat_avoidance";
    /** The fastest multiplier any ordinary walk in the mod uses. */
    private static final float WALKING_SPEED = 0.6F;

    private FearIntentGameTests() {
    }

    /** Natural AI: the villager leaves a rotting villager, and the intent ends with the threat. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_fear_plague", timeoutTicks = 600)
    public static void plagueAvoidanceNaturallyWalksAwayAndLeavesNoIntentBehind(GameTestHelper helper) {
        pen(helper);
        Villager villager = helper.spawn(EntityType.VILLAGER, 10, 1, 10);
        Villager infected = infected(helper, 12, 10);
        boolean[] published = {false};
        long[] removedAt = {-1L};
        String[] violation = {null};
        helper.onEachTick(() -> {
            published[0] |= PLAGUE.equals(walkOwner(villager));
            if (MovementRequestManager.activeHandle(villager) != null) {
                violation[0] = "plague avoidance went through MovementRequestManager";
            }
            if (removedAt[0] < 0L && published[0] && villager.distanceTo(infected) >= 6.0F) {
                infected.discard();
                removedAt[0] = helper.getLevel().getGameTime();
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(removedAt[0] >= 0L, "the villager has not walked away; at " + villager.position());
            helper.assertTrue(helper.getLevel().getGameTime() - removedAt[0] >= 60L, "letting the flight end");
            helper.assertTrue(violation[0] == null, String.valueOf(violation[0]));
            helper.assertFalse(PLAGUE.equals(walkOwner(villager)), "the escape target outlived the threat");
        });
    }

    /** Natural AI negative: a distant threat is ignored, and the rotting never flee each other. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_fear_plague_negative", timeoutTicks = 400)
    public static void plagueAvoidanceIgnoresDistantThreatsAndTheRotting(GameTestHelper helper) {
        pen(helper);
        Villager far = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 2);
        BlockPos start = far.blockPosition();
        Villager first = helper.spawn(EntityType.VILLAGER, 15, 1, 15);
        infect(first);
        infected(helper, 16, 15);
        far.setNoAi(false);
        // Hold the healthy villager's area apart: the threats are more than 13 blocks away.
        boolean[] fled = {false};
        helper.onEachTick(() -> fled[0] |= PLAGUE.equals(walkOwner(first))
                || (far.distanceTo(first) >= 8.0F && PLAGUE.equals(walkOwner(far))));
        helper.runAfterDelay(200, () -> {
            helper.assertFalse(fled[0], "a rotting villager, or one far from every threat, fled; from " + start);
            helper.succeed();
        });
    }

    /** Natural AI: a friendly player is ignored; once hostile, the villager walks away. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_fear_player", timeoutTicks = 800)
    public static void hostilePlayerFleeNaturallyWalksAwayOnlyWhileHostile(GameTestHelper helper) {
        pen(helper);
        VillageRecord village = village(helper);
        Villager villager = helper.spawn(EntityType.VILLAGER, 9, 1, 10);
        ServerPlayer player = player(helper, 6, 10);
        int[] phase = {0};
        long[] changedAt = {helper.getLevel().getGameTime()};
        Runnable cleanup = () -> {
            helper.getLevel().removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
            VillageRegistryData.get(helper.getLevel()).removeScenarioVillage(village.getVillageId());
        };
        helper.onEachTick(() -> {
            long now = helper.getLevel().getGameTime();
            boolean fleeing = HOSTILE.equals(walkOwner(villager));
            if (MovementRequestManager.activeHandle(villager) != null) {
                cleanup.run();
                helper.fail("hostile-player flee went through MovementRequestManager");
            } else if (phase[0] == 0) {
                if (fleeing) {
                    cleanup.run();
                    helper.fail("the villager fled a player who was not hostile");
                } else if (now - changedAt[0] >= 60L) {
                    // Stand next to the villager wherever it strolled, on its western side.
                    player.moveTo(Math.max(helper.absolutePos(new BlockPos(1, 1, 1)).getX() + 0.5D,
                            villager.getX() - 3.0D), villager.getY(), villager.getZ(), 0.0F, 0.0F);
                    village.adjustOpinionModifier(player.getUUID(), -1_000_000);
                    phase[0] = 1;
                }
            } else if (phase[0] == 1 && fleeing) {
                phase[0] = 2;
            } else if (phase[0] == 2 && villager.distanceTo(player) >= 8.0F) {
                village.adjustOpinionModifier(player.getUUID(), 1_000_000);
                changedAt[0] = now;
                phase[0] = 3;
            } else if (phase[0] == 3 && now - changedAt[0] >= 60L) {
                boolean left = fleeing;
                cleanup.run();
                if (left) {
                    helper.fail("the escape target outlived the hostility");
                } else {
                    helper.succeed();
                }
                phase[0] = 4;
            }
        });
        helper.runAfterDelay(780, () -> {
            if (phase[0] < 4) {
                Object at = villager.position();
                cleanup.run();
                helper.fail("stopped in phase " + phase[0] + " at " + at);
            }
        });
    }

    /** Component: hostile player outranks plague, plague outranks boat, all outrank legacy work. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_fear_precedence")
    public static void safetyFlightsDoNotFightEachOther(GameTestHelper helper) {
        pen(helper);
        VillageRecord village = village(helper);
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 10, 1, 10);
        infected(helper, 12, 10);
        Boat boat = spawnBoat(helper, 10, 12);
        ServerPlayer player = player(helper, 10, 7);
        boolean previous = Config.enableBoatAvoidance;
        Config.enableBoatAvoidance = true;
        MovementRequestHandle legacy = null;
        try {
            long now = helper.getLevel().getGameTime();
            Behavior<Villager> boatFlight = new AvoidBoatBehavior();
            Behavior<Villager> plagueFlight = new AvoidZombiePlagueBehavior();
            Behavior<Villager> playerFlight = new FleeHostileVillagePlayerBehavior();

            helper.assertTrue(boatFlight.tryStart(helper.getLevel(), villager, now), "boat flight");
            helper.assertTrue(plagueFlight.tryStart(helper.getLevel(), villager, now),
                    "plague did not outrank the boat");
            boatFlight.tickOrStop(helper.getLevel(), villager, now + 1);
            helper.assertTrue(boatFlight.getStatus() == Behavior.Status.STOPPED
                    && PLAGUE.equals(walkOwner(villager)), "the stopped boat flight disturbed the plague flight");
            helper.assertFalse(boatFlight.tryStart(helper.getLevel(), villager, now + 2),
                    "the boat flight took the target back from the plague flight");

            village.adjustOpinionModifier(player.getUUID(), -1_000_000);
            helper.assertTrue(playerFlight.tryStart(helper.getLevel(), villager, now + 2),
                    "a hostile player did not outrank the plague");
            plagueFlight.tickOrStop(helper.getLevel(), villager, now + 3);
            helper.assertTrue(plagueFlight.getStatus() == Behavior.Status.STOPPED
                    && HOSTILE.equals(walkOwner(villager)), "the plague flight disturbed the player flight");
            helper.assertFalse(plagueFlight.tryStart(helper.getLevel(), villager, now + 4),
                    "the plague flight took the target back");

            WalkTarget flight = walkTarget(villager);
            legacy = MovementRequestManager.submit(villager, new MovementRequestSpec(
                    "emeraldcapitalism:test_legacy_work", "test-work",
                    helper.absolutePos(new BlockPos(2, 1, 2)), 0.5F, 0, "test-v1", "ground-ladder-v1",
                    MovementRequestManager.PRIORITY_WORK, null)).handle();
            helper.assertTrue(walkTarget(villager) == flight, "legacy work reclaimed a safety flight");

            playerFlight.doStop(helper.getLevel(), villager, now + 5);
            helper.assertFalse(HOSTILE.equals(walkOwner(villager)), "the stopped flight left its target");
        } finally {
            if (legacy != null) {
                MovementRequestManager.cancel(villager, legacy);
            }
            Config.enableBoatAvoidance = previous;
            boat.discard();
            helper.getLevel().removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
            VillageRegistryData.get(helper.getLevel()).removeScenarioVillage(village.getVillageId());
        }
        helper.succeed();
    }

    /** Component: a flight follows a moving threat, takes back its target, and erases only its own. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_fear_ownership")
    public static void plagueFlightFollowsItsThreatAndErasesOnlyItsOwnTarget(GameTestHelper helper) {
        pen(helper);
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 10, 1, 10);
        Villager infected = infected(helper, 12, 10);
        long now = helper.getLevel().getGameTime();
        Behavior<Villager> behavior = new AvoidZombiePlagueBehavior();
        helper.assertTrue(behavior.tryStart(helper.getLevel(), villager, now), "plague avoidance did not start");
        helper.assertTrue(walkTarget(villager).getTarget().currentPosition().x < villager.getX(),
                "a threat to the east did not produce a westward target");

        infected.moveTo(villager.getX() - 2.0D, villager.getY(), villager.getZ(), 0.0F, 0.0F);
        behavior.tickOrStop(helper.getLevel(), villager, now + 11);
        helper.assertTrue(walkTarget(villager).getTarget().currentPosition().x > villager.getX(),
                "a threat that moved west did not move the target east");

        WalkTarget ordinary = new WalkTarget(helper.absolutePos(new BlockPos(2, 1, 2)), 0.5F, 1);
        villager.getBrain().setMemory(MemoryModuleType.WALK_TARGET, ordinary);
        behavior.tickOrStop(helper.getLevel(), villager, now + 12);
        helper.assertTrue(PLAGUE.equals(walkOwner(villager)), "ordinary work kept the target from a flight");

        villager.getBrain().setMemory(MemoryModuleType.WALK_TARGET, ordinary);
        behavior.doStop(helper.getLevel(), villager, now + 13);
        helper.assertTrue(walkTarget(villager) == ordinary, "stopping the flight erased a newer target");

        infected.discard();
        helper.assertFalse(new AvoidZombiePlagueBehavior().tryStart(helper.getLevel(), villager, now + 14),
                "plague avoidance started with no threat");
        helper.succeed();
    }

    /** Natural AI: rebuilding the Brain, as a profession loss does, drops the flight's target. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_fear_lifecycle", timeoutTicks = 600)
    public static void professionLossDropsTheFlightTargetAndTheFlightResumes(GameTestHelper helper) {
        pen(helper);
        Villager villager = helper.spawn(EntityType.VILLAGER, 10, 1, 10);
        villager.setVillagerData(villager.getVillagerData().setProfession(VillagerProfession.FARMER));
        villager.refreshBrain(helper.getLevel());
        infected(helper, 12, 10);
        boolean[] rebuilt = {false};
        boolean[] resumed = {false};
        helper.onEachTick(() -> {
            if (!PLAGUE.equals(walkOwner(villager))) {
                return;
            }
            if (rebuilt[0]) {
                resumed[0] = true;
                return;
            }
            rebuilt[0] = true;
            villager.setVillagerData(villager.getVillagerData().setProfession(VillagerProfession.NONE));
            villager.refreshBrain(helper.getLevel());
            helper.assertFalse(PLAGUE.equals(walkOwner(villager)), "the old Brain's flight target survived");
        });
        helper.succeedWhen(() -> helper.assertTrue(resumed[0], "waiting; rebuilt " + rebuilt[0]));
    }

    /** Component: every flight runs at the configured run speed, which stays above any walk. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_fear_speed")
    public static void everyFlightRunsAtTheConfiguredSpeedAboveWalking(GameTestHelper helper) {
        pen(helper);
        VillageRecord village = village(helper);
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 10, 1, 10);
        infected(helper, 12, 10);
        Boat boat = spawnBoat(helper, 10, 12);
        ServerPlayer player = player(helper, 10, 7);
        village.adjustOpinionModifier(player.getUUID(), -1_000_000);
        boolean previousBoat = Config.enableBoatAvoidance;
        double previousRun = Config.villagerRunSpeedMultiplier;
        Config.enableBoatAvoidance = true;
        try {
            long now = helper.getLevel().getGameTime();
            for (double configured : new double[]{0.75D, 1.0D}) {
                Config.villagerRunSpeedMultiplier = configured;
                for (Behavior<Villager> flight : List.<Behavior<Villager>>of(new AvoidBoatBehavior(),
                        new AvoidZombiePlagueBehavior(), new FleeHostileVillagePlayerBehavior())) {
                    String name = flight.getClass().getSimpleName() + " at " + configured;
                    helper.assertTrue(flight.tryStart(helper.getLevel(), villager, now), name + " did not start");
                    float speed = walkTarget(villager).getSpeedModifier();
                    helper.assertTrue(speed == (float) configured, name + " ran at " + speed);
                    helper.assertTrue(speed > WALKING_SPEED, name + " did not outrun walking");
                    flight.doStop(helper.getLevel(), villager, now);
                }
            }
        } finally {
            Config.enableBoatAvoidance = previousBoat;
            Config.villagerRunSpeedMultiplier = previousRun;
            boat.discard();
            helper.getLevel().removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
            VillageRegistryData.get(helper.getLevel()).removeScenarioVillage(village.getVillageId());
        }
        helper.succeed();
    }

    /** Component: in a corner the first pick runs along a wall past the threat, not into the corner. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_fear_corner_pick")
    public static void corneredFlightPicksOpenGroundBeyondTheThreat(GameTestHelper helper) {
        pen(helper);
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 1, 1, 1);
        Villager infected = infected(helper, 3, 3);
        Behavior<Villager> flight = new AvoidZombiePlagueBehavior();
        helper.assertTrue(flight.tryStart(helper.getLevel(), villager, helper.getLevel().getGameTime()),
                "a cornered villager did not start fleeing");
        BlockPos target = walkTarget(villager).getTarget().currentBlockPosition();
        double dx = target.getX() + 0.5D - infected.getX();
        double dz = target.getZ() + 0.5D - infected.getZ();
        helper.assertTrue(Math.sqrt(dx * dx + dz * dz) >= 6.0D, "the pick is within reach of the threat: " + target);
        helper.assertTrue(target.distSqr(villager.blockPosition()) >= 16.0D,
                "the pick stayed in the corner: " + target);
        helper.succeed();
    }

    /** Natural AI: cornered with the threat across from it, the villager runs past it to open ground. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_fear_corner", timeoutTicks = 600)
    public static void corneredVillagerNaturallyRunsPastTheThreatToOpenGround(GameTestHelper helper) {
        pen(helper);
        Villager villager = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager infected = infected(helper, 3, 3);
        boolean[] fled = {false};
        helper.onEachTick(() -> fled[0] |= PLAGUE.equals(walkOwner(villager)));
        helper.succeedWhen(() -> {
            helper.assertTrue(fled[0], "the cornered villager never fled");
            helper.assertTrue(villager.distanceTo(infected) >= 6.0F,
                    "still within reach of the threat, at " + villager.position());
        });
    }

    private static Villager infected(GameTestHelper helper, int x, int z) {
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, x, 1, z);
        infect(villager);
        return villager;
    }

    private static void infect(Villager villager) {
        villager.addEffect(new MobEffectInstance(ECAPEffects.ZOMBIE_VIRUS,
                MobEffectInstance.INFINITE_DURATION, 0, false, false, true));
    }

    /** A village covering this test area only. */
    private static VillageRecord village(GameTestHelper helper) {
        BlockPos low = helper.absolutePos(new BlockPos(0, 0, 0));
        BlockPos high = helper.absolutePos(new BlockPos(20, 4, 20));
        return VillageRegistryData.get(helper.getLevel()).getOrCreateVillage(UUID.randomUUID(),
                helper.absolutePos(new BlockPos(10, 1, 10)),
                new AABB(low.getX(), low.getY(), low.getZ(), high.getX(), high.getY(), high.getZ()));
    }

    /** A server player standing in the level; the caller removes it. */
    private static ServerPlayer player(GameTestHelper helper, int x, int z) {
        UUID id = UUID.randomUUID();
        ServerPlayer player = FakePlayerFactory.get(helper.getLevel(),
                new GameProfile(id, "ecap-threat"));
        BlockPos pos = helper.absolutePos(new BlockPos(x, 1, z));
        player.moveTo(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D, 0.0F, 0.0F);
        helper.getLevel().addNewPlayer(player);
        return player;
    }

    private static Boat spawnBoat(GameTestHelper helper, int x, int z) {
//? if >=1.21.4 {
        /*return helper.spawn(EntityType.OAK_BOAT, x, 1, z);
*///?} else {
        return helper.spawn(EntityType.BOAT, x, 1, z);
        //?}
    }

    private static WalkTarget walkTarget(Villager villager) {
        return villager.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
    }

    private static String walkOwner(Villager villager) {
        return BrainMovementIntent.ownerOf(walkTarget(villager));
    }

    private static void pen(GameTestHelper helper) {
        for (int x = 0; x < 20; x++) {
            for (int z = 0; z < 20; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
                if (x == 0 || z == 0 || x == 19 || z == 19) {
                    helper.setBlock(new BlockPos(x, 1, z), Blocks.GLASS);
                    helper.setBlock(new BlockPos(x, 2, z), Blocks.GLASS);
                }
            }
        }
    }
}
