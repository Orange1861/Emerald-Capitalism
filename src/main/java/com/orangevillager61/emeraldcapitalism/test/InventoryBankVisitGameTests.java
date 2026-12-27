package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import com.orangevillager61.emeraldcapitalism.behavior.VillagerGoalPackageIntegration;
import com.orangevillager61.emeraldcapitalism.block.entity.BankBlockEntity;
import com.orangevillager61.emeraldcapitalism.block.entity.EmeraldChestBlockEntity;
import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerInventoryBankBehavior;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.world.bank.BankAccountData;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;

/** The inventory-bank visit on the Brain: placement, interruptions, and who may move the villager. */
@GameTestHolder(EmeraldCapitalism.MODID)
@PrefixGameTestTemplate(false)
public final class InventoryBankVisitGameTests {

    private static final String OWNER = "emeraldcapitalism:inventory_bank_visit";

    private InventoryBankVisitGameTests() {
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_bank_visit_package")
    public static void theVisitIsOneCoreBehaviorForEveryVillager(GameTestHelper helper) {
        long inCore = VillagerGoalPackageIntegration.addCoreBehaviors(
                        VillagerGoalPackageIntegration.addCoreBehaviors(List.of())).stream()
                .filter(entry -> entry.getSecond() instanceof VillagerInventoryBankBehavior)
                .count();
        helper.assertValueEqual((int) inCore, 1, "bank visit behaviors in the CORE package");
        for (var other : List.of(VillagerGoalPackageIntegration.addIdleBehaviors(List.of()),
                VillagerGoalPackageIntegration.addMeetBehaviors(List.of()),
                VillagerGoalPackageIntegration.addWorkBehaviors(List.of()))) {
            helper.assertTrue(other.stream()
                            .noneMatch(entry -> entry.getSecond() instanceof VillagerInventoryBankBehavior),
                    "a second bank visit behavior was placed in an activity package");
        }
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_bank_visit_interruptions")
    public static void anInterruptedVisitReleasesItsWalkAndIsStillOwed(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        Villager villager = sellerAwayFromBank(helper);
        BankGameplayGameTests.BankVisit visit = BankGameplayGameTests.bankVisit(helper, villager);

        helper.assertTrue(visit.tryStart(), "the visit did not start");
        helper.assertTrue(ownsWalk(villager), "the visit published no walk target");
        villager.getBrain().setActiveActivityIfPossible(Activity.PANIC);
        assertStopped(helper, visit, villager, "panic");
        helper.assertFalse(visit.tryStart(), "a visit started during panic");
        villager.getBrain().setActiveActivityIfPossible(Activity.IDLE);

        helper.assertTrue(visit.tryStart(), "the visit cut short by panic was lost for the day");
        villager.startSleeping(villager.blockPosition());
        assertStopped(helper, visit, villager, "sleep");
        villager.stopSleeping();

        helper.assertTrue(visit.tryStart(), "the visit cut short by sleep was lost for the day");
        villager.setTradingPlayer(helper.makeMockPlayer(GameType.SURVIVAL));
        assertStopped(helper, visit, villager, "trading");
        villager.setTradingPlayer(null);

        helper.assertTrue(visit.tryStart(), "the visit cut short by a trade was lost for the day");
        villager.refreshBrain(level);
        visit.stop();
        helper.assertFalse(ownsWalk(villager), "a rebuilt Brain kept the visit's walk target");
        helper.assertValueEqual(villager.getInventory().countItem(Items.BREAD), 38,
                "an interrupted visit moved items");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_bank_visit_walk_target")
    public static void theVisitTakesBackAStrollButYieldsToAHigherRank(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        Villager villager = sellerAwayFromBank(helper);
        BankGameplayGameTests.BankVisit visit = BankGameplayGameTests.bankVisit(helper, villager);
        helper.assertTrue(visit.tryStart(), "the visit did not start");
        helper.assertFalse(new BrainMovementIntent("test:work", BrainMovementIntent.ORDINARY, 100L)
                .mayPublishOver(villager), "ordinary work could publish over a bank visit");

        BlockPos elsewhere = helper.absolutePos(new BlockPos(15, 1, 15));
        villager.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(elsewhere, 0.5F, 0));
        visit.tick();
        helper.assertTrue(visit.isRunning() && ownsWalk(villager), "a stroll pulled the villager off the visit");

        BrainMovementIntent begging = new BrainMovementIntent("test:begging", BrainMovementIntent.BEGGING, 100L);
        begging.walkTo(villager, elsewhere, 0.5F, 0, level.getGameTime());
        visit.tick();
        helper.assertFalse(visit.isRunning(), "the visit kept running under a higher rank");
        helper.assertTrue(begging.ownsWalkTarget(villager), "the stopped visit erased a newer walk target");
        helper.assertFalse(visit.tryStart(), "a visit started over a higher rank");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_bank_visit_golem_smith")
    public static void aSmithReservedForAGolemDoesNotVisit(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        BankBlockEntity bank = BankGameplayGameTests.setupBreadBank(helper, 15);
        if (level.getBlockEntity(helper.absolutePos(new BlockPos(1, 1, 2)))
                instanceof EmeraldChestBlockEntity chest) {
            chest.setItem(1, new ItemStack(Items.EMERALD_BLOCK, 64));
            chest.setItem(2, new ItemStack(Items.PUMPKIN));
        }
        bank.setGolemConstructionPos(helper.absolutePos(new BlockPos(3, 1, 3)));
        BankBlockEntity.serverTick(level, bank.getBlockPos(), bank.getBlockState(), bank);
        Villager smith = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        smith.setVillagerData(smith.getVillagerData()
                .setProfession(ECAPVillagerProfessions.EMERALDSMITH.get()));
        smith.getInventory().setItem(0, new ItemStack(Items.BREAD, 38));

        helper.assertTrue(BankGameplayGameTests.wouldVisitBank(helper, smith),
                "a smith with bread to sell did not visit the bank before any reservation");
        helper.assertTrue(bank.beginGolemConstruction(smith.getUUID()), "no golem reservation to test");
        helper.assertFalse(BankGameplayGameTests.wouldVisitBank(helper, smith),
                "a smith left for the bank while reserved for a golem");
        BankBlockEntity.releaseGolemConstructionOwner(level, smith.getUUID());
        helper.assertTrue(BankGameplayGameTests.wouldVisitBank(helper, smith),
                "the released smith could not visit the bank");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_bank_visit_unreachable", timeoutTicks = 1_600)
    public static void anUnreachableBankEndsTheVisitWithoutMovingItems(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        BankGameplayGameTests.fillFloor(helper, 20, 20);
        BankGameplayGameTests.setupMarketBank(helper, Items.BREAD, 15, 24);
        for (int x = 8; x <= 12; x++) {
            for (int z = 8; z <= 12; z++) {
                if (x == 8 || x == 12 || z == 8 || z == 12) {
                    for (int y = 1; y <= 3; y++) {
                        helper.setBlock(new BlockPos(x, y, z), Blocks.GLASS.defaultBlockState());
                    }
                }
            }
        }
        Villager villager = helper.spawn(EntityType.VILLAGER, 10, 1, 10);
        villager.getInventory().setItem(0, new ItemStack(Items.BREAD, 38));
        BankAccountData.get(level).openAccount(villager.getUUID());

        boolean[] visited = {false};
        helper.onEachTick(() -> visited[0] |= BankGameplayGameTests.isVisitingBank(villager));
        helper.succeedWhen(() -> {
            helper.assertTrue(visited[0], "the visit never started");
            helper.assertFalse(BankGameplayGameTests.isVisitingBank(villager),
                    "the visit to an unreachable bank did not end");
            helper.assertFalse(ownsWalk(villager), "the failed visit left its walk target behind");
            helper.assertValueEqual(villager.getInventory().countItem(Items.BREAD), 38,
                    "an unreachable bank received items");
            helper.assertValueEqual(BankAccountData.get(level).getBalance(villager.getUUID()), 0,
                    "an unreachable bank paid the villager");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_bank_visit_cross_village")
    public static void aMemberOfAnotherVillageDoesNotVisitThisBank(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        BankGameplayGameTests.setupBreadBank(helper, 15);
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        villager.getInventory().setItem(0, new ItemStack(Items.BREAD, 38));
        helper.assertTrue(BankGameplayGameTests.wouldVisitBank(helper, villager),
                "a villager of the bank's village did not visit it");
        VillageRegistryData registry = VillageRegistryData.get(level);
        registry.getVillageFor(villager.blockPosition()).removeMember(villager.getUUID());
        helper.assertFalse(BankGameplayGameTests.wouldVisitBank(helper, villager),
                "a member of another village visited this village's bank");
        helper.succeed();
    }

    private static Villager sellerAwayFromBank(GameTestHelper helper) {
        BankGameplayGameTests.fillFloor(helper, 20, 20);
        BankGameplayGameTests.setupMarketBank(helper, Items.BREAD, 15, 24);
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 10, 1, 10);
        villager.getInventory().setItem(0, new ItemStack(Items.BREAD, 38));
        return villager;
    }

    private static void assertStopped(GameTestHelper helper, BankGameplayGameTests.BankVisit visit,
                                      Villager villager, String reason) {
        visit.tick();
        helper.assertFalse(visit.isRunning(), "the visit kept running through " + reason);
        helper.assertFalse(ownsWalk(villager), reason + " left the visit's walk target behind");
    }

    private static boolean ownsWalk(Villager villager) {
        return OWNER.equals(BrainMovementIntent.ownerOf(
                villager.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null)));
    }
}
