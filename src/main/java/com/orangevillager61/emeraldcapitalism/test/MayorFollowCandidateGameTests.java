package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.Config;
import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import com.orangevillager61.emeraldcapitalism.behavior.MayorFollowCandidateBehavior;
import com.orangevillager61.emeraldcapitalism.block.entity.BankBlockEntity;
import com.orangevillager61.emeraldcapitalism.entity.ai.MayorDoorRepairBehavior;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;

import static com.orangevillager61.emeraldcapitalism.test.MayorTestSupport.hasTask;
import static com.orangevillager61.emeraldcapitalism.test.MayorTestSupport.holds;
import static com.orangevillager61.emeraldcapitalism.test.MayorTestSupport.until;

/** Natural-AI tests of a mayor following its village's governor candidate. */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class MayorFollowCandidateGameTests {

    private static final BlockPos BANK = new BlockPos(17, 1, 17);
    private static final BlockPos SPAWN = new BlockPos(3, 1, 3);
    private static final String OWNER = "emeraldcapitalism:mayor_follow_candidate";

    private MayorFollowCandidateGameTests() {
    }

    private record Election(VillageRecord village, Villager mayor, ServerPlayer player) {
    }

    /** A village with a bank the candidate does not control, so no governor is appointed. */
    private static Election election(GameTestHelper helper, BlockPos candidateAt) {
        ServerLevel level = helper.getLevel();
        MayorTestSupport.installFloor(helper);
        BlockPos bankPos = helper.absolutePos(BANK);
        helper.setBlock(BANK, ECAPBlocks.BANK.get().defaultBlockState());
        VillageRegistryData registry = VillageRegistryData.get(level);
        BlockPos centre = helper.absolutePos(new BlockPos(10, 1, 10));
        VillageRecord village = registry.getOrCreateVillage(UUID.randomUUID(), centre,
                GameTestVillages.withinTest(helper, new AABB(centre).inflate(16.0D)));
        registry.registerBankPosition(village.getVillageId(), bankPos);
        if (level.getBlockEntity(bankPos) instanceof BankBlockEntity bank) {
            bank.setVillageId(village.getVillageId());
        }
        Villager mayor = MayorTestSupport.workingMayor(helper, village, SPAWN);
        ServerPlayer player = MayorTestSupport.connectPlayer(helper, candidateAt);
        village.adjustOpinionModifier(player.getUUID(), Config.governorCandidateOpinionThreshold + 1);
        helper.assertTrue(village.becomeGovernorCandidate(player.getUUID(),
                        Config.governorCandidateOpinionThreshold + 1, level.getGameTime()),
                "could not start the governor candidate process");
        return new Election(village, mayor, player);
    }

    private static void finish(GameTestHelper helper, Election election) {
        MayorTestSupport.disconnect(election.player());
        election.mayor().discard();
        VillageRegistryData registry = VillageRegistryData.get(helper.getLevel());
        registry.deregisterBankPosition(election.village().getVillageId(), helper.absolutePos(BANK));
        registry.removeScenarioVillage(election.village().getVillageId());
        helper.succeed();
    }

    private static boolean following(Election election) {
        return hasTask(election.mayor(), VillagerTask.FOLLOWING_CANDIDATE);
    }

    private static boolean beside(Election election) {
        return election.mayor().distanceToSqr(election.player()) <= 16.0D;
    }

    private static boolean ownsWalkTarget(Election election) {
        return OWNER.equals(BrainMovementIntent.ownerOf(election.mayor().getBrain()
                .getMemory(MemoryModuleType.WALK_TARGET).orElse(null)));
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_follow_moving", timeoutTicks = 1_200)
    public static void mayorFollowsAMovingCandidateUntilTheCandidacyEnds(GameTestHelper helper) {
        Election election = election(helper, new BlockPos(14, 1, 3));
        until(helper, 300, () -> following(election), "the mayor never started following", () ->
                until(helper, 300, () -> beside(election), "the mayor did not reach the candidate", () -> {
                    MayorTestSupport.place(helper, election.player(), new BlockPos(14, 1, 15));
                    until(helper, 300, () -> beside(election), "the mayor did not follow the move", () -> {
                        MayorTestSupport.place(helper, election.player(), new BlockPos(3, 1, 15));
                        until(helper, 40, () -> following(election), "following did not resume", () -> {
                            election.village().clearGovernorCandidate();
                            helper.runAfterDelay(2, () -> holds(helper, 40,
                                    () -> !following(election) && !ownsWalkTarget(election),
                                    "the mayor kept following after the candidacy ended",
                                    () -> finish(helper, election)));
                        });
                    });
                }));
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_follow_trade", timeoutTicks = 800)
    public static void tradingAndPanicStopTheMayorFollowingAndItResumes(GameTestHelper helper) {
        Election election = election(helper, new BlockPos(16, 1, 3));
        until(helper, 100, () -> following(election), "the mayor never started following", () -> {
            Player trader = helper.makeMockPlayer(GameType.SURVIVAL);
            trader.moveTo(election.mayor().getX() + 1.0D, election.mayor().getY(), election.mayor().getZ(),
                    0.0F, 0.0F);
            election.mayor().setTradingPlayer(trader);
            helper.runAfterDelay(2, () -> holds(helper, 30, () -> !following(election),
                    "the mayor kept following during a trade", () -> {
                        election.mayor().setTradingPlayer(null);
                        until(helper, 100, () -> following(election), "following did not resume", () -> {
                            Zombie zombie = helper.spawnWithNoFreeWill(EntityType.ZOMBIE,
                                    helper.relativePos(election.mayor().blockPosition()).east(2));
                            until(helper, 100, () -> !following(election),
                                    "the mayor kept following while panicking", () -> {
                                        zombie.discard();
                                        finish(helper, election);
                                    });
                        });
                    }));
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_follow_rest", timeoutTicks = 800)
    public static void professionLossAndLogoutStopTheMayorFollowing(GameTestHelper helper) {
        Election election = election(helper, new BlockPos(16, 1, 3));
        until(helper, 100, () -> following(election), "the mayor never started following", () -> {
            MayorTestSupport.disconnect(election.player());
            helper.runAfterDelay(2, () -> holds(helper, 30,
                    () -> !following(election) && !ownsWalkTarget(election),
                    "the mayor kept following a candidate who left", () -> {
                        ServerPlayer back = MayorTestSupport.connectPlayer(helper, new BlockPos(16, 1, 16));
                        election.village().clearGovernorCandidate();
                        election.village().adjustOpinionModifier(back.getUUID(),
                                Config.governorCandidateOpinionThreshold + 1);
                        election.village().becomeGovernorCandidate(back.getUUID(),
                                Config.governorCandidateOpinionThreshold + 1,
                                helper.getLevel().getGameTime());
                        Election again = new Election(election.village(), election.mayor(), back);
                        until(helper, 100, () -> following(again), "did not follow the new candidate", () -> {
                            again.mayor().setVillagerData(again.mayor().getVillagerData()
                                    .setProfession(VillagerProfession.NONE));
                            again.mayor().refreshBrain(helper.getLevel());
                            helper.runAfterDelay(2, () -> holds(helper, 30,
                                    () -> !following(again) && !ownsWalkTarget(again),
                                    "a former mayor kept following", () -> finish(helper, again)));
                        });
                    }));
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_follow_unreachable", timeoutTicks = 800)
    public static void mayorGivesUpOnAnUnreachableCandidateAndWaits(GameTestHelper helper) {
        Election election = election(helper, new BlockPos(14, 9, 3));
        until(helper, 100, () -> following(election), "the mayor never tried to follow", () ->
                until(helper, 400, () -> !following(election), "the mayor never gave up", () ->
                        holds(helper, 80, () -> !following(election),
                                "the mayor retried an unreachable candidate at once",
                                () -> finish(helper, election))));
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_follow_dimension", timeoutTicks = 600)
    public static void mayorStopsWhenTheCandidateChangesDimension(GameTestHelper helper) {
        Election election = election(helper, new BlockPos(16, 1, 3));
        ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
        until(helper, 100, () -> following(election), "the mayor never started following", () -> {
            // Only the level the behavior reads changes; a full transfer would load a second world.
            election.player().setServerLevel(nether);
            helper.runAfterDelay(2, () -> holds(helper, 30,
                    () -> !following(election) && !ownsWalkTarget(election),
                    "the mayor kept following into another dimension", () -> {
                        election.player().setServerLevel(helper.getLevel());
                        finish(helper, election);
                    }));
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_follow_foreign", timeoutTicks = 400)
    public static void mayorDoesNotFollowAForeignVillagesCandidate(GameTestHelper helper) {
        Election election = election(helper, new BlockPos(16, 1, 3));
        // The mayor stays a member of a village whose candidacy ended; another village has one.
        election.village().clearGovernorCandidate();
        BlockPos far = helper.absolutePos(new BlockPos(16, 1, 16));
        VillageRecord foreign = VillageRegistryData.get(helper.getLevel()).getOrCreateVillage(
                UUID.randomUUID(), far, new AABB(far).inflate(2.0D));
        foreign.becomeGovernorCandidate(election.player().getUUID(),
                Config.governorCandidateOpinionThreshold + 1, helper.getLevel().getGameTime());
        holds(helper, 80, () -> !following(election), "the mayor followed a foreign candidate", () -> {
            VillageRegistryData.get(helper.getLevel()).removeScenarioVillage(foreign.getVillageId());
            finish(helper, election);
        });
    }

    @GameTest(template = "empty_3x3x3")
    public static void onlyTheMayorsPackagesHoldTheMayorBehaviors(GameTestHelper helper) {
        VillagerProfession mayor = ECAPVillagerProfessions.MAYOR.get();
        for (VillagerProfession profession : new VillagerProfession[] {
                mayor, VillagerProfession.FARMER, VillagerProfession.NONE}) {
            long expected = profession == mayor ? 1L : 0L;
            var idle = net.minecraft.world.entity.ai.behavior.VillagerGoalPackages
                    .getIdlePackage(profession, 0.5F);
            var meet = net.minecraft.world.entity.ai.behavior.VillagerGoalPackages
                    .getMeetPackage(profession, 0.5F);
            var work = net.minecraft.world.entity.ai.behavior.VillagerGoalPackages
                    .getWorkPackage(profession, 0.5F);
            var rest = net.minecraft.world.entity.ai.behavior.VillagerGoalPackages
                    .getRestPackage(profession, 0.5F);
            for (var list : java.util.List.of(idle, meet, work)) {
                helper.assertValueEqual(list.stream()
                        .filter(entry -> entry.getSecond() instanceof MayorFollowCandidateBehavior)
                        .count(), expected, "follow behaviors for " + profession.name());
            }
            helper.assertValueEqual(work.stream()
                    .filter(entry -> entry.getSecond() instanceof MayorDoorRepairBehavior)
                    .count(), expected, "door repair behaviors for " + profession.name());
            helper.assertTrue(rest.stream().noneMatch(entry ->
                            entry.getSecond() instanceof MayorFollowCandidateBehavior
                                    || entry.getSecond() instanceof MayorDoorRepairBehavior),
                    "mayor work reached the REST package");
        }
        helper.succeed();
    }
}
