package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.Config;
import com.orangevillager61.emeraldcapitalism.behavior.AvoidBoatBehavior;
import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerTaskReader;
import com.orangevillager61.emeraldcapitalism.menu.VillagerStatsMenu;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerListener;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;

/** The current task reported to the villager screen. */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class VillagerTaskGameTests {

    private static final String BATCH = "ecap_villager_task";

    private VillagerTaskGameTests() {
    }

    @GameTest(template = "empty_3x3x3", batch = BATCH)
    public static void openMenuSendsTheTaskAgainWhenItChanges(GameTestHelper helper) {
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 1, 1, 1);
        villager.getBrain().setActiveActivityIfPossible(Activity.IDLE);
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        VillagerStatsMenu menu = new VillagerStatsMenu(0, player.getInventory(), villager);
        List<VillagerTask> sent = new ArrayList<>();
        menu.addSlotListener(new ContainerListener() {
            @Override
            public void slotChanged(AbstractContainerMenu changed, int slot, ItemStack stack) {
            }

            @Override
            public void dataChanged(AbstractContainerMenu changed, int slot, int value) {
                if (slot == VillagerStatsMenu.DATA_CURRENT_TASK) {
                    sent.add(VillagerTask.byNetworkId(value));
                }
            }
        });
        menu.broadcastChanges();
        helper.assertValueEqual(menu.getCurrentTask(), VillagerTask.IDLE, "task of an idle villager");

        villager.getBrain().setMemory(MemoryModuleType.INTERACTION_TARGET, villager);
        menu.broadcastChanges();
        menu.broadcastChanges();

        helper.assertValueEqual(menu.getCurrentTask(), VillagerTask.SOCIALIZING,
                "task after choosing someone to talk to");
        helper.assertValueEqual(sent, List.of(VillagerTask.IDLE, VillagerTask.SOCIALIZING),
                "task values sent by the open menu");
        helper.succeed();
    }

    @GameTest(template = "empty_3x3x3", batch = BATCH)
    public static void scheduledActivityNamesTheTaskWithoutModWork(GameTestHelper helper) {
        Villager villager = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        villager.setVillagerData(villager.getVillagerData().setProfession(VillagerProfession.LIBRARIAN));
        villager.setVillagerXp(1);
        villager.refreshBrain(helper.getLevel());
        villager.getBrain().setMemory(MemoryModuleType.JOB_SITE,
                GlobalPos.of(helper.getLevel().dimension(), helper.absolutePos(new BlockPos(1, 1, 1))));
        villager.getBrain().setActiveActivityIfPossible(Activity.WORK);
        helper.assertValueEqual(VillagerTaskReader.read(villager), VillagerTask.WORKING,
                "task of an employed villager in work hours");

        villager.getBrain().setActiveActivityIfPossible(Activity.PANIC);
        helper.assertValueEqual(VillagerTaskReader.read(villager), VillagerTask.FLEEING_DANGER,
                "task of a panicking villager");

        villager.setNoAi(true);
        helper.assertValueEqual(VillagerTaskReader.read(villager), VillagerTask.IDLE,
                "task of a villager without AI");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = BATCH)
    public static void brainBehaviorReportsItsTaskOnlyWhileRunning(GameTestHelper helper) {
        installFloor(helper);
        ServerLevel level = helper.getLevel();
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 10, 1, 10);
        spawnBoat(helper, new BlockPos(11, 1, 10));
        boolean previous = Config.enableBoatAvoidance;
        Config.enableBoatAvoidance = true;
        try {
            Behavior<Villager> behavior = new AvoidBoatBehavior();
            long now = level.getGameTime();
            helper.assertTrue(behavior.tryStart(level, villager, now), "boat avoidance did not start");
            helper.assertValueEqual(VillagerTaskReader.read(villager), VillagerTask.AVOIDING_BOAT,
                    "task while the behavior runs");
            behavior.doStop(level, villager, now + 1);
            helper.assertTrue(VillagerTaskReader.read(villager) != VillagerTask.AVOIDING_BOAT,
                    "a stopped behavior still reports its task");
        } finally {
            Config.enableBoatAvoidance = previous;
        }
        helper.succeed();
    }

    /** Natural AI: the injected goal runs by itself and the trader's task follows it. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_villager_task_trader", timeoutTicks = 200)
    public static void wanderingTraderReportsItsRunningGoal(GameTestHelper helper) {
        installFloor(helper);
        boolean previous = Config.enableBoatAvoidance;
        Config.enableBoatAvoidance = true;
        WanderingTrader trader = helper.spawn(EntityType.WANDERING_TRADER, 10, 1, 10);
        Boat boat = spawnBoat(helper, new BlockPos(11, 1, 10));
        List<VillagerTask> seen = new ArrayList<>();
        helper.onEachTick(() -> {
            if (seen.isEmpty() && VillagerTaskReader.read(trader) == VillagerTask.AVOIDING_BOAT) {
                seen.add(VillagerTask.AVOIDING_BOAT);
                Config.enableBoatAvoidance = previous;
                boat.discard();
            }
        });
        helper.succeedWhen(() -> helper.assertTrue(!seen.isEmpty(),
                "the trader never reported avoiding the boat"));
    }

    /** Natural AI: a lumberjack's behavior names the walk to a tree and the chopping. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_villager_task_lumberjack", timeoutTicks = 1_800)
    public static void lumberjackReportsEachStageOfFellingATree(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(2_500L);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        installFloor(helper);
        BlockPos sawmill = new BlockPos(15, 1, 1);
        helper.setBlock(sawmill, com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks.SAWMILL.get());
        // Outside the job-site protection radius, with a crown large enough to count as a tree.
        BlockPos base = new BlockPos(15, 1, 18);
        for (int height = 0; height < 3; height++) {
            helper.setBlock(base.above(height), Blocks.OAK_LOG);
        }
        BlockPos top = base.above(2);
        for (BlockPos leaf : List.of(top.above(), top.west(), top.east(), top.north(), top.south())) {
            helper.setBlock(leaf, Blocks.OAK_LEAVES);
        }

        Villager lumberjack = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 15, 1, 3);
        lumberjack.setVillagerData(lumberjack.getVillagerData()
                .setProfession(ECAPVillagerProfessions.LUMBERJACK.get()));
        lumberjack.setVillagerXp(1);
        lumberjack.refreshBrain(level);
        lumberjack.getBrain().setMemory(MemoryModuleType.JOB_SITE,
                GlobalPos.of(level.dimension(), helper.absolutePos(sawmill)));

        List<VillagerTask> seen = new ArrayList<>();
        helper.onEachTick(() -> {
            VillagerTask task = VillagerTaskReader.read(lumberjack);
            if (!seen.contains(task)) {
                seen.add(task);
            }
        });
        helper.succeedWhen(() -> {
            int walking = seen.indexOf(VillagerTask.WALKING_TO_TREE);
            int chopping = seen.indexOf(VillagerTask.CHOPPING_TREE);
            helper.assertTrue(walking >= 0 && chopping > walking, "tasks seen so far: " + seen);
            // A lumberjack left alive goes on to fell the trees of neighbouring tests.
            lumberjack.discard();
        });
    }

    private static void installFloor(GameTestHelper helper) {
        for (int x = 0; x < 20; x++) {
            for (int z = 0; z < 20; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.DIRT);
            }
        }
    }

    private static Boat spawnBoat(GameTestHelper helper, BlockPos position) {
//? if >=1.21.4 {
        /*return helper.spawn(EntityType.OAK_BOAT, position);
*///?} else {
        return helper.spawn(EntityType.BOAT, position);
//?}
    }
}
