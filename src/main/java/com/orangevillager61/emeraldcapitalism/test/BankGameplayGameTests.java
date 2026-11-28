package com.orangevillager61.emeraldcapitalism.test;

import com.mojang.authlib.GameProfile;
import com.orangevillager61.emeraldcapitalism.attachments.EmeraldCapitalismAttachments;
import com.orangevillager61.emeraldcapitalism.block.BankBlock;
import com.orangevillager61.emeraldcapitalism.block.entity.BankBlockEntity;
import com.orangevillager61.emeraldcapitalism.block.entity.EmeraldChestBlockEntity;
import com.orangevillager61.emeraldcapitalism.block.entity.EmeraldOreProcessorBlockEntity;
import com.orangevillager61.emeraldcapitalism.entity.EmeraldGolem;
import com.orangevillager61.emeraldcapitalism.entity.ai.FarmerBreadConversionGoal;
import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerInventoryBankGoal;
import com.orangevillager61.emeraldcapitalism.entity.ai.ActiveVillagerTasks;
import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerTaskSource;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.entity.ai.VaultGolemGoals;
import com.orangevillager61.emeraldcapitalism.event.VillagerSpawnEvents;
import com.orangevillager61.emeraldcapitalism.market.MarketItem;
import com.orangevillager61.emeraldcapitalism.market.MarketRegistry;
import com.orangevillager61.emeraldcapitalism.market.MarketTradeService;
import com.orangevillager61.emeraldcapitalism.market.TradeSide;
import com.orangevillager61.emeraldcapitalism.menu.BankMenuOpenData;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPEntityTypes;
import com.orangevillager61.emeraldcapitalism.registry.ECAPItems;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.util.ChunkSaveCompat;
import com.orangevillager61.emeraldcapitalism.util.BankEmployeeLookup;
import com.orangevillager61.emeraldcapitalism.util.VillagerBreedingSessions;
import com.orangevillager61.emeraldcapitalism.util.PerformanceTimingCounters;
import com.orangevillager61.emeraldcapitalism.world.bank.BankAccountData;
import com.orangevillager61.emeraldcapitalism.world.bank.BankReputationData;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import com.orangevillager61.emeraldcapitalism.world.village.VillagerPOIRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;
import java.util.Map;

