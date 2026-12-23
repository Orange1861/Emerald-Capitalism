package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.Config;
import com.orangevillager61.emeraldcapitalism.block.entity.BankBlockEntity;
import com.orangevillager61.emeraldcapitalism.block.entity.EmeraldChestBlockEntity;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;

import static com.orangevillager61.emeraldcapitalism.test.MayorTestSupport.hasTask;
import static com.orangevillager61.emeraldcapitalism.test.MayorTestSupport.holds;
import static com.orangevillager61.emeraldcapitalism.test.MayorTestSupport.until;

/** Natural-AI tests of the mayor's door repair: the whole errand, then each way it can end early. */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class MayorDoorRepairGameTests {

    private static final BlockPos BANK = new BlockPos(7, 1, 8);
    private static final BlockPos CHEST = new BlockPos(7, 1, 9);
    private static final BlockPos DOOR = new BlockPos(14, 1, 8);
    private static final BlockPos SPAWN = new BlockPos(3, 1, 3);
    private static final int TRIP = 500;

    private MayorDoorRepairGameTests() {
    }

    private record Errand(GameTestHelper helper, VillageRecord village, BankBlockEntity bank,
                          Villager mayor) {
        BlockPos door() {
            return helper.absolutePos(DOOR);
        }

        boolean doorStands() {
            ServerLevel level = helper.getLevel();
            return VillageRecord.isDoorBase(level.getBlockState(door()))
                    && level.getBlockState(door().above()).is(Blocks.OAK_DOOR);
        }

        boolean claimed() {
            return !village.getClaimedDoorPositions().isEmpty();
        }

        int doors() {
            return mayor.getInventory().countItem(Items.OAK_DOOR);
        }

        boolean repairing() {
            return hasTask(mayor, VillagerTask.FETCHING_DOOR_SUPPLIES)
                    || hasTask(mayor, VillagerTask.REPAIRING_DOOR);
        }

        /** The task ended early and nothing is left behind: no claim, no carried door. */
        boolean abandoned() {
            return !repairing() && !claimed() && doors() == 0;
        }

        void finish() {
            mayor.discard();
            VillageRegistryData registry = VillageRegistryData.get(helper.getLevel());
            registry.deregisterBankPosition(village.getVillageId(), helper.absolutePos(BANK));
            registry.removeScenarioVillage(village.getVillageId());
            helper.succeed();
        }
    }

    private static Errand errand(GameTestHelper helper, int planks) {
        ServerLevel level = helper.getLevel();
        MayorTestSupport.installFloor(helper);
        BlockPos bankPos = helper.absolutePos(BANK);
        helper.setBlock(BANK, ECAPBlocks.BANK.get().defaultBlockState());
        helper.setBlock(CHEST, ECAPBlocks.EMERALD_CHEST.get().defaultBlockState());
        VillageRegistryData registry = VillageRegistryData.get(level);
        BlockPos centre = helper.absolutePos(new BlockPos(10, 1, 10));
        VillageRecord village = registry.getOrCreateVillage(UUID.randomUUID(), centre,
                GameTestVillages.withinTest(helper, new AABB(centre).inflate(16.0D)));
        village.setDoorRepairEnabled(true);
        village.addDoor(helper.absolutePos(DOOR), Blocks.OAK_DOOR.defaultBlockState()
                .setValue(DoorBlock.FACING, Direction.WEST)
                .setValue(DoorBlock.HINGE, DoorHingeSide.RIGHT));
        village.markDoorMissing(helper.absolutePos(DOOR));
        registry.registerBankPosition(village.getVillageId(), bankPos);
        BankBlockEntity bank = (BankBlockEntity) level.getBlockEntity(bankPos);
        EmeraldChestBlockEntity chest =
                (EmeraldChestBlockEntity) level.getBlockEntity(helper.absolutePos(CHEST));
        bank.setVillageId(village.getVillageId());
        if (planks > 0) {
            chest.setItem(0, new ItemStack(Items.OAK_PLANKS, planks));
        }
        BankBlockEntity.serverTick(level, bankPos, level.getBlockState(bankPos), bank);
        Villager mayor = MayorTestSupport.workingMayor(helper, village, SPAWN);
        return new Errand(helper, village, bank, mayor);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_repair_journey", timeoutTicks = 800)
    public static void mayorFetchesPlanksAndRebuildsTheMissingDoor(GameTestHelper helper) {
        Errand errand = errand(helper, 6);
        until(helper, TRIP, errand::doorStands, "the mayor did not rebuild the door", () ->
                helper.runAfterDelay(2, () -> {
                    BlockState lower = helper.getLevel().getBlockState(errand.door());
                    helper.assertValueEqual(lower.getValue(DoorBlock.FACING), Direction.WEST, "door facing");
                    helper.assertValueEqual(lower.getValue(DoorBlock.HINGE), DoorHingeSide.RIGHT, "door hinge");
                    helper.assertValueEqual(errand.bank().getTotalPlankCount(), 0, "planks left in the bank");
                    helper.assertTrue(errand.abandoned(), "the finished repair left a claim, door, or task");
                    helper.assertTrue(errand.village().getMissingDoorRegistry().isEmpty(),
                            "the repaired door is still recorded as missing");
                    errand.finish();
                }));
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_repair_disabled", timeoutTicks = 800)
    public static void disablingRepairMidTripRefundsThePlanks(GameTestHelper helper) {
        Errand errand = errand(helper, 6);
        until(helper, TRIP, () -> errand.doors() == 1, "the mayor never crafted the door", () -> {
            errand.village().setDoorRepairEnabled(false);
            helper.runAfterDelay(2, () -> {
                helper.assertTrue(errand.abandoned(), "the disabled repair did not end cleanly");
                helper.assertValueEqual(errand.bank().getTotalPlankCount(), 6, "planks refunded");
                helper.assertFalse(errand.doorStands(), "a door was placed after repair was disabled");
                errand.finish();
            });
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_repair_race", timeoutTicks = 800)
    public static void anotherRepairRefundsTheMayorsPlanksOnce(GameTestHelper helper) {
        Errand errand = errand(helper, 6);
        until(helper, TRIP, () -> errand.doors() == 1, "the mayor never crafted the door", () -> {
            ServerLevel level = helper.getLevel();
            BlockState lower = Blocks.OAK_DOOR.defaultBlockState()
                    .setValue(DoorBlock.FACING, Direction.NORTH);
            level.setBlock(errand.door(), lower, Block.UPDATE_ALL);
            level.setBlock(errand.door().above(), lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER),
                    Block.UPDATE_ALL);
            helper.runAfterDelay(5, () -> {
                helper.assertTrue(errand.abandoned(), "the raced repair did not end cleanly");
                helper.assertValueEqual(errand.bank().getTotalPlankCount(), 6, "planks refunded");
                helper.assertValueEqual(level.getBlockState(errand.door()).getValue(DoorBlock.FACING),
                        Direction.NORTH, "the other actor's door was overwritten");
                errand.finish();
            });
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_repair_trade", timeoutTicks = 1_200)
    public static void tradingInterruptsTheRepairAndItStartsOver(GameTestHelper helper) {
        Errand errand = errand(helper, 6);
        until(helper, TRIP, () -> errand.doors() == 1, "the mayor never crafted the door", () -> {
            Player trader = helper.makeMockPlayer(GameType.SURVIVAL);
            trader.moveTo(errand.mayor().getX() + 1.0D, errand.mayor().getY(), errand.mayor().getZ(),
                    0.0F, 0.0F);
            errand.mayor().setTradingPlayer(trader);
            helper.runAfterDelay(2, () -> {
                helper.assertTrue(errand.abandoned(), "the trade did not end the repair cleanly");
                helper.assertValueEqual(errand.bank().getTotalPlankCount(), 6, "planks refunded");
                errand.mayor().setTradingPlayer(null);
                until(helper, TRIP, errand::doorStands, "the repair did not start over", errand::finish);
            });
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_repair_panic", timeoutTicks = 1_200)
    public static void panicInterruptsTheRepairAndItStartsOver(GameTestHelper helper) {
        Errand errand = errand(helper, 6);
        until(helper, TRIP, () -> errand.doors() == 1, "the mayor never crafted the door", () -> {
            // Far from the door, so the errand cannot finish before the mayor notices the zombie.
            BlockPos far = helper.absolutePos(new BlockPos(3, 1, 16));
            errand.mayor().moveTo(far.getX() + 0.5D, far.getY(), far.getZ() + 0.5D, 0.0F, 0.0F);
            Zombie zombie = helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new BlockPos(3, 1, 14));
            until(helper, 100, errand::abandoned, "panic did not end the repair cleanly", () -> {
                helper.assertFalse(errand.doorStands(), "the door was placed before panic took over");
                helper.assertValueEqual(errand.bank().getTotalPlankCount(), 6, "planks refunded");
                zombie.discard();
                until(helper, TRIP, errand::doorStands, "the repair did not start over", errand::finish);
            });
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_repair_rest", timeoutTicks = 800)
    public static void restHoursEndTheRepairAndRefundThePlanks(GameTestHelper helper) {
        long previousDayTime = helper.getLevel().getDayTime();
        Errand errand = errand(helper, 6);
        until(helper, TRIP, () -> errand.doors() == 1, "the mayor never crafted the door", () -> {
            helper.getLevel().setDayTime(13_000L);
            until(helper, 100, errand::abandoned, "rest hours did not end the repair cleanly", () ->
                    holds(helper, 40, () -> errand.abandoned() && !errand.doorStands(),
                            "the mayor kept repairing at rest", () -> {
                                helper.assertValueEqual(errand.bank().getTotalPlankCount(), 6,
                                        "planks refunded");
                                helper.getLevel().setDayTime(previousDayTime);
                                errand.finish();
                            }));
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_repair_unload", timeoutTicks = 800)
    public static void removingTheMayorReleasesTheDoorClaim(GameTestHelper helper) {
        Errand errand = errand(helper, 6);
        until(helper, TRIP, errand::claimed, "the mayor never claimed the door", () -> {
            errand.mayor().discard();
            helper.runAfterDelay(2, () -> {
                helper.assertFalse(errand.claimed(), "a removed mayor kept the door claim");
                errand.finish();
            });
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_repair_carried", timeoutTicks = 800)
    public static void aDoorStillCarriedIsPlacedWithoutAnotherBankVisit(GameTestHelper helper) {
        Errand errand = errand(helper, 0);
        errand.mayor().getInventory().addItem(new ItemStack(Items.OAK_DOOR));
        until(helper, TRIP, errand::doorStands, "the mayor did not place the carried door", () -> {
            helper.assertValueEqual(errand.doors(), 0, "doors left in the inventory");
            errand.finish();
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_repair_refused", timeoutTicks = 400)
    public static void mayorDoesNotStartWithoutPlanksOrAnUnclaimedDoor(GameTestHelper helper) {
        Errand errand = errand(helper, 5);
        holds(helper, 120, () -> errand.abandoned() && errand.bank().getTotalPlankCount() == 5,
                "the mayor started with too few planks", () -> {
                    helper.assertTrue(errand.village()
                                    .claimDoorPosition(errand.door(), UUID.randomUUID()).isPresent(),
                            "could not claim the door for another mayor");
                    EmeraldChestBlockEntity chest = (EmeraldChestBlockEntity) helper.getLevel()
                            .getBlockEntity(helper.absolutePos(CHEST));
                    chest.setItem(0, new ItemStack(Items.OAK_PLANKS, 6));
                    holds(helper, 140, () -> !errand.repairing() && errand.doors() == 0,
                            "the mayor took a door another mayor holds", errand::finish);
                });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_mayor_repair_escort", timeoutTicks = 800)
    public static void escortingACandidateTakesOverFromTheRepair(GameTestHelper helper) {
        Errand errand = errand(helper, 6);
        until(helper, TRIP, () -> errand.doors() == 1, "the mayor never crafted the door", () -> {
            ServerPlayer player = MayorTestSupport.connectPlayer(helper, new BlockPos(3, 1, 16));
            errand.village().adjustOpinionModifier(player.getUUID(),
                    Config.governorCandidateOpinionThreshold + 1);
            helper.assertTrue(errand.village().becomeGovernorCandidate(player.getUUID(),
                            Config.governorCandidateOpinionThreshold + 1, helper.getLevel().getGameTime()),
                    "could not start the governor candidate process");
            until(helper, 40, () -> hasTask(errand.mayor(), VillagerTask.FOLLOWING_CANDIDATE)
                    && errand.abandoned(), "following did not take over the repair", () -> {
                helper.assertValueEqual(errand.bank().getTotalPlankCount(), 6, "planks refunded");
                MayorTestSupport.disconnect(player);
                errand.finish();
            });
        });
    }

    @GameTest(template = "empty_3x3x3")
    public static void nonPlayerDoorRemovalBecomesRepairTarget(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos doorPos = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos bellPos = helper.absolutePos(new BlockPos(0, 1, 1));
        for (int x = 0; x <= 2; x++) {
            level.setBlock(helper.absolutePos(new BlockPos(x, 0, 1)),
                    Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
        }

        BlockState lower = Blocks.OAK_DOOR.defaultBlockState()
                .setValue(DoorBlock.FACING, Direction.EAST)
                .setValue(DoorBlock.HINGE, DoorHingeSide.RIGHT);
        level.setBlock(doorPos, lower, Block.UPDATE_ALL);
        level.setBlock(doorPos.above(), lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER),
                Block.UPDATE_ALL);

        VillageRecord village = VillageRegistryData.get(level).getOrCreateVillage(
                UUID.randomUUID(), bellPos, new AABB(bellPos).inflate(6.0D));
        village.fullScan(level);
        helper.assertTrue(village.getDoorRegistry().contains(doorPos),
                "door was not present in the published village cache");
        VillageRecord.DoorPlacement placement = village.getDoorPlacement(doorPos);
        helper.assertTrue(placement != null,
                "door placement was not present in the published village cache");
        if (placement != null) {
            helper.assertValueEqual(placement.facing(), Direction.EAST,
                    "door facing was not recorded in the village cache");
            helper.assertValueEqual(placement.hinge(), DoorHingeSide.RIGHT,
                    "door hinge side was not recorded in the village cache");
        }

        // This is the same direct world mutation used by BreakDoorGoal after
        // its 240-tick breaking animation completes.
        level.removeBlock(doorPos, false);
        level.removeBlock(doorPos.above(), false);

        VillageRegistryManager manager = new VillageRegistryManager(level);
        for (int tick = 0; tick < 20; tick++) {
            manager.tick(level);
        }
        manager.shutdown();

        helper.assertTrue(village.getMissingDoorRegistry().contains(doorPos),
                "periodic village verification did not queue the removed door");
        helper.assertValueEqual(village.getDoorPlacement(doorPos), placement,
                "door placement was discarded when the door became missing");
        VillageRegistryData.get(level).removeScenarioVillage(village.getVillageId());
        helper.succeed();
    }
}