@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class BankGameplayGameTests {

    private static final UUID VILLAGE_ID = UUID.fromString("abcdefab-cdef-abcd-efab-cdefabcdefab");
    private static final UUID GOLEM_ONE = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID GOLEM_TWO = UUID.fromString("10000000-0000-0000-0000-000000000002");
    private static final UUID CONSTRUCTION_VILLAGER = UUID.fromString("20000000-0000-0000-0000-000000000001");

    private BankGameplayGameTests() {
    }

    @GameTest(template = "empty_20x3x20")
    public static void containingBankLookupRejectsForeignVillageMember(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos homeBankPos = helper.absolutePos(new BlockPos(2, 1, 2));
        BlockPos foreignBankPos = helper.absolutePos(new BlockPos(16, 1, 2));
        helper.setBlock(new BlockPos(2, 1, 2), ECAPBlocks.BANK.get().defaultBlockState());
        helper.setBlock(new BlockPos(16, 1, 2), ECAPBlocks.BANK.get().defaultBlockState());

        BankBlockEntity homeBank = bankAt(helper, homeBankPos);
        BankBlockEntity foreignBank = bankAt(helper, foreignBankPos);
        if (homeBank == null || foreignBank == null) {
            return;
        }

        VillageRegistryData registry = VillageRegistryData.get(level);
        UUID homeVillageId = UUID.randomUUID();
        UUID foreignVillageId = UUID.randomUUID();
        VillageRecord homeVillage = registry.getOrCreateVillage(homeVillageId, homeBankPos,
                new AABB(homeBankPos).inflate(4.0D));
        VillageRecord foreignVillage = registry.getOrCreateVillage(foreignVillageId, foreignBankPos,
                new AABB(foreignBankPos).inflate(4.0D));
        registry.registerBankPosition(homeVillageId, homeBankPos);
        registry.registerBankPosition(foreignVillageId, foreignBankPos);
        homeBank.setVillageId(homeVillageId);
        foreignBank.setVillageId(foreignVillageId);

        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 16, 1, 2);
        foreignVillage.removeMember(villager.getUUID());
        homeVillage.addMember(new VillagerPOIRecord(
                villager.getUUID(), villager.getName().getString(), "NONE",
                null, null, null, villager.getHealth(), VillagerPOIRecord.Status.ACTIVE,
                0, level.getGameTime()));

        helper.assertTrue(BankEmployeeLookup.findContainingVillageBank(level, villager) == null,
                "foreign village bank was returned solely because the villager stood inside its bounds");
        helper.assertTrue(BankEmployeeLookup.findVillageBank(level, villager) == homeBank,
                "durable membership fallback did not resolve the villager's home bank");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void villagerBuysBreadToTwicePersonalTargetUsingAccount(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        BankBlockEntity bank = setupBreadBank(helper, 45);
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        BankAccountData.get(level).openAccount(villager.getUUID());

        VillagerInventoryBankGoal goal = new VillagerInventoryBankGoal(villager);
        helper.assertTrue(goal.canUse(), "understocked villager did not find its daily bank delivery");
        goal.start();
        helper.assertTrue(goal.canContinueToUse(), "bread trade goal did not reach its active state");
        goal.tick();
        goal.stop();

        helper.assertValueEqual(countItem(villager, Items.BREAD), 30,
                "villager did not buy bread up to twice its personal target");
        helper.assertValueEqual(bank.getMarketStock(level, Items.BREAD), 15,
                "bank bread stock did not decrease by the villager purchase");
        helper.assertTrue(BankAccountData.get(level).getBalance(villager.getUUID()) < 0,
                "villager bread purchase did not debit its account");
        helper.assertValueEqual(countItem(villager, Items.EMERALD), 0,
                "villager bread purchase created tangible emeralds");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void villagerSellsExcessBreadForAccountCredit(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        BankBlockEntity bank = setupBreadBank(helper, 15);
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        villager.getInventory().setItem(0, new ItemStack(Items.BREAD, 38));
        BankAccountData.get(level).openAccount(villager.getUUID());

        VillagerInventoryBankGoal goal = new VillagerInventoryBankGoal(villager);
        helper.assertTrue(goal.canUse(), "overstocked villager did not find its daily bank delivery");
        goal.start();
        helper.assertTrue(goal.canContinueToUse(), "bread sale goal did not reach its active state");
        goal.tick();
        goal.stop();

        helper.assertValueEqual(countItem(villager, Items.BREAD), 30,
                "villager did not sell excess bread down to twice its target");
        helper.assertValueEqual(bank.getMarketStock(level, Items.BREAD), 23,
                "bank bread stock did not increase by the villager sale");
        helper.assertTrue(BankAccountData.get(level).getBalance(villager.getUUID()) > 0,
                "villager bread sale did not credit its account");
        helper.assertValueEqual(countItem(villager, Items.EMERALD), 0,
                "villager bread sale created tangible emeralds");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void farmerSellsExcessWheatForAccountCredit(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        BankBlockEntity bank = setupMarketBank(helper, Items.WHEAT, 0);
        Villager farmer = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        farmer.setVillagerData(farmer.getVillagerData().setProfession(VillagerProfession.FARMER));
        farmer.getInventory().setItem(0, new ItemStack(Items.WHEAT, 64));
        BankAccountData.get(level).openAccount(farmer.getUUID());

        VillagerInventoryBankGoal goal = new VillagerInventoryBankGoal(farmer);
        helper.assertTrue(goal.canUse(), "farmer with excess wheat did not select a daytime bank sale");
        goal.start();
        helper.assertTrue(goal.canContinueToUse(), "wheat sale goal did not reach its active state");
        goal.tick();
        goal.stop();

        helper.assertValueEqual(countItem(farmer, Items.WHEAT), 24,
                "farmer did not retain one wheat trade batch after selling its surplus");
        helper.assertValueEqual(bank.getMarketStock(level, Items.WHEAT), 40,
                "bank did not receive the farmer's complete wheat sale batches");
        helper.assertTrue(BankAccountData.get(level).getBalance(farmer.getUUID()) > 0,
                "dynamic wheat sale did not credit the farmer's account");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void farmerConvertsOwnWheatIntoBread(GameTestHelper helper) {
        Villager farmer = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 1, 1, 1);
        farmer.setVillagerData(farmer.getVillagerData().setProfession(VillagerProfession.FARMER));
        farmer.getInventory().setItem(0, new ItemStack(Items.WHEAT, 20));

        FarmerBreadConversionGoal goal = new FarmerBreadConversionGoal(farmer);
        helper.assertTrue(goal.canUse(), "farmer did not select local wheat-to-bread conversion");
        goal.start();
        goal.tick();
        goal.stop();

        helper.assertValueEqual(countItem(farmer, Items.WHEAT), 2,
                "farmer did not retain the incomplete wheat recipe remainder");
        helper.assertValueEqual(countItem(farmer, Items.BREAD), 6,
                "farmer did not convert complete wheat recipes into bread locally");
        helper.succeed();
    }

    @GameTest(template = "empty_3x3x3", batch = "ecap_farmer_real_goal", timeoutTicks = 100)
    public static void farmerConvertsOwnWheatThroughRealGoalSelector(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(1_000L);
        fillFloor(helper, 3, 3);
        Villager farmer = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        farmer.setVillagerData(farmer.getVillagerData().setProfession(VillagerProfession.FARMER));
        farmer.refreshBrain(level);
        farmer.getInventory().setItem(0, new ItemStack(Items.WHEAT, 20));

        var conversionEntry = farmer.goalSelector.getAvailableGoals().stream()
                .filter(entry -> entry.getGoal() instanceof FarmerBreadConversionGoal)
                .findFirst()
                .orElse(null);
        FarmerBreadConversionGoal conversionGoal = conversionEntry == null ? null
                : (FarmerBreadConversionGoal) conversionEntry.getGoal();
        helper.assertTrue(conversionGoal != null,
                "spawned farmer did not receive the farmer-level bread conversion goal");
        helper.assertTrue(conversionGoal != null && conversionGoal.canUse(),
                "spawned farmer's bread conversion goal was not eligible with 20 wheat");
        helper.runAfterDelay(10, () -> helper.assertTrue(
                conversionEntry != null && conversionEntry.isRunning()
                        || countItem(farmer, Items.BREAD) == 6,
                "farmer goal was eligible but did not start; time=" + level.getGameTime()
                        + ", alive=" + farmer.isAlive() + ", noAi=" + farmer.isNoAi()
                        + ", sleeping=" + farmer.isSleeping() + ", pos=" + farmer.position()
                        + ", running=" + (conversionEntry != null && conversionEntry.isRunning())));
        helper.succeedWhen(() -> {
            helper.assertValueEqual(countItem(farmer, Items.WHEAT), 2,
                    "real farmer goal did not retain the incomplete wheat recipe remainder");
            helper.assertValueEqual(countItem(farmer, Items.BREAD), 6,
                    "real farmer goal did not convert wheat into bread");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_job_seeker_delivery_real_goal", timeoutTicks = 800)
    public static void jobSeekerClaimsWorkstationBeforeVisitingBank(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        fillFloor(helper, 20, 20);
        // The bank and the workstation lie in opposite directions from the villager.
        setupMarketBankAt(helper, Items.BREAD, 15, 18, new BlockPos(2, 1, 10));
        BlockPos composterPos = new BlockPos(16, 1, 10);
        helper.setBlock(composterPos, Blocks.COMPOSTER);
        Villager villager = helper.spawn(EntityType.VILLAGER, 9, 1, 10);
        villager.getInventory().setItem(0, new ItemStack(Items.BREAD, 38));
        BankAccountData.get(level).openAccount(villager.getUUID());
        villager.getBrain().setMemory(MemoryModuleType.POTENTIAL_JOB_SITE,
                GlobalPos.of(level.dimension(), helper.absolutePos(composterPos)));
        var tradeEntry = villager.goalSelector.getAvailableGoals().stream()
                .filter(entry -> entry.getGoal() instanceof VillagerInventoryBankGoal)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("spawned villager has no bank delivery goal"));

        helper.onEachTick(() -> helper.assertFalse(tradeEntry.isRunning()
                        && villager.getBrain().hasMemoryValue(MemoryModuleType.POTENTIAL_JOB_SITE),
                "bank visit ran while the villager was walking to a workstation"));
        helper.succeedWhen(() -> {
            helper.assertValueEqual(villager.getVillagerData().getProfession(), VillagerProfession.FARMER,
                    "job seeker did not claim the composter");
            helper.assertValueEqual(countItem(villager, Items.BREAD), 30,
                    "bank delivery did not follow the job claim");
        });
    }

    @GameTest(template = "empty_20x3x20")
    public static void bankVisitYieldsToANewWorkstationAndResumes(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        fillFloor(helper, 20, 20);
        setupBreadBank(helper, 15);
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 4, 1, 1);
        villager.getInventory().setItem(0, new ItemStack(Items.BREAD, 38));
        BankAccountData.get(level).openAccount(villager.getUUID());

        VillagerInventoryBankGoal goal = new VillagerInventoryBankGoal(villager);
        helper.assertTrue(goal.canUse(), "overstocked villager did not find its daily bank delivery");
        goal.start();
        helper.assertTrue(goal.canContinueToUse(), "bank visit did not start");

        villager.getBrain().setMemory(MemoryModuleType.POTENTIAL_JOB_SITE,
                GlobalPos.of(level.dimension(), helper.absolutePos(new BlockPos(10, 1, 1))));
        helper.assertFalse(goal.canContinueToUse(), "bank visit continued after a workstation appeared");
        goal.stop();
        helper.assertFalse(goal.canUse(), "bank visit restarted while a workstation was waiting");

        villager.getBrain().eraseMemory(MemoryModuleType.POTENTIAL_JOB_SITE);
        helper.assertTrue(goal.canUse(), "interrupted daily bank visit was lost for the day");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_villager_daily_delivery_real_goal", timeoutTicks = 200)
    public static void villagerDailyBankDeliveryRunsThroughRealGoalSelector(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        fillFloor(helper, 20, 20);
        BankBlockEntity bank = setupBreadBank(helper, 15);
        EmeraldChestBlockEntity chest = (EmeraldChestBlockEntity) level.getBlockEntity(
                helper.absolutePos(new BlockPos(1, 1, 2)));
        Villager villager = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        villager.getInventory().setItem(0, new ItemStack(Items.BREAD, 38));
        BankAccountData.get(level).openAccount(villager.getUUID());

        var tradeEntry = villager.goalSelector.getAvailableGoals().stream()
                .filter(entry -> entry.getGoal() instanceof VillagerInventoryBankGoal)
                .findFirst()
                .orElse(null);
        VillagerInventoryBankGoal tradeGoal = tradeEntry == null ? null
                : (VillagerInventoryBankGoal) tradeEntry.getGoal();
        helper.assertTrue(tradeGoal != null,
                "spawned villager did not receive the daily bank delivery goal");
        helper.assertTrue(tradeGoal != null && tradeGoal.canUse(),
                "spawned villager's daily bank delivery goal was not eligible with 38 bread");
        helper.runAfterDelay(10, () -> helper.assertTrue(
                tradeEntry != null && tradeEntry.isRunning()
                        || countItem(villager, Items.BREAD) == 30,
                "daily bank delivery goal was eligible but did not start; time=" + level.getGameTime()
                        + ", alive=" + villager.isAlive() + ", noAi=" + villager.isNoAi()
                        + ", sleeping=" + villager.isSleeping() + ", pos=" + villager.position()
                        + ", running=" + (tradeEntry != null && tradeEntry.isRunning())));
        helper.succeedWhen(() -> {
            helper.assertValueEqual(countItem(villager, Items.BREAD), 30,
                    "real goal selector did not run the villager's daily bread delivery");
            helper.assertValueEqual(countItem(chest, Items.BREAD), 23,
                    "real goal selector did not update the bank chest after the bread delivery");
            helper.assertTrue(BankAccountData.get(level).getBalance(villager.getUUID()) > 0,
                    "real goal selector did not credit the villager's bank account");
        });
    }

    @GameTest(template = "empty_20x3x20")
    public static void bankTripsUseDistanceAwareNightBoundary(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(11_000L);
        setupMarketBank(helper, Items.PUMPKIN, 0, 32);

        Villager nearby = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        nearby.getInventory().setItem(0, new ItemStack(Items.PUMPKIN, 3));
        BankAccountData.get(level).openAccount(nearby.getUUID());
        VillagerInventoryBankGoal nearbyGoal = new VillagerInventoryBankGoal(nearby);
        helper.assertTrue(nearbyGoal.canUse(), "nearby villager did not start its daytime bank trip");
        nearbyGoal.start();

        Villager distant = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 3, 1, 1);
        distant.getInventory().setItem(0, new ItemStack(Items.PUMPKIN, 3));
        BankAccountData.get(level).openAccount(distant.getUUID());
        VillagerInventoryBankGoal distantGoal = new VillagerInventoryBankGoal(distant);
        helper.assertTrue(distantGoal.canUse(), "distant villager did not start its daytime bank trip");
        distantGoal.start();
        // Move the active trip beyond the safe night distance before dusk.
        distant.moveTo(26.5D, distant.getY(), distant.getZ(), 0.0F, 0.0F);

        level.setDayTime(12_000L);
        helper.assertTrue(nearbyGoal.canContinueToUse(),
                "villager close to the bank was stopped at night despite being within the safe range");
        helper.assertFalse(distantGoal.canContinueToUse(),
                "distant villager continued a dangerous bank trip after night began");
        nearbyGoal.stop();
        distantGoal.stop();

        level.setDayTime(18_000L);
        Villager nightVillager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        nightVillager.getInventory().setItem(0, new ItemStack(Items.PUMPKIN, 3));
        BankAccountData.get(level).openAccount(nightVillager.getUUID());
        helper.assertFalse(new VillagerInventoryBankGoal(nightVillager).canUse(),
                "villager started a new bank trip during the night");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_held_visit", timeoutTicks = 1_800)
    public static void theDailyBankVisitWaitsForTheLumberjacksTree(GameTestHelper helper) {
        LumberjackAtWork work = lumberjackBesideATallTree(helper);

        boolean[] pending = {false};
        // Remembered, because succeedWhen retries a failed assertion on the next tick.
        boolean[] interrupted = {false};
        helper.succeedWhen(() -> {
            if (!pending[0]) {
                helper.assertTrue(!helper.getBlockState(work.treeBase()).is(Blocks.OAK_LOG),
                        "the lumberjack has not started cutting");
                // The next day's visit window, with something to deliver.
                helper.getLevel().setDayTime(32_000L);
                work.lumberjack().getInventory().addItem(new ItemStack(Items.OAK_LOG, 64));
                pending[0] = true;
            }
            boolean visiting = isRunning(work);
            interrupted[0] |= visiting && helper.getBlockState(work.treeTop()).is(Blocks.OAK_LOG);
            helper.assertFalse(interrupted[0],
                    "the daily bank visit started with the lumberjack's tree unfinished");
            helper.assertTrue(visiting, "the daily visit has not started after the tree");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_full_inventory", timeoutTicks = 1_800)
    public static void aLumberjackThatRunsOutOfRoomVisitsTheBankAndThenFinishesItsTree(GameTestHelper helper) {
        LumberjackAtWork work = lumberjackBesideATallTree(helper);
        Villager lumberjack = work.lumberjack();

        boolean[] filled = {false};
        boolean[] visited = {false};
        helper.succeedWhen(() -> {
            if (!filled[0]) {
                helper.assertTrue(!helper.getBlockState(work.treeBase()).is(Blocks.OAK_LOG),
                        "the lumberjack has not started cutting");
                // No slot is left for another log.
                for (int slot = 0; slot < lumberjack.getInventory().getContainerSize(); slot++) {
                    lumberjack.getInventory().setItem(slot, new ItemStack(Items.STICK, 64));
                }
                filled[0] = true;
            }
            visited[0] |= isRunning(work) && helper.getBlockState(work.treeTop()).is(Blocks.OAK_LOG);
            helper.assertTrue(visited[0], "a full lumberjack did not leave for the bank");
            helper.assertFalse(helper.getBlockState(work.treeTop()).is(Blocks.OAK_LOG),
                    "the suspended tree was not finished after the visit");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_full_with_room", timeoutTicks = 1_800)
    public static void aLumberjackWithEverySlotUsedButRoomForLogsFinishesItsTreeFirst(GameTestHelper helper) {
        LumberjackAtWork work = lumberjackBesideATallTree(helper);
        Villager lumberjack = work.lumberjack();

        boolean[] filled = {false};
        // Remembered, because succeedWhen retries a failed assertion on the next tick.
        boolean[] leftPartway = {false};
        helper.succeedWhen(() -> {
            if (!filled[0]) {
                helper.assertTrue(!helper.getBlockState(work.treeBase()).is(Blocks.OAK_LOG),
                        "the lumberjack has not started cutting");
                // The collected log's stack still has room for the rest of the tree.
                for (int slot = 0; slot < lumberjack.getInventory().getContainerSize(); slot++) {
                    if (lumberjack.getInventory().getItem(slot).isEmpty()) {
                        lumberjack.getInventory().setItem(slot, new ItemStack(Items.STICK, 64));
                    }
                }
                filled[0] = true;
            }
            boolean visiting = isRunning(work);
            leftPartway[0] |= visiting && helper.getBlockState(work.treeTop()).is(Blocks.OAK_LOG);
            helper.assertFalse(leftPartway[0], "the bank visit started with the tree unfinished");
            helper.assertTrue(visiting, "the visit has not started after the tree");
        });
    }


    /** Component test: a stand-in task reports the furnace stage the bank goal reads. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_stage_visit")
    public static void aBankVisitDoesNotStartDuringAFurnaceStage(GameTestHelper helper) {
        LumberjackAtWork work = lumberjackBesideATallTree(helper);
        Villager lumberjack = work.lumberjack();
        lumberjack.setNoAi(true);
        helper.getLevel().setDayTime(8_000L);
        lumberjack.getInventory().addItem(new ItemStack(Items.STICK, 10));
        VillagerTask[] stage = {VillagerTask.LOADING_FURNACE};
        VillagerTaskSource source = worker -> stage[0];
        ActiveVillagerTasks.begin(lumberjack, source);

        helper.assertFalse(new VillagerInventoryBankGoal(lumberjack).canUse(),
                "a bank visit started on the way to load a furnace");
        stage[0] = VillagerTask.COLLECTING_CHARCOAL;
        helper.assertFalse(new VillagerInventoryBankGoal(lumberjack).canUse(),
                "a daily bank visit started on the way to collect charcoal");
        for (int slot = 0; slot < lumberjack.getInventory().getContainerSize(); slot++) {
            if (lumberjack.getInventory().getItem(slot).isEmpty()) {
                lumberjack.getInventory().setItem(slot, new ItemStack(Items.STICK, 64));
            }
        }
        helper.assertTrue(new VillagerInventoryBankGoal(lumberjack).canUse(),
                "a full lumberjack collecting charcoal could not visit the bank");
        stage[0] = VillagerTask.LOADING_FURNACE;
        helper.assertFalse(new VillagerInventoryBankGoal(lumberjack).canUse(),
                "a full lumberjack left for the bank while loading a furnace");
        ActiveVillagerTasks.end(lumberjack, source);
        helper.assertTrue(new VillagerInventoryBankGoal(lumberjack).canUse(),
                "the bank visit did not return after the furnace stage");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_worthwhile_visit")
    public static void aLumberjacksDailyVisitNeedsABatchToSell(GameTestHelper helper) {
        LumberjackAtWork work = lumberjackBesideATallTree(helper);
        Villager lumberjack = work.lumberjack();
        lumberjack.setNoAi(true);
        helper.getLevel().setDayTime(8_000L);
        lumberjack.getInventory().addItem(new ItemStack(Items.STICK, 10));

        helper.assertFalse(new VillagerInventoryBankGoal(lumberjack).canUse(),
                "a daily visit started with only a donation to hand in");
        VillagerInventoryBankGoal goal = new VillagerInventoryBankGoal(lumberjack);
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_LOG, 64));
        helper.assertTrue(goal.canUse(), "a daily visit did not start with logs to sell");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_next_batch_reserve")
    public static void onlyTheNextBatchAndOneCharcoalAreHeldBackFromADailyVisit(GameTestHelper helper) {
        LumberjackAtWork work = lumberjackBesideATallTree(helper);
        Villager lumberjack = work.lumberjack();
        lumberjack.setNoAi(true);
        helper.getLevel().setDayTime(8_000L);
        lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(16.0D);
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_LOG, 9));

        helper.assertFalse(new VillagerInventoryBankGoal(lumberjack).canUse(),
                "the logs for the next batch and its fuel were offered to the bank");
        lumberjack.getInventory().addItem(new ItemStack(Items.CHARCOAL));
        helper.assertTrue(new VillagerInventoryBankGoal(lumberjack).canUse(),
                "a log beyond the next batch did not start a visit");
        lumberjack.getInventory().removeAllItems();
        lumberjack.getInventory().addItem(new ItemStack(Items.CHARCOAL));
        helper.assertFalse(new VillagerInventoryBankGoal(lumberjack).canUse(),
                "the last charcoal was offered to the bank");
        lumberjack.getInventory().addItem(new ItemStack(Items.CHARCOAL, 32));
        helper.assertTrue(new VillagerInventoryBankGoal(lumberjack).canUse(),
                "charcoal beyond the spare did not start a visit");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_spare_charcoal", timeoutTicks = 1_800)
    public static void aLumberjackSellsItsCharcoalButOne(GameTestHelper helper) {
        LumberjackAtWork work = lumberjackBesideATallTree(helper);
        Villager lumberjack = work.lumberjack();
        for (int height = 0; height < 6; height++) {
            helper.setBlock(work.treeBase().above(height), Blocks.AIR.defaultBlockState());
        }
        helper.getLevel().setDayTime(8_000L);
        lumberjack.getInventory().addItem(new ItemStack(Items.CHARCOAL, 33));
        boolean[] soldTheSpare = {false};
        helper.onEachTick(() -> soldTheSpare[0] |=
                lumberjack.getInventory().countItem(Items.CHARCOAL) < 1);

        helper.succeedWhen(() -> {
            helper.assertFalse(soldTheSpare[0], "the lumberjack sold its last charcoal");
            helper.assertValueEqual(lumberjack.getInventory().countItem(Items.CHARCOAL), 1,
                    "charcoal held after the bank visit");
        });
    }

    private record LumberjackAtWork(Villager lumberjack, VillagerInventoryBankGoal goal,
                                    BlockPos treeBase, BlockPos treeTop) {
    }

    private static boolean isRunning(LumberjackAtWork work) {
        return work.lumberjack().goalSelector.getAvailableGoals().stream()
                .anyMatch(entry -> entry.getGoal() == work.goal() && entry.isRunning());
    }

    /** A naturally working lumberjack with a village bank and a six-log tree. */
    private static LumberjackAtWork lumberjackBesideATallTree(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(2_500L);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        setupMarketBank(helper, Items.STICK, 0, 24);
        BlockPos bankPos = helper.absolutePos(new BlockPos(1, 1, 1));
        level.setBlock(bankPos, level.getBlockState(bankPos)
                .setValue(BankBlock.BANKER_AVAILABLE, false), 3);
        for (int x = 0; x < 20; x++) {
            for (int z = 0; z <= 19; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.DIRT.defaultBlockState());
            }
        }
        BlockPos sawmill = new BlockPos(15, 1, 1);
        helper.setBlock(sawmill, ECAPBlocks.SAWMILL.get().defaultBlockState());
        BlockPos treeBase = new BlockPos(15, 1, 18);
        for (int height = 0; height < 6; height++) {
            helper.setBlock(treeBase.above(height), Blocks.OAK_LOG.defaultBlockState());
        }
        BlockPos top = treeBase.above(5);
        for (BlockPos leaf : new BlockPos[]{top.above(), top.north(), top.south(), top.east(), top.west()}) {
            helper.setBlock(leaf, Blocks.OAK_LEAVES.defaultBlockState());
        }
        Villager lumberjack = helper.spawn(EntityType.VILLAGER, 15, 1, 5);
        lumberjack.setVillagerData(lumberjack.getVillagerData()
                .setProfession(ECAPVillagerProfessions.LUMBERJACK.get()));
        lumberjack.setVillagerXp(1);
        lumberjack.refreshBrain(level);
        lumberjack.goalSelector.removeAllGoals(ignored -> true);
        VillagerInventoryBankGoal goal = new VillagerInventoryBankGoal(lumberjack);
        lumberjack.goalSelector.addGoal(VillagerInventoryBankGoal.GOAL_PRIORITY, goal);
        lumberjack.getBrain().setMemory(MemoryModuleType.JOB_SITE,
                GlobalPos.of(level.dimension(), helper.absolutePos(sawmill)));
        return new LumberjackAtWork(lumberjack, goal, treeBase, top);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_real_goal", timeoutTicks = 3_000)
    public static void lumberjackGoalSelectorDeliversFromSawmillBeforeStartingMoreWork(GameTestHelper helper) {
        Map<PerformanceTimingCounters.Operation, PerformanceTimingCounters.Snapshot> before =
                PerformanceTimingCounters.snapshot();
        PerformanceTimingCounters.EventCountingScope eventScope =
                PerformanceTimingCounters.beginEventCountingScope();
        boolean[] restored = {false};
        Runnable restoreCounters = () -> {
            if (!restored[0]) {
                restored[0] = true;
                eventScope.close();
            }
        };
        boolean[] finished = {false};
        helper.runAfterDelay(2_990, () -> {
            restoreCounters.run();
            if (!finished[0]) {
                helper.fail("lumberjack did not finish its scheduled bank journey before timeout");
            }
        });
        ServerLevel level = helper.getLevel();
        // Leave the staggered daily window ahead of the work-cycle callback so
        // the sticks produced during the cycle are present when this villager
        // performs its one daily bank check.
        level.setDayTime(2_500L);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        setupMarketBank(helper, Items.STICK, 0, 24);
        BlockPos deliveryBankPos = helper.absolutePos(new BlockPos(1, 1, 1));
        level.setBlock(deliveryBankPos, level.getBlockState(deliveryBankPos)
                .setValue(BankBlock.BANKER_AVAILABLE, false), 3);
        EmeraldChestBlockEntity chest = (EmeraldChestBlockEntity) level.getBlockEntity(
                helper.absolutePos(new BlockPos(1, 1, 2)));
        if (chest == null) {
            helper.fail("lumberjack scheduler chest was not created");
            return;
        }

        BlockPos sawmillPos = helper.absolutePos(new BlockPos(15, 1, 1));
            for (int x = 0; x < 20; x++) {
            for (int z = 0; z <= 19; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.DIRT.defaultBlockState());
            }
        }
        helper.setBlock(new BlockPos(15, 1, 1), ECAPBlocks.SAWMILL.get().defaultBlockState());
        // Keep the test tree outside the sawmill's protected job-site radius;
        // the real work loop must preserve player-built structures around it.
        BlockPos treeBase = new BlockPos(15, 1, 18);
        helper.setBlock(treeBase.below(), Blocks.DIRT.defaultBlockState());
        helper.setBlock(treeBase, Blocks.OAK_LOG.defaultBlockState());
        helper.setBlock(treeBase.above(), Blocks.OAK_LOG.defaultBlockState());
        helper.setBlock(treeBase.above(2), Blocks.OAK_LOG.defaultBlockState());
        helper.setBlock(treeBase.above(3), Blocks.OAK_LEAVES.defaultBlockState());
        helper.setBlock(treeBase.above(2).north(), Blocks.OAK_LEAVES.defaultBlockState());
        helper.setBlock(treeBase.above(2).south(), Blocks.OAK_LEAVES.defaultBlockState());
        helper.setBlock(treeBase.above(2).east(), Blocks.OAK_LEAVES.defaultBlockState());
        helper.setBlock(treeBase.above(2).west(), Blocks.OAK_LEAVES.defaultBlockState());
        Villager lumberjack = helper.spawn(EntityType.VILLAGER, 15, 1, 5);
        lumberjack.setVillagerData(lumberjack.getVillagerData()
                .setProfession(ECAPVillagerProfessions.LUMBERJACK.get()));
        lumberjack.setOnGround(true);
        lumberjack.refreshBrain(level);
        lumberjack.goalSelector.removeAllGoals(ignored -> true);
        lumberjack.goalSelector.addGoal(VillagerInventoryBankGoal.GOAL_PRIORITY,
                new VillagerInventoryBankGoal(lumberjack));
        lumberjack.getBrain().setMemory(MemoryModuleType.JOB_SITE,
                GlobalPos.of(level.dimension(), sawmillPos));

        var deliveryEntry = lumberjack.goalSelector.getAvailableGoals().stream()
                .filter(entry -> entry.getGoal() instanceof VillagerInventoryBankGoal)
                .findFirst().orElse(null);
        helper.assertTrue(deliveryEntry != null, "lumberjack did not receive the bank delivery goal");
        if (deliveryEntry != null) {
            helper.assertValueEqual(deliveryEntry.getPriority(), VillagerInventoryBankGoal.GOAL_PRIORITY,
                    "lumberjack delivery goal was registered at the wrong priority");
        }
        // Profession work is the Brain's lumberjack behavior; it needs no goal.
        double startZ = lumberjack.getZ();

        boolean[] bankRequestPublished = {false};
        boolean[] bankGoalRan = {false};
        helper.runAfterDelay(100, () -> {
            boolean workRunning = lumberjack.getZ() - startZ >= 3.0D
                    || !helper.getBlockState(treeBase).is(Blocks.OAK_LOG);
            helper.assertTrue(workRunning,
                    "lumberjack work did not start before the delivery became pending: "
                            + "time=" + level.getGameTime() + ", pos=" + lumberjack.position()
                            + ", profession=" + lumberjack.getVillagerData().getProfession());
            // Advance to the same daytime window on the next day so the real
            // selector gets a fresh scheduled bank check after production.
            level.setDayTime(32_000L);
            lumberjack.getInventory().setItem(0, new ItemStack(Items.STICK, 10));
            lumberjack.getInventory().setItem(1, new ItemStack(Items.OAK_LOG, 64));
        });

        helper.succeedWhen(() -> {
            bankGoalRan[0] |= deliveryEntry != null && deliveryEntry.isRunning();
            var latestRequest = com.orangevillager61.emeraldcapitalism.entity.ai
                    .MovementRequestManager.lastPublishedHandle(lumberjack);
            bankRequestPublished[0] |= latestRequest != null
                    && latestRequest.owner().equals("emeraldcapitalism:inventory_bank_visit");
            if (countItem(lumberjack, Items.STICK) != 0
                    || countItem(chest, Items.STICK) != 10) {
                return;
            }
            Map<PerformanceTimingCounters.Operation, PerformanceTimingCounters.Snapshot> after =
                    PerformanceTimingCounters.snapshot();
            long arrivals = counterDelta(after, before,
                    PerformanceTimingCounters.Operation.MOVEMENT_ARRIVAL);
            long pathAttempts = counterDelta(after, before,
                    PerformanceTimingCounters.Operation.MOVEMENT_PATH_PLAN_ATTEMPT);
            if (!bankGoalRan[0] || !bankRequestPublished[0] || arrivals < 1L || pathAttempts < 1L) {
                restoreCounters.run();
                helper.fail("real lumberjack delivery did not complete its scheduled bank route: running="
                        + (deliveryEntry != null && deliveryEntry.isRunning()) + ", goalRan="
                        + bankGoalRan[0] + ", requestPublished=" + bankRequestPublished[0]
                        + ", latest=" + latestRequest + ", active="
                        + com.orangevillager61.emeraldcapitalism.entity.ai.MovementRequestManager
                        .activeHandle(lumberjack) + ", arrivals=" + arrivals
                        + ", pathAttempts=" + pathAttempts + ", pos=" + lumberjack.position());
                return;
            }
            finished[0] = true;
            restoreCounters.run();
            helper.succeed();
        });
    }

    private static long counterDelta(
            Map<PerformanceTimingCounters.Operation, PerformanceTimingCounters.Snapshot> after,
            Map<PerformanceTimingCounters.Operation, PerformanceTimingCounters.Snapshot> before,
            PerformanceTimingCounters.Operation operation) {
        return after.get(operation).calls() - before.get(operation).calls();
    }

    @GameTest(template = "empty_20x3x20")
    public static void playerCanDonateMarketItemsForBankOpinion(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BankBlockEntity bank = setupMarketBank(helper, Items.EMERALD_ORE, 0);
        ServerPlayer player = new ServerPlayer(
                level.getServer(), level,
                new GameProfile(UUID.randomUUID(), "ecap-donation-test"),
                ClientInformation.createDefault());
        player.getInventory().setItem(0, new ItemStack(Items.EMERALD_ORE));

        MarketItem marketItem = MarketRegistry.get("emerald_ore").orElse(null);
        if (marketItem == null) {
            helper.fail("emerald ore market definition was not loaded");
            return;
        }
        MarketTradeService.Result result = MarketTradeService.execute(
                player, bank, marketItem, 1, TradeSide.SELL, true);

        helper.assertTrue(result.success(), "fixed-price market donation was rejected: " + result.message());
        helper.assertValueEqual(countPlayerItem(player, Items.EMERALD_ORE), 0,
                "donated item remained in the player's inventory");
        helper.assertValueEqual(bank.getMarketStock(level, Items.EMERALD_ORE), 1,
                "donated item was not stored in the bank");
        helper.assertValueEqual(countPlayerItem(player, Items.EMERALD), 0,
                "donation paid tangible emeralds");
        helper.assertValueEqual(BankReputationData.get(level).getReputation(player.getUUID()), 4,
                "donation did not grant one bank-opinion point per emerald payout");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void mapSaleUsesBankOpinionInsteadOfVillageOpinion(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BankBlockEntity bank = setupMarketBank(helper, ECAPItems.ABANDONED_VAULT_MAP.get(), 1);
        ServerPlayer player = new ServerPlayer(
                level.getServer(), level,
                new GameProfile(UUID.randomUUID(), "ecap-map-sale-test"),
                ClientInformation.createDefault());
        player.getInventory().setItem(0, new ItemStack(Items.EMERALD, 128));

        MarketItem marketItem = MarketRegistry.get("emeraldcapitalism:abandoned_vault_map").orElse(null);
        if (marketItem == null) {
            helper.fail("abandoned vault map market definition was not loaded");
            return;
        }

        MarketTradeService.Result denied = MarketTradeService.execute(
                player, bank, marketItem, 1, TradeSide.BUY);
        helper.assertTrue(!denied.success() && denied.message().contains("bank opinion"),
                "map sale did not reject low bank opinion: " + denied.message());

        BankReputationData.get(level).adjustReputation(
                player.getUUID(), MarketTradeService.MAP_SALE_BANK_OPINION_THRESHOLD);
        MarketTradeService.Result approved = MarketTradeService.execute(
                player, bank, marketItem, 1, TradeSide.BUY);
        helper.assertTrue(approved.success(),
                "map sale remained blocked despite sufficient bank opinion: " + approved.message());
        helper.assertValueEqual(countPlayerItem(player, ECAPItems.ABANDONED_VAULT_MAP.get()), 1,
                "approved map sale did not give the player the map");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void emeraldProcessorTurnsEmeraldChestIntoEightEmeralds(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos processorPos = helper.absolutePos(new BlockPos(1, 1, 1));
        helper.setBlock(new BlockPos(1, 1, 1), ECAPBlocks.EMERALD_ORE_PROCESSOR.get().defaultBlockState());

        if (!(level.getBlockEntity(processorPos) instanceof EmeraldOreProcessorBlockEntity processor)) {
            helper.fail("emerald processor block entity was not created");
            return;
        }
        processor.setItem(EmeraldOreProcessorBlockEntity.SLOT_INPUT,
                new ItemStack(ECAPItems.EMERALD_CHEST.get()));
        processor.setItem(EmeraldOreProcessorBlockEntity.SLOT_FUEL, new ItemStack(Items.COAL));

        for (int tick = 0; tick < EmeraldOreProcessorBlockEntity.SMELT_DURATION; tick++) {
            EmeraldOreProcessorBlockEntity.serverTick(
                    level, processorPos, level.getBlockState(processorPos), processor);
        }

        helper.assertValueEqual(processor.getItem(EmeraldOreProcessorBlockEntity.SLOT_OUTPUT).getCount(),
                EmeraldOreProcessorBlockEntity.EMERALDS_PER_CHEST,
                "emerald processor did not convert one emerald chest into eight emeralds");
        helper.assertTrue(processor.getItem(EmeraldOreProcessorBlockEntity.SLOT_INPUT).isEmpty(),
                "emerald chest remained in the processor after conversion");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void bankFeedsSurplusEmeraldChestsToProcessor(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos bankPos = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos storagePos = helper.absolutePos(new BlockPos(1, 1, 2));
        BlockPos processorPos = helper.absolutePos(new BlockPos(1, 1, 0));
        helper.setBlock(new BlockPos(1, 1, 1), ECAPBlocks.BANK.get().defaultBlockState());
        helper.setBlock(new BlockPos(1, 1, 2), ECAPBlocks.EMERALD_CHEST.get().defaultBlockState());
        helper.setBlock(new BlockPos(1, 1, 0), ECAPBlocks.EMERALD_ORE_PROCESSOR.get().defaultBlockState());

        BankBlockEntity bank = bankAt(helper, bankPos);
        EmeraldChestBlockEntity storage = (EmeraldChestBlockEntity) level.getBlockEntity(storagePos);
        BlockEntity blockEntity = level.getBlockEntity(processorPos);
        if (bank == null || storage == null
                || !(blockEntity instanceof EmeraldOreProcessorBlockEntity processor)) {
            helper.fail("bank, storage chest, or emerald processor was not created");
            return;
        }
        storage.setItem(0, new ItemStack(ECAPItems.EMERALD_CHEST.get(), 2));
        processor.setItem(EmeraldOreProcessorBlockEntity.SLOT_FUEL, new ItemStack(Items.COAL, 2));
        BankBlockEntity.serverTick(level, bankPos, level.getBlockState(bankPos), bank);

        helper.assertValueEqual(bank.getSurplusEmeraldChestCount(level), 2,
                "bank did not identify stored emerald chests as surplus");
        ItemStack surplus = bank.withdrawSurplusEmeraldChests(level, processor.getMaxStackSize());
        processor.setItem(EmeraldOreProcessorBlockEntity.SLOT_INPUT, surplus);
        bank.markInventoryChanged(level);
        helper.assertValueEqual(surplus.getCount(), 2,
                "bank did not transfer its surplus emerald chests to the processor");

        for (int tick = 0; tick < EmeraldOreProcessorBlockEntity.SMELT_DURATION * 2; tick++) {
            EmeraldOreProcessorBlockEntity.serverTick(
                    level, processorPos, level.getBlockState(processorPos), processor);
        }

        helper.assertValueEqual(processor.getItem(EmeraldOreProcessorBlockEntity.SLOT_OUTPUT).getCount(), 16,
                "processor did not smelt both surplus emerald chests into emeralds");
        helper.assertTrue(processor.getItem(EmeraldOreProcessorBlockEntity.SLOT_INPUT).isEmpty(),
                "surplus emerald chests remained in the processor");
        helper.assertValueEqual(bank.getSurplusEmeraldChestCount(level), 0,
                "bank still reported smelted emerald chests as surplus");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void bankBuysEmeraldChestsForSixAndSellsThemForNine(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BankBlockEntity bank = setupMarketBank(helper, ECAPItems.EMERALD_CHEST.get(), 1);
        EmeraldChestBlockEntity chest = (EmeraldChestBlockEntity) level.getBlockEntity(
                helper.absolutePos(new BlockPos(1, 1, 2)));
        if (chest == null) {
            helper.fail("emerald chest storage block entity was not created");
            return;
        }
        chest.setItem(1, new ItemStack(Items.EMERALD, 9));

        ServerPlayer player = new ServerPlayer(
                level.getServer(), level,
                new GameProfile(UUID.randomUUID(), "ecap-emerald-chest-market-test"),
                ClientInformation.createDefault());
        player.getInventory().setItem(0, new ItemStack(Items.EMERALD, 9));
        MarketItem marketItem = MarketRegistry.get("emeraldcapitalism:emerald_chest").orElse(null);
        if (marketItem == null) {
            helper.fail("emerald chest market definition was not loaded");
            return;
        }

        MarketTradeService.Result sale = MarketTradeService.execute(
                player, bank, marketItem, 1, TradeSide.BUY);
        helper.assertTrue(sale.success(), "bank could not sell an emerald chest for nine emeralds: "
                + sale.message());
        helper.assertValueEqual(countPlayerItem(player, ECAPItems.EMERALD_CHEST.get()), 1,
                "bank sale did not give the player an emerald chest");

        MarketTradeService.Result purchase = MarketTradeService.execute(
                player, bank, marketItem, 1, TradeSide.SELL);
        helper.assertTrue(purchase.success(), "bank could not buy an emerald chest for six emeralds: "
                + purchase.message());
        helper.assertValueEqual(countPlayerItem(player, Items.EMERALD), 6,
                "bank purchase did not pay six emeralds");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void bankRepairsMissingTrackedChestsThroughSmithAndBankerWork(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos bankPos = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos storagePos = helper.absolutePos(new BlockPos(1, 1, 2));
        BlockPos missingPos = helper.absolutePos(new BlockPos(1, 1, 0));
        helper.setBlock(new BlockPos(1, 1, 1), ECAPBlocks.BANK.get().defaultBlockState());
        helper.setBlock(new BlockPos(1, 1, 2), ECAPBlocks.EMERALD_CHEST.get().defaultBlockState());
        helper.setBlock(new BlockPos(1, 1, 0), ECAPBlocks.EMERALD_CHEST.get().defaultBlockState());

        BankBlockEntity bank = bankAt(helper, bankPos);
        EmeraldChestBlockEntity storage = (EmeraldChestBlockEntity) level.getBlockEntity(storagePos);
        if (bank == null || storage == null) {
            helper.fail("bank or storage emerald chest block entity was not created");
            return;
        }
        storage.setItem(0, new ItemStack(Items.CHEST, 2));
        storage.setItem(1, new ItemStack(Items.EMERALD, 16));
        BankBlockEntity.serverTick(level, bankPos, level.getBlockState(bankPos), bank);
        level.setBlock(missingPos, Blocks.AIR.defaultBlockState(), 3);
        BankBlockEntity.markChestCachesDirtyNear(level, missingPos);
        BankBlockEntity.serverTick(level, bankPos, level.getBlockState(bankPos), bank);

        helper.assertValueEqual(bank.getTrackedChestPositions().size(), 2,
                "bank did not retain the missing chest location");
        helper.assertValueEqual(bank.getMissingChestCount(level), 1,
                "bank did not identify the missing tracked chest");
        helper.assertValueEqual(bank.craftMissingEmeraldChests(level), 1,
                "emeraldsmith repair path did not craft one missing emerald chest");
        helper.assertValueEqual(bank.getPreparedEmeraldChestCount(), 1,
                "crafted repair chest was not held for the banker");
        helper.assertTrue(bank.replaceMissingEmeraldChest(level),
                "banker repair path did not replace the missing chest");
        helper.assertValueEqual(bank.getMissingChestCount(level), 0,
                "replaced chest remained marked missing");
        helper.assertValueEqual(bank.getPreparedEmeraldChestCount(), 0,
                "banker did not consume the prepared repair chest");
        helper.assertTrue(level.getBlockState(missingPos).is(ECAPBlocks.EMERALD_CHEST.get()),
                "banker did not place an emerald chest at the tracked location");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void villagerBreadSaleRefillsBankBelowOneVillageDay(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        BankBlockEntity bank = setupBreadBank(helper, 2);
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        villager.getInventory().setItem(0, new ItemStack(Items.BREAD, 38));
        BankAccountData.get(level).openAccount(villager.getUUID());

        VillagerInventoryBankGoal goal = new VillagerInventoryBankGoal(villager);
        helper.assertTrue(goal.canUse(), "bank below its reserve rejected an incoming bread sale");
        goal.start();
        helper.assertTrue(goal.canContinueToUse(), "bread refill goal did not reach its active state");
        goal.tick();
        goal.stop();

        helper.assertValueEqual(countItem(villager, Items.BREAD), 30,
                "villager did not sell excess bread to the low-stock bank");
        helper.assertValueEqual(bank.getMarketStock(level, Items.BREAD), 10,
                "low-stock bank did not accept the villager's bread sale");
        helper.assertTrue(BankAccountData.get(level).getBalance(villager.getUUID()) > 0,
                "bread sale to the low-stock bank did not credit the villager account");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void villagerDailyBankDeliverySellsAllPumpkins(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        BankBlockEntity bank = setupMarketBank(helper, Items.PUMPKIN, 0);
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        villager.getInventory().setItem(0, new ItemStack(Items.PUMPKIN, 2));
        BankAccountData.get(level).openAccount(villager.getUUID());

        VillagerInventoryBankGoal goal = new VillagerInventoryBankGoal(villager);
        helper.assertTrue(goal.canUse(), "villager did not select the daytime pumpkin sale task");
        goal.start();
        helper.assertTrue(goal.canContinueToUse(), "daytime sale goal did not reach its active state");
        goal.tick();
        goal.stop();

        helper.assertValueEqual(countItem(villager, Items.PUMPKIN), 0,
                "daytime sale did not sell all pumpkins held by the villager");
        helper.assertValueEqual(bank.getMarketStock(level, Items.PUMPKIN), 2,
                "daytime pumpkin sale did not add all pumpkins to the bank");
        helper.assertTrue(BankAccountData.get(level).getBalance(villager.getUUID()) > 0,
                "daytime pumpkin sale did not credit the villager account");
        helper.assertTrue(!goal.canUse(), "daytime sale task ran more than once during the same day");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void dailyBankDeliveryCheckDoesNotRepeatAfterEmptyCheck(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(8_000L);
        setupMarketBank(helper, Items.PUMPKIN, 0);
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        BankAccountData.get(level).openAccount(villager.getUUID());

        VillagerInventoryBankGoal goal = new VillagerInventoryBankGoal(villager);
        helper.assertTrue(!goal.canUse(), "empty daytime sale check unexpectedly started a sale");
        villager.getInventory().setItem(0, new ItemStack(Items.PUMPKIN));
        helper.assertTrue(!goal.canUse(), "daytime sale check repeated after finding no items");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_bank_daily_delivery_time")
    public static void generatedVillagerInitialEmeraldsGoStraightToBank(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BankBlockEntity bank = setupMarketBank(helper, Items.BREAD, 0);
        EmeraldChestBlockEntity chest = (EmeraldChestBlockEntity) level.getBlockEntity(
                helper.absolutePos(new BlockPos(1, 1, 2)));
        if (chest == null) {
            helper.fail("initial-deposit bank chest was not created");
            return;
        }

        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        VillagerSpawnEvents.addStructureSpawnSupplies(villager);
        int initialEmeralds = VillagerSpawnEvents.getPendingInitialEmeralds(villager);
        bank.depositInitialEmeralds(level, villager, initialEmeralds);
        VillagerSpawnEvents.clearPendingInitialEmeralds(villager);

        helper.assertValueEqual(countItem(villager, Items.EMERALD), 0,
                "generated villager kept its initial emeralds");
        helper.assertTrue(initialEmeralds >= 32 && initialEmeralds <= 96,
                "generated villager did not receive the expected initial emerald range");
        helper.assertValueEqual(BankAccountData.get(level).getBalance(villager.getUUID()), initialEmeralds,
                "generated villager initial emeralds were not credited to its account");
        helper.assertValueEqual(countItem(chest, Items.EMERALD), initialEmeralds,
                "bank did not receive generated villager initial emeralds");

        // Artificially invoke the daily check after the full stagger range so
        // this direct goal test does not depend on the villager UUID's slot.
        level.setDayTime(8_000L);
        villager.getInventory().addItem(new ItemStack(Items.EMERALD, 20));
        helper.runAfterDelay(1, () -> {
            VillagerInventoryBankGoal dailyGoal = new VillagerInventoryBankGoal(villager);
            helper.assertTrue(dailyGoal.canUse(),
                    "unified daily delivery did not detect post-spawn emeralds: time="
                            + level.getDayTime() + ", gameTime=" + level.getGameTime()
                            + ", baby=" + villager.isBaby() + ", sleeping=" + villager.isSleeping()
                            + ", trading=" + villager.isTrading() + ", breedTarget="
                            + villager.getBrain().hasMemoryValue(MemoryModuleType.BREED_TARGET)
                            + ", yield=" + VillagerBreedingSessions.shouldYieldCustomWork(villager)
                            + ", bank=" + (BankEmployeeLookup.findVillageBank(level, villager) == bank)
                            + ", capacity=" + bank.getEmeraldStorageCapacity(level));
            dailyGoal.start();
            dailyGoal.tick();
            dailyGoal.stop();
            helper.assertValueEqual(BankAccountData.get(level).getBalance(villager.getUUID()),
                    initialEmeralds + 20,
                    "unified daily delivery did not credit post-spawn emeralds");
            helper.assertValueEqual(countItem(chest, Items.EMERALD), initialEmeralds + 20,
                    "unified daily delivery did not store post-spawn emeralds");
            helper.succeed();
        });
    }

    @GameTest(template = "empty_20x3x20")
    public static void fullVillagerInventorySellsPricedItemsAndDonatesUnpricedItems(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(500L);
        setupMarketBank(helper, Items.EMERALD_ORE, 0);
        EmeraldChestBlockEntity chest = (EmeraldChestBlockEntity) level.getBlockEntity(
                helper.absolutePos(new BlockPos(1, 1, 2)));
        if (chest == null) {
            helper.fail("bank cleanup chest was not created");
            return;
        }
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        villager.getInventory().setItem(0, new ItemStack(Items.EMERALD_ORE, 2));
        villager.getInventory().setItem(1, new ItemStack(Items.STRING, 4));
        villager.getInventory().setItem(2, new ItemStack(Items.BONE, 3));
        for (int slot = 3; slot < villager.getInventory().getContainerSize(); slot++) {
            villager.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
        }

        VillagerInventoryBankGoal goal = new VillagerInventoryBankGoal(villager);
        helper.assertTrue(goal.canUse(), "full villager inventory did not select its bank cleanup task");
        goal.start();
        goal.tick();
        goal.stop();

        helper.assertValueEqual(countItem(villager, Items.EMERALD_ORE), 0,
                "priced emerald ore remained in the full villager inventory");
        helper.assertValueEqual(countItem(villager, Items.STRING), 0,
                "unpriced string remained in the full villager inventory");
        helper.assertValueEqual(countItem(villager, Items.BONE), 0,
                "unpriced bone remained in the full villager inventory");
        helper.assertValueEqual(BankAccountData.get(level).getBalance(villager.getUUID()), 8,
                "the emerald ore sale did not credit its fixed bank price");
        helper.assertValueEqual(countItem(chest, Items.EMERALD_ORE), 2,
                "the bank did not store the priced emerald ore");
        helper.assertValueEqual(countItem(chest, Items.STRING), 4,
                "the bank did not accept unpriced string as a donation");
        helper.assertValueEqual(countItem(chest, Items.BONE), 3,
                "the bank did not accept unpriced bone as a donation");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void fullInventoryVillagerUsesOnlyTheBankFront(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(500L);
        BlockPos bankLocalPos = new BlockPos(10, 1, 10);
        BlockPos chestLocalPos = bankLocalPos.south();
        BankBlockEntity bank = setupMarketBankAt(helper, Items.EMERALD_ORE, 0, 4, bankLocalPos);
        EmeraldChestBlockEntity chest = (EmeraldChestBlockEntity) level.getBlockEntity(
                helper.absolutePos(chestLocalPos));
        if (chest == null) {
            helper.fail("bank access-side chest was not created");
            return;
        }

        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER,
                bankLocalPos.getX() - 1, bankLocalPos.getY(), bankLocalPos.getZ());
        villager.getInventory().setItem(0, new ItemStack(Items.STRING, 4));
        for (int slot = 1; slot < villager.getInventory().getContainerSize(); slot++) {
            villager.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
        }

        VillagerInventoryBankGoal goal = new VillagerInventoryBankGoal(villager);
        helper.assertTrue(goal.canUse(), "back-side villager did not select its bank cleanup task");
        goal.start();
        goal.tick();
        helper.assertValueEqual(countItem(villager, Items.STRING), 4,
                "villager transferred inventory from the banker-only back side");

        BlockPos front = helper.absolutePos(bankLocalPos.east());
        villager.moveTo(front.getX() + 0.5D, front.getY(), front.getZ() + 0.5D,
                0.0F, 0.0F);
        goal.tick();
        goal.stop();

        helper.assertValueEqual(countItem(villager, Items.STRING), 0,
                "villager did not transfer inventory from the bank front");
        helper.assertValueEqual(countItem(chest, Items.STRING), 4,
                "front-side bank access did not store the villager's items");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void lumberjackDonatesSticksToBank(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(500L);
        setupMarketBank(helper, Items.EMERALD_ORE, 0);
        EmeraldChestBlockEntity chest = (EmeraldChestBlockEntity) level.getBlockEntity(
                helper.absolutePos(new BlockPos(1, 1, 2)));
        if (chest == null) {
            helper.fail("lumberjack donation chest was not created");
            return;
        }

        Villager lumberjack = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        lumberjack.setVillagerData(lumberjack.getVillagerData()
                .setProfession(ECAPVillagerProfessions.LUMBERJACK.get()));
        lumberjack.getInventory().setItem(0, new ItemStack(Items.STICK, 8));
        for (int slot = 1; slot < lumberjack.getInventory().getContainerSize(); slot++) {
            lumberjack.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
        }

        VillagerInventoryBankGoal goal = new VillagerInventoryBankGoal(lumberjack);
        helper.assertTrue(com.orangevillager61.emeraldcapitalism.util.VillagerPickupCompat.wants(
                        lumberjack, helper.getLevel(), new ItemStack(Items.STICK)),
                "lumberjack pickup policy rejected sticks");
        helper.assertTrue(goal.canUse(), "lumberjack with sticks did not select bank cleanup");
        goal.start();
        goal.tick();
        goal.stop();

        helper.assertValueEqual(countItem(lumberjack, Items.STICK), 0,
                "lumberjack kept sticks instead of donating them");
        helper.assertValueEqual(countItem(chest, Items.STICK), 8,
                "bank did not store donated lumberjack sticks");
        helper.assertValueEqual(BankAccountData.get(level).getBalance(lumberjack.getUUID()), 0,
                "stick donation incorrectly credited the lumberjack account");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void fullVillagerInventoryPreservesFoodAndProfessionInputs(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        setupMarketBank(helper, Items.EMERALD_ORE, 0);
        EmeraldChestBlockEntity chest = (EmeraldChestBlockEntity) level.getBlockEntity(
                helper.absolutePos(new BlockPos(1, 1, 2)));
        if (chest == null) {
            helper.fail("bank cleanup chest was not created");
            return;
        }
        level.setDayTime(500L);
        Villager farmer = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        farmer.setVillagerData(farmer.getVillagerData().setProfession(VillagerProfession.FARMER));
        farmer.getInventory().setItem(0, new ItemStack(Items.BREAD, 12));
        farmer.getInventory().setItem(1, new ItemStack(Items.WHEAT_SEEDS, 16));
        farmer.getInventory().setItem(2, new ItemStack(Items.BONE_MEAL, 8));
        farmer.getInventory().setItem(3, new ItemStack(Items.STRING, 4));
        for (int slot = 4; slot < farmer.getInventory().getContainerSize(); slot++) {
            farmer.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
        }

        VillagerInventoryBankGoal goal = new VillagerInventoryBankGoal(farmer);
        helper.assertTrue(goal.canUse(), "farmer with a full inventory did not select bank cleanup");
        goal.start();
        goal.tick();
        goal.stop();

        helper.assertValueEqual(countItem(farmer, Items.BREAD), 12,
                "full-inventory cleanup consumed the farmer's food reserve");
        helper.assertValueEqual(countItem(farmer, Items.WHEAT_SEEDS), 16,
                "full-inventory cleanup consumed the farmer's seeds");
        helper.assertValueEqual(countItem(farmer, Items.BONE_MEAL), 8,
                "full-inventory cleanup consumed the farmer's bonemeal");
        helper.assertValueEqual(countItem(farmer, Items.STRING), 0,
                "full-inventory cleanup did not remove the farmer's loose string");
        helper.assertValueEqual(countItem(chest, Items.STRING), 4,
                "farmer's unreserved string was not donated to the bank");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void linkedChestMutationsUpdateSameTickEconomicReads(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos bankPos = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos chestPos = helper.absolutePos(new BlockPos(1, 1, 2));
        helper.setBlock(new BlockPos(1, 1, 1), ECAPBlocks.BANK.get().defaultBlockState());
        helper.setBlock(new BlockPos(1, 1, 2), ECAPBlocks.EMERALD_CHEST.get().defaultBlockState());

        BankBlockEntity bank = bankAt(helper, bankPos);
        EmeraldChestBlockEntity chest = (EmeraldChestBlockEntity) level.getBlockEntity(chestPos);
        if (bank == null || chest == null) {
            helper.fail("bank or emerald chest block entity was not created");
            return;
        }

        BankBlockEntity.serverTick(level, bankPos, level.getBlockState(bankPos), bank);
        helper.assertTrue(!bank.hasUnverifiedChestCache(),
                "bank chest cache remained unverified after its initial scan");
        long refreshesBeforeMutation = bank.getInventoryTotalsRefreshCount();
        chest.setItem(0, new ItemStack(Items.EMERALD_BLOCK, 2));
        chest.setItem(1, new ItemStack(Items.PUMPKIN, 3));

        helper.assertValueEqual(bank.getTotalEmeraldCount(), 18,
                "same-tick economic read did not observe the linked chest mutation");
        helper.assertValueEqual(bank.getTotalPumpkinCount(), 3,
                "same-tick AI read did not observe the linked chest mutation");
        helper.assertValueEqual(bank.getInventoryTotalsRefreshCount(), refreshesBeforeMutation + 1,
                "same-tick linked chest reads refreshed aggregate totals more than once");
        BankBlockEntity.serverTick(level, bankPos, level.getBlockState(bankPos), bank);
        helper.assertValueEqual(bank.getTotalEmeraldCount(), 18,
                "linked chest mutation did not update bank emerald totals on the bank tick");
        helper.assertValueEqual(bank.getTotalPumpkinCount(), 3,
                "linked chest mutation did not update bank pumpkin totals on the bank tick");
        helper.assertValueEqual(bank.getInventoryTotalsRefreshCount(), refreshesBeforeMutation + 1,
                "bank ticker refreshed again after the same-tick lazy total refresh");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void durableBankStateSurvivesReloadAndCachesRebuild(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos bankPos = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos chestPos = helper.absolutePos(new BlockPos(1, 1, 2));
        BlockPos composterPos = helper.absolutePos(new BlockPos(1, 1, 0));
        BlockPos constructionPos = helper.absolutePos(new BlockPos(-1, 1, -1));
        BlockState bankState = ECAPBlocks.BANK.get().defaultBlockState();

        helper.setBlock(new BlockPos(1, 1, 1), bankState);
        helper.setBlock(new BlockPos(1, 1, 2), ECAPBlocks.EMERALD_CHEST.get().defaultBlockState());
        helper.setBlock(new BlockPos(1, 1, 0), Blocks.COMPOSTER.defaultBlockState());

        BankBlockEntity original = bankAt(helper, bankPos);
        EmeraldChestBlockEntity chest = (EmeraldChestBlockEntity) level.getBlockEntity(chestPos);
        if (original == null || chest == null) {
            return;
        }

        chest.setItem(0, new ItemStack(Items.EMERALD_BLOCK, 16));
        chest.setItem(1, new ItemStack(Items.PUMPKIN));

        VillageRegistryData registry = VillageRegistryData.get(level);
        registry.getOrCreateVillage(VILLAGE_ID, helper.absolutePos(new BlockPos(0, 1, 0)), new AABB(
                bankPos.getX() - 8, bankPos.getY() - 4, bankPos.getZ() - 8,
                bankPos.getX() + 8, bankPos.getY() + 4, bankPos.getZ() + 8));
        original.setVillageId(VILLAGE_ID);
        registry.registerBankPosition(VILLAGE_ID, bankPos);
        original.setBankName("Vault North");
        original.setGolemConstructionPos(constructionPos);
        original.registerEmeraldGolemEmployee(GOLEM_ONE);
        original.registerEmeraldGolemEmployee(GOLEM_ONE);
        original.registerEmeraldGolemEmployee(GOLEM_TWO);

        Villager employee = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        // The join-level event may have already registered this villager before
        // the explicit assertion path runs; duplicate registration is a no-op.
        original.registerSpawnedEmployee(employee);
        if (!original.isEmployee(employee.getUUID())
                || !original.registerEmployeeFromJob(level, employee, bankPos)
                || !original.registerEmployeeFromJob(level, employee, composterPos)) {
            helper.fail("bank employee/job/composter assignment could not be established");
            return;
        }
        BankAccountData.get(level).openAccount(employee.getUUID());
        BankAccountData.get(level).deposit(employee.getUUID(), 7);

        BankBlockEntity.serverTick(level, bankPos, bankState, original);
        if (!original.beginGolemConstruction(CONSTRUCTION_VILLAGER)) {
            helper.fail("test bank could not establish a transient construction reservation");
            return;
        }
        helper.assertValueEqual(original.getTotalEmeraldCount(), 144,
                "initial full scan did not count the chest's emerald reserve");

        CompoundTag saved = original.saveWithId(level.registryAccess());
        helper.assertTrue(saved.contains("village_id") && saved.contains("employee_ids"),
                "durable bank identity and employee assignments were not encoded");
        helper.assertTrue(saved.contains("composter_pos") && saved.contains("golem_construction_pos"),
                "durable bank positions were not encoded");
        helper.assertTrue(!saved.contains("cached_chests") && !saved.contains("total_emerald_count")
                        && !saved.contains("deposit_queue")
                        && !saved.contains("active_golem_construction_villager"),
                "derived caches or transient work state were persisted");

        BankBlockEntity.releaseGolemConstructionOwner(level, UUID.randomUUID());
        helper.assertTrue(CONSTRUCTION_VILLAGER.equals(original.getActiveGolemConstructionVillager()),
                "another villager's cleanup released this construction slot");
        BankBlockEntity.releaseGolemConstructionOwner(level, CONSTRUCTION_VILLAGER);
        helper.assertTrue(original.getActiveGolemConstructionVillager() == null,
                "owner cleanup did not release the construction slot");

        BlockEntity loadedEntity = BlockEntity.loadStatic(bankPos, bankState, saved, level.registryAccess());
        if (!(loadedEntity instanceof BankBlockEntity restored)) {
            helper.fail("real block-entity save/reload did not recreate the bank");
            return;
        }
        restored.setLevel(level);
        restored.onLoad();

        helper.assertTrue(VILLAGE_ID.equals(restored.getVillageId()),
                "village identity did not survive bank save/reload");
        helper.assertTrue("Vault North".equals(restored.getBankName()),
                "bank name did not survive bank save/reload");
        helper.assertTrue(restored.getEmployeeIds().contains(employee.getUUID())
                        && restored.getEmployeeCount() == 1,
                "employee assignment did not survive bank save/reload");
        helper.assertTrue(restored.getEmeraldGolemEmployeeIds().equals(java.util.List.of(GOLEM_ONE, GOLEM_TWO)),
                "golem assignments did not preserve insertion order and duplicate behavior");
        helper.assertTrue(composterPos.equals(restored.getComposterPos())
                        && constructionPos.equals(restored.getGolemConstructionPos()),
                "durable bank positions did not survive bank save/reload");
        helper.assertTrue(restored.getCachedChestPositions().isEmpty()
                        && restored.getClosestEmeraldProcessorPos() == null,
                "derived caches were not reset before the next normal scan");
        helper.assertTrue(restored.hasUnverifiedChestCache(),
                "reloaded bank was allowed to trust totals before its first chest scan");
        helper.assertTrue(restored.getActiveGolemConstructionVillager() == null,
                "transient construction reservation survived reload");
        helper.assertTrue(bankPos.equals(registry.getBankPos(VILLAGE_ID)),
                "reloaded bank did not restore the village registry lookup");
        helper.assertTrue(BankAccountData.get(level).hasAccount(employee.getUUID())
                        && BankAccountData.get(level).getBalance(employee.getUUID()) == 7,
                "bank-linked account interaction changed during block-entity reload");

        BankBlockEntity.serverTick(level, bankPos, bankState, restored);
        helper.assertValueEqual(restored.getChestCount(), 1,
                "next normal bank scan did not rebuild the chest-position cache");
        helper.assertValueEqual(restored.getTotalEmeraldCount(), 144,
                "next normal bank scan did not rebuild the resource-count cache");
        helper.assertValueEqual(restored.getTotalPumpkinCount(), 1,
                "next normal bank scan did not rebuild the pumpkin-count cache");
        helper.assertTrue(restored.beginGolemConstruction(CONSTRUCTION_VILLAGER),
                "a fresh construction reservation could not be queued after reload");
        helper.succeed();
    }

    @GameTest(template = "empty_3x3x3")
    public static void malformedBankStateFailsLoudly(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos bankPos = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos chestPos = helper.absolutePos(new BlockPos(1, 1, 2));
        BlockState bankState = ECAPBlocks.BANK.get().defaultBlockState();
        helper.setBlock(new BlockPos(1, 1, 1), bankState);
        helper.setBlock(new BlockPos(1, 1, 2), ECAPBlocks.EMERALD_CHEST.get().defaultBlockState());
        BankBlockEntity original = bankAt(helper, bankPos);
        if (original == null) {
            return;
        }

        UUID villageId = UUID.randomUUID();
        UUID controllerId = UUID.randomUUID();
        UUID takeoverKiller = UUID.randomUUID();
        original.setVillageId(villageId);
        original.setController(controllerId);
        original.setBankName("Populated Recovery Bank");
        BankMenuOpenData.ControlSettings settings = new BankMenuOpenData.ControlSettings(
                true, 2, 3, 17, false, false, false, true, true);
        original.setControlSettings(settings);
        Villager employee = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        UUID employeeId = employee.getUUID();
        original.registerSpawnedEmployee(employee);
        original.recordLastEmployeeDirectKiller(employeeId, takeoverKiller, 12_345L);
        original.registerEmployeeFromJob(level, employee, chestPos);
        BankBlockEntity.serverTick(level, bankPos, level.getBlockState(bankPos), original);
        CompoundTag valid = original.saveWithId(level.registryAccess());
        helper.assertTrue(valid.contains("tracked_chest_positions"),
                "populated bank fixture did not persist tracked chest positions");

        CompoundTag wrongType = valid.copy();
        wrongType.putString("employee_ids", "not-an-uuid-list");
        assertMalformedBankStateRejected(helper, bankPos, bankState, wrongType, level);

        CompoundTag oversized = valid.copy();
        ListTag employeeIds = (ListTag) valid.get("employee_ids");
        ListTag tooManyEmployees = new ListTag();
        for (int index = 0; index < BankBlockEntity.MAX_EMPLOYEES + 1; index++) {
            tooManyEmployees.add(employeeIds.get(0).copy());
        }
        oversized.put("employee_ids", tooManyEmployees);
        assertMalformedBankStateRejected(helper, bankPos, bankState, oversized, level);
        helper.succeed();
    }

    private static void assertMalformedBankStateRejected(GameTestHelper helper, BlockPos bankPos,
                                                         BlockState bankState, CompoundTag malformed,
                                                         ServerLevel level) {
        RuntimeException failure = null;
        try {
            BlockEntity.loadStatic(bankPos, bankState, malformed, level.registryAccess());
        } catch (RuntimeException ex) {
            failure = ex;
        }
        helper.assertTrue(failure != null,
                "malformed bank state was silently accepted");
        if (failure != null) {
            String message = failure.getMessage();
            helper.assertTrue(message != null
                            && message.contains("BankBlockEntity at " + bankPos),
                    "malformed bank failure did not identify the affected bank: " + message);
            helper.assertTrue(message.contains("Not a list") || message.contains("List is too long"),
                    "malformed bank failure did not include the codec error: " + message);
        }
    }

    private static BankBlockEntity setupBreadBank(GameTestHelper helper, int bread) {
        return setupMarketBank(helper, Items.BREAD, bread);
    }

    private static void fillFloor(GameTestHelper helper, int width, int depth) {
        for (int x = 0; x < width; x++) {
            for (int z = 0; z < depth; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE.defaultBlockState());
            }
        }
    }

    private static BankBlockEntity setupMarketBank(GameTestHelper helper, Item item, int amount) {
        return setupMarketBank(helper, item, amount, 4);
    }

    private static BankBlockEntity setupMarketBank(GameTestHelper helper, Item item, int amount,
                                                    int villageRadius) {
        return setupMarketBankAt(helper, item, amount, villageRadius, new BlockPos(1, 1, 1));
    }

    private static BankBlockEntity setupMarketBankAt(GameTestHelper helper, Item item, int amount,
                                                     int villageRadius, BlockPos bankLocalPos) {
        ServerLevel level = helper.getLevel();
        BlockPos chestLocalPos = bankLocalPos.south();
        BlockPos bankPos = helper.absolutePos(bankLocalPos);
        BlockPos chestPos = helper.absolutePos(chestLocalPos);
        helper.setBlock(bankLocalPos, ECAPBlocks.BANK.get().defaultBlockState()
                .setValue(BankBlock.FACING, Direction.EAST));
        helper.setBlock(chestLocalPos, ECAPBlocks.EMERALD_CHEST.get().defaultBlockState());

        BankBlockEntity bank = bankAt(helper, bankPos);
        EmeraldChestBlockEntity chest = (EmeraldChestBlockEntity) level.getBlockEntity(chestPos);
        if (bank == null || chest == null) {
            throw new IllegalStateException("bread trade bank fixture was not created");
        }

        UUID villageId = UUID.randomUUID();
        VillageRegistryData registry = VillageRegistryData.get(level);
        registry.getOrCreateVillage(villageId, bankPos, new AABB(
                bankPos.getX() - villageRadius, bankPos.getY() - 2, bankPos.getZ() - villageRadius,
                bankPos.getX() + villageRadius, bankPos.getY() + 2, bankPos.getZ() + villageRadius));
        registry.registerBankPosition(villageId, bankPos);
        bank.setVillageId(villageId);
        chest.setItem(0, new ItemStack(item, amount));
        BankBlockEntity.serverTick(level, bankPos, level.getBlockState(bankPos), bank);
        return bank;
    }

    private static int countItem(Villager villager, net.minecraft.world.item.Item item) {
        int total = 0;
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static int countItem(EmeraldChestBlockEntity chest, Item item) {
        int total = 0;
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            ItemStack stack = chest.getItem(slot);
            if (stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static int countPlayerItem(ServerPlayer player, Item item) {
        int total = 0;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    @GameTest(template = "empty_20x3x20")
    public static void bankTakeoverRequiresVacantEmployeesAndDeadVaultGolems(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos bankPos = helper.absolutePos(new BlockPos(1, 1, 1));
        helper.setBlock(new BlockPos(1, 1, 1), ECAPBlocks.BANK.get().defaultBlockState());
        BankBlockEntity bank = bankAt(helper, bankPos);

        Villager employeeOne = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 0, 1, 1);
        Villager employeeTwo = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 1, 1, 0);
        Villager employeeThree = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 2, 1, 1);
        bank.registerSpawnedEmployee(employeeOne);
        bank.registerSpawnedEmployee(employeeTwo);
        bank.registerSpawnedEmployee(employeeThree);
        helper.assertValueEqual(bank.getEmployeeCount(), 3,
                "bank did not track all three takeover-blocking employees");
        helper.assertTrue(!bank.meetsTakeoverRequirements(level),
                "bank could be claimed while employee jobs were occupied");

        bank.getEmployeeIds().forEach(bank::removeEmployee);

        EmeraldGolem emeraldGolem = com.orangevillager61.emeraldcapitalism.util.EntityCreation.create(
                ECAPEntityTypes.EMERALD_GOLEM.get(), level);
        IronGolem ironGolem = com.orangevillager61.emeraldcapitalism.util.EntityCreation.create(
                EntityType.IRON_GOLEM, level);
        if (emeraldGolem == null || ironGolem == null) {
            helper.fail("could not create both vault golem types");
            return;
        }
        emeraldGolem.setBankEmployeePos(bankPos);
        emeraldGolem.moveTo(bankPos.getX() + 2.5D, bankPos.getY(), bankPos.getZ() + 0.5D,
                0.0F, 0.0F);
        ironGolem.setCustomName(Component.literal("Vault Golem"));
        VaultGolemGoals.markAsVaultGuard(ironGolem);
        ironGolem.moveTo(bankPos.getX() + 3.5D, bankPos.getY(), bankPos.getZ() + 0.5D,
                0.0F, 0.0F);
        level.addFreshEntity(emeraldGolem);
        level.addFreshEntity(ironGolem);

        helper.assertTrue(!bank.meetsTakeoverRequirements(level),
                "bank could be claimed while vault golems were alive");
        emeraldGolem.discard();
        ironGolem.discard();
        helper.assertTrue(bank.meetsTakeoverRequirements(level),
                "bank could not be claimed after all employees and vault golems were gone");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void resourceScanIncludesNearestEmeraldProcessorInventory(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        // Centered so the bank's search box stays inside this template. Exact
        // totals would otherwise include chests from neighboring test structures.
        BlockPos bankLocalPos = new BlockPos(9, 1, 9);
        BlockPos processorLocalPos = new BlockPos(9, 1, 10);
        BlockPos bankPos = helper.absolutePos(bankLocalPos);
        BlockPos processorPos = helper.absolutePos(processorLocalPos);
        helper.setBlock(bankLocalPos, ECAPBlocks.BANK.get().defaultBlockState());
        helper.setBlock(processorLocalPos, ECAPBlocks.EMERALD_ORE_PROCESSOR.get().defaultBlockState());

        BankBlockEntity bank = bankAt(helper, bankPos);
        BlockEntity blockEntity = level.getBlockEntity(processorPos);
        if (bank == null || !(blockEntity instanceof EmeraldOreProcessorBlockEntity processor)) {
            helper.fail("bank or emerald processor block entity was not created");
            return;
        }

        // Establish the processor cache before exercising live inventory
        // mutation. This keeps the test focused on invalidation of an already
        // discovered processor rather than on block-placement ordering.
        BankBlockEntity.serverTick(level, bankPos, level.getBlockState(bankPos), bank);
        processor.setItem(EmeraldOreProcessorBlockEntity.SLOT_INPUT, new ItemStack(Items.EMERALD, 4));
        processor.setItem(EmeraldOreProcessorBlockEntity.SLOT_FUEL, new ItemStack(Items.COAL, 3));
        processor.setItem(EmeraldOreProcessorBlockEntity.SLOT_OUTPUT, new ItemStack(Items.EMERALD_BLOCK, 2));
        long refreshesBeforeSameTickRead = bank.getInventoryTotalsRefreshCount();
        helper.assertValueEqual(bank.getTotalEmeraldCount(), 22,
                "same-tick economic read did not observe processor input and output");
        helper.assertValueEqual(bank.getTotalCoalCount(), 3,
                "same-tick processor read did not observe processor fuel");
        helper.assertValueEqual(bank.getInventoryTotalsRefreshCount(), refreshesBeforeSameTickRead + 1,
                "same-tick processor reads refreshed aggregate totals more than once");
        helper.runAfterDelay(1, () -> {
            BankBlockEntity.serverTick(level, bankPos, level.getBlockState(bankPos), bank);

            helper.assertValueEqual(bank.getTotalEmeraldCount(), 22,
                    "resource scan did not include emerald input and block output from the processor");
            helper.assertValueEqual(bank.getTotalEmeraldBlockCount(), 2,
                    "resource scan did not include processor emerald blocks");
            helper.assertValueEqual(bank.getTotalCoalCount(), 3,
                    "resource scan did not include processor fuel");

            processor.setItem(EmeraldOreProcessorBlockEntity.SLOT_INPUT,
                    new ItemStack(Items.EMERALD_ORE, 2));
            processor.setItem(EmeraldOreProcessorBlockEntity.SLOT_OUTPUT,
                    new ItemStack(ECAPItems.EMERALD_GREEN_DYE.get(), 5));
            long refreshesBeforeSecondRead = bank.getInventoryTotalsRefreshCount();
            helper.assertValueEqual(bank.getTotalEmeraldOreCount(), 2,
                    "same-tick processor read did not observe replacement ore input");
            helper.assertValueEqual(bank.getTotalEmeraldGreenDyeCount(), 5,
                    "same-tick processor read did not observe replacement dye output");
            helper.assertValueEqual(bank.getInventoryTotalsRefreshCount(), refreshesBeforeSecondRead + 1,
                    "second same-tick processor read refreshed aggregate totals more than once");
            helper.runAfterDelay(1, () -> {
                BankBlockEntity.serverTick(level, bankPos, level.getBlockState(bankPos), bank);

                if (bank.getTotalEmeraldOreCount() != 2) {
                    helper.fail("resource scan did not include processor emerald ore input: bankOre="
                            + bank.getTotalEmeraldOreCount() + ", processorInput="
                            + processor.getItem(EmeraldOreProcessorBlockEntity.SLOT_INPUT)
                            + ", processorPos=" + processorPos
                            + ", cachedProcessor=" + bank.getClosestEmeraldProcessorPos()
                            + ", processorLevel=" + processor.getLevel());
                    return;
                }
                helper.assertValueEqual(bank.getTotalEmeraldGreenDyeCount(), 5,
                        "resource scan did not include processor output dye");
                helper.succeed();
            });
        });
    }

    @GameTest(template = "empty_20x3x20", timeoutTicks = 80)
    public static void processorMutationsCoalesceBankRefreshesPerServerTick(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BankBlockEntity[] banks = new BankBlockEntity[3];
        EmeraldOreProcessorBlockEntity[] processors = new EmeraldOreProcessorBlockEntity[3];
        for (int index = 0; index < banks.length; index++) {
            int x = 1 + index * 8;
            BlockPos bankPos = helper.absolutePos(new BlockPos(x, 1, 1));
            BlockPos processorPos = helper.absolutePos(new BlockPos(x + 1, 1, 1));
            helper.setBlock(new BlockPos(x, 1, 1), ECAPBlocks.BANK.get().defaultBlockState());
            helper.setBlock(new BlockPos(x, 1, 2), ECAPBlocks.EMERALD_CHEST.get().defaultBlockState());
            helper.setBlock(new BlockPos(x + 1, 1, 2), ECAPBlocks.EMERALD_CHEST.get().defaultBlockState());
            helper.setBlock(new BlockPos(x + 1, 1, 1),
                    ECAPBlocks.EMERALD_ORE_PROCESSOR.get().defaultBlockState());
            banks[index] = bankAt(helper, bankPos);
            if (!(level.getBlockEntity(processorPos) instanceof EmeraldOreProcessorBlockEntity processor)) {
                helper.fail("processor refresh stress fixture did not create its processor");
                return;
            }
            processors[index] = processor;
            if (banks[index] == null) {
                helper.fail("processor refresh stress fixture did not create its bank");
                return;
            }
        }

        for (BankBlockEntity bank : banks) {
            BankBlockEntity.serverTick(level, bank.getBlockPos(),
                    level.getBlockState(bank.getBlockPos()), bank);
        }

        long[] refreshesBefore = new long[banks.length];
        for (int index = 0; index < banks.length; index++) {
            refreshesBefore[index] = banks[index].getInventoryTotalsRefreshCount();
        }
        for (EmeraldOreProcessorBlockEntity processor : processors) {
            for (int mutation = 0; mutation < 4; mutation++) {
                processor.setItem(EmeraldOreProcessorBlockEntity.SLOT_INPUT,
                        new ItemStack(Items.EMERALD, mutation + 1));
                processor.setItem(EmeraldOreProcessorBlockEntity.SLOT_FUEL,
                        new ItemStack(Items.COAL, mutation + 1));
                processor.setItem(EmeraldOreProcessorBlockEntity.SLOT_OUTPUT,
                        new ItemStack(Items.EMERALD_BLOCK, mutation + 1));
            }
        }
        for (BankBlockEntity bank : banks) {
            BankBlockEntity.serverTick(level, bank.getBlockPos(),
                    level.getBlockState(bank.getBlockPos()), bank);
        }
        for (int index = 0; index < banks.length; index++) {
            helper.assertValueEqual(banks[index].getInventoryTotalsRefreshCount()
                            - refreshesBefore[index],
                    1L,
                    "processor slot mutations refreshed bank " + index
                            + " more than once per server tick");
        }
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void lastEmployeeKillerGetsExclusiveBankTakeoverForThirtyMinutes(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos bankPos = helper.absolutePos(new BlockPos(1, 1, 1));
        helper.setBlock(new BlockPos(1, 1, 1), ECAPBlocks.BANK.get().defaultBlockState());
        BankBlockEntity bank = bankAt(helper, bankPos);
        Villager employee = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 1, 1, 2);
        bank.getEmployeeIds().forEach(bank::removeEmployee);
        bank.registerSpawnedEmployee(employee);

        UUID killer = UUID.fromString("30000000-0000-0000-0000-000000000001");
        UUID otherPlayer = UUID.fromString("30000000-0000-0000-0000-000000000002");
        long now = level.getGameTime();
        helper.assertTrue(bank.recordLastEmployeeDirectKiller(employee.getUUID(), killer, now),
                "bank did not record the direct killer of its last employee");
        bank.removeEmployee(employee.getUUID());

        helper.assertTrue(bank.canPlayerTakeControl(level, killer),
                "last employee's killer could not claim the vacant bank");
        helper.assertTrue(!bank.canPlayerTakeControl(level, otherPlayer),
                "another player could claim the bank during the killer-exclusive window");

        bank.registerSpawnedEmployee(employee);
        bank.recordLastEmployeeDirectKiller(employee.getUUID(), killer,
                now - BankBlockEntity.DIRECT_KILL_TAKEOVER_LOCK_TICKS - 1L);
        bank.removeEmployee(employee.getUUID());
        helper.assertTrue(bank.canPlayerTakeControl(level, otherPlayer),
                "expired killer-exclusive bank takeover window did not reopen control");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void durableBankMutationsMarkChunkChanged(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos bankPos = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockState state = ECAPBlocks.BANK.get().defaultBlockState();
        helper.setBlock(new BlockPos(1, 1, 1), state);
        BankBlockEntity bank = bankAt(helper, bankPos);
        if (bank == null) {
            return;
        }

        UUID villageId = UUID.fromString("30000000-0000-0000-0000-000000000001");
        ChunkSaveCompat.markClean(level.getChunkAt(bankPos));
        bank.setVillageId(villageId);
        helper.assertTrue(level.getChunkAt(bankPos).isUnsaved(), "village link did not call setChanged");

        ChunkSaveCompat.markClean(level.getChunkAt(bankPos));
        bank.setVillageId(villageId);
        helper.assertTrue(level.getChunkAt(bankPos).isUnsaved(),
                "documented no-op village-link mutation changed its dirty behavior");

        ChunkSaveCompat.markClean(level.getChunkAt(bankPos));
        bank.setBankName("Bank");
        helper.assertTrue(level.getChunkAt(bankPos).isUnsaved(), "bank naming did not call setChanged");

        ChunkSaveCompat.markClean(level.getChunkAt(bankPos));
        bank.setGolemConstructionPos(new BlockPos(-5, -64, 7));
        helper.assertTrue(level.getChunkAt(bankPos).isUnsaved(),
                "construction-position mutation did not call setChanged");

        ChunkSaveCompat.markClean(level.getChunkAt(bankPos));
        helper.assertTrue(bank.registerEmeraldGolemEmployee(GOLEM_ONE),
                "golem employee registration unexpectedly failed");
        helper.assertTrue(level.getChunkAt(bankPos).isUnsaved(),
                "golem employee registration did not call setChanged");

        ChunkSaveCompat.markClean(level.getChunkAt(bankPos));
        helper.assertTrue(!bank.registerEmeraldGolemEmployee(GOLEM_ONE),
                "duplicate golem employee registration unexpectedly succeeded");
        helper.assertTrue(!level.getChunkAt(bankPos).isUnsaved(),
                "duplicate golem employee registration changed its documented dirty behavior");

        ChunkSaveCompat.markClean(level.getChunkAt(bankPos));
        helper.assertTrue(bank.removeEmeraldGolemEmployee(GOLEM_ONE),
                "golem employee removal unexpectedly failed");
        helper.assertTrue(level.getChunkAt(bankPos).isUnsaved(),
                "golem employee removal did not call setChanged");
        helper.succeed();
    }

    private static BankBlockEntity bankAt(GameTestHelper helper, BlockPos pos) {
        BlockEntity blockEntity = helper.getLevel().getBlockEntity(pos);
        if (blockEntity instanceof BankBlockEntity bank) {
            return bank;
        }
        helper.fail("bank block entity was not created");
        return null;
    }
}
