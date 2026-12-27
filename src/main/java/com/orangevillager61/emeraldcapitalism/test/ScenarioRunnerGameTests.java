package com.orangevillager61.emeraldcapitalism.test;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.scenario.MixedVillageScene;
import com.orangevillager61.emeraldcapitalism.scenario.MixedVillageScene.Actor;
import com.orangevillager61.emeraldcapitalism.scenario.MixedVillageScene.Checkpoint;
import com.orangevillager61.emeraldcapitalism.scenario.Scenario;
import com.orangevillager61.emeraldcapitalism.scenario.Scenario.Status;
import com.orangevillager61.emeraldcapitalism.scenario.ScenarioCommand;
import com.orangevillager61.emeraldcapitalism.scenario.ScenarioRunner;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Natural-AI coverage for the step 1 scenario runner. The mixed-village test is the standing
 * vanilla safety check: it runs the same scene and runner as {@code /ecapscenario}, and after
 * {@code start} it only changes time, adds or removes a held hostile, and opens and closes a
 * trade the way a player does.
 */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class ScenarioRunnerGameTests {

    private static final int POLL_TICKS = 20;
    /** Lets the trade run for several observations before the player closes it. */
    private static final int TRADE_OPEN_TICKS = 100;
    /** Below the 1024-character lectern page limit, leaving room for the suffix. */
    private static final int FAILURE_MESSAGE_LIMIT = 900;

    private ScenarioRunnerGameTests() {
    }

    @GameTest(template = "empty_3x3x3")
    public static void scenarioCommandsAreRegisteredOnlyOutsideProduction(GameTestHelper helper) {
        CommandDispatcher<CommandSourceStack> production = new CommandDispatcher<>();
        helper.assertFalse(ScenarioCommand.register(production, true),
                "a production game registered scenario commands");
        helper.assertTrue(production.getRoot().getChild(ScenarioCommand.ROOT) == null,
                "a production dispatcher has /" + ScenarioCommand.ROOT);

        CommandDispatcher<CommandSourceStack> development = new CommandDispatcher<>();
        helper.assertTrue(ScenarioCommand.register(development, false),
                "a development game did not register scenario commands");
        CommandNode<CommandSourceStack> root = development.getRoot().getChild(ScenarioCommand.ROOT);
        helper.assertTrue(root != null, "a development dispatcher lacks /" + ScenarioCommand.ROOT);
        for (String child : List.of("load", "start", "action", "inspect", "result", "reset", "state_reload")) {
            helper.assertTrue(root.getChild(child) != null, "/" + ScenarioCommand.ROOT + " lacks " + child);
        }
        // This GameTest server is a development run, so the real registration path took effect.
        helper.assertTrue(helper.getLevel().getServer().getCommands().getDispatcher().getRoot()
                .getChild(ScenarioCommand.ROOT) != null, "the development server did not register the commands");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_mixed_village", timeoutTicks = 6_000)
    public static void mixedVillageKeepsVanillaWorkMeetRestPanicAndTrade(GameTestHelper helper) {
        long previousDayTime = helper.getLevel().getDayTime();
        int half = MixedVillageScene.SIZE / 2;
        BlockPos centre = helper.absolutePos(new BlockPos(half, 1, half));
        MixedVillageScene scene;
        try {
            scene = (MixedVillageScene) ScenarioRunner.load(helper.getLevel(), centre, MixedVillageScene.ID);
        } catch (ScenarioRunner.ScenarioException exception) {
            helper.fail("load failed: " + exception.getMessage());
            return;
        }
        helper.assertTrue(VillageRegistryData.get(helper.getLevel()).getVillageFor(centre) != null,
                "the scene was not registered as a mod village");
        for (Actor actor : scene.actors()) {
            Villager villager = actor.villager();
            helper.assertTrue(villager.isNoAi(), actor.role() + " was not held before start");
            // Nothing handcrafted: no route, target, or job site exists before the Brain runs.
            for (MemoryModuleType<?> memory : List.of(MemoryModuleType.WALK_TARGET, MemoryModuleType.PATH,
                    MemoryModuleType.JOB_SITE, MemoryModuleType.HOME, MemoryModuleType.MEETING_POINT)) {
                helper.assertFalse(villager.getBrain().hasMemoryValue(memory),
                        actor.role() + " started with " + memory);
            }
        }
        Runnable finish = () -> {
            try {
                ScenarioRunner.reset();
            } catch (ScenarioRunner.ScenarioException ignored) {
                // Already reset by an earlier failure path.
            }
            helper.getLevel().setDayTime(previousDayTime);
        };
        try {
            ScenarioRunner.start();
            helper.assertTrue(scene.actors().stream().noneMatch(actor -> actor.villager().isNoAi()),
                    "start did not release every actor");
            ScenarioRunner.action("work", null);
        } catch (ScenarioRunner.ScenarioException exception) {
            finish.run();
            helper.fail("start failed: " + exception.getMessage());
            return;
        }

        await(helper, scene, Checkpoint.WORK, finish, () -> {
            Villager farmer = scene.actors().get(0).villager();
            Player player = helper.makeMockPlayer(GameType.SURVIVAL);
            player.moveTo(farmer.getX() + 1.0D, farmer.getY(), farmer.getZ(), 0.0F, 0.0F);
            if (!act(helper, finish, "trade", player)) {
                return;
            }
            helper.runAfterDelay(TRADE_OPEN_TICKS, () -> {
                if (!farmer.isTrading()) {
                    String actors = String.join(" | ", scene.inspect(null));
                    finish.run();
                    failWithDetail(helper, "the farmer did not open a trade for the player", actors);
                    return;
                }
                // What closing the trading screen does: MerchantMenu.removed clears the player.
                farmer.setTradingPlayer(null);
                await(helper, scene, Checkpoint.TRADE, finish, () -> {
                    if (!act(helper, finish, "panic", null)) {
                        return;
                    }
                    await(helper, scene, Checkpoint.PANIC, finish, () -> {
                        if (!act(helper, finish, "calm", null)) {
                            return;
                        }
                        await(helper, scene, Checkpoint.CALM, finish, () -> {
                            if (!act(helper, finish, "meet", null)) {
                                return;
                            }
                            await(helper, scene, Checkpoint.MEET, finish, () -> {
                                if (!act(helper, finish, "rest", null)) {
                                    return;
                                }
                                await(helper, scene, Checkpoint.REST, finish, () -> {
                                    List<String> result;
                                    try {
                                        // Logs the RESULT line, with each phase's tick count, as run evidence.
                                        result = ScenarioRunner.result();
                                    } catch (ScenarioRunner.ScenarioException exception) {
                                        finish.run();
                                        helper.fail("result failed: " + exception.getMessage());
                                        return;
                                    }
                                    boolean passed = scene.allPassed();
                                    finish.run();
                                    if (!passed) {
                                        failWithDetail(helper, "mixed village: " + String.join(" | ", result), "");
                                        return;
                                    }
                                    helper.succeed();
                                });
                            });
                        });
                    });
                });
            });
        });
    }

    /** One action of a job scene, taken once {@code after} has passed. */
    private record Step(String after, String action) {
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_banker", timeoutTicks = 6_000)
    public static void bankerSceneTakesTheJobHoldsItAndRests(GameTestHelper helper) {
        runJobScene(helper, "banker_work", List.of(new Step("work", "panic"), new Step("panic", "calm"),
                new Step("calm", "rest")), "rest", "employed");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_small_tree", timeoutTicks = 3_000)
    public static void smallTreeSceneIsFelledKeptAndReplanted(GameTestHelper helper) {
        runJobScene(helper, "lumberjack_small_tree", List.of(), "replanted", "felled", "logs_kept");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_tall_tree", timeoutTicks = 8_000)
    public static void tallTreeSceneIsFelledKeptAndReplanted(GameTestHelper helper) {
        runJobScene(helper, "lumberjack_tall_tree", List.of(), "replanted", "felled", "logs_kept");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_tree_panic", timeoutTicks = 14_000)
    public static void interruptedTreeSceneIsStillFinished(GameTestHelper helper) {
        runJobScene(helper, "lumberjack_tall_tree", List.of(new Step("midway", "panic"),
                new Step("panic", "calm")), "replanted", "felled", "logs_kept");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_shared_furnace", timeoutTicks = 8_000)
    public static void sharedFurnaceSceneRecoversFromARemovedFurnace(GameTestHelper helper) {
        runJobScene(helper, "lumberjack_shared_furnace", List.of(new Step("claimed", "remove_furnace"),
                new Step("removed", "restore_furnace")), "recovered", "claimed");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_furnace_batches", timeoutTicks = 10_000)
    public static void sharedFurnaceSceneServesEveryLumberjack(GameTestHelper helper) {
        runJobScene(helper, "lumberjack_shared_furnace", List.of(), "all_batches", "claimed");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_farmer_crops_twice", timeoutTicks = 9_000)
    public static void farmerCropSceneRunsAgainOnTheSameSpot(GameTestHelper helper) {
        runSceneTwice(helper, "farmer_crops", "drained", "harvested", "replanted", "repaired");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_farmer_pumpkins_twice", timeoutTicks = 9_000)
    public static void farmerPumpkinSceneRunsAgainOnTheSameSpot(GameTestHelper helper) {
        runSceneTwice(helper, "farmer_pumpkins", "drained", "pumpkins", "bread", "loose");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_farmer_mixed_twice", timeoutTicks = 11_000)
    public static void farmerMixedWorkSceneRunsAgainOnTheSameSpot(GameTestHelper helper) {
        runSceneTwice(helper, "farmer_mixed_work", "drained", "harvested", "replanted", "repaired",
                "pumpkins", "bread", "loose");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_farmer_crops", timeoutTicks = 5_000)
    public static void farmerCropSceneHarvestsReplantsAndRepairs(GameTestHelper helper) {
        runJobScene(helper, "farmer_crops", List.of(), "drained", "harvested", "replanted", "repaired");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_farmer_crops_panic", timeoutTicks = 9_000)
    public static void interruptedFarmerCropSceneIsStillFinished(GameTestHelper helper) {
        runJobScene(helper, "farmer_crops", List.of(new Step("midway", "panic"), new Step("panic", "calm")),
                "drained", "harvested", "replanted", "repaired");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_farmer_pumpkins", timeoutTicks = 5_000)
    public static void farmerPumpkinSceneHarvestsAttachedPumpkinsAndBakesBread(GameTestHelper helper) {
        runJobScene(helper, "farmer_pumpkins", List.of(), "drained", "pumpkins", "bread", "loose");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_farmer_mixed", timeoutTicks = 7_000)
    public static void farmerMixedWorkSceneFinishesEveryKindOfWork(GameTestHelper helper) {
        runJobScene(helper, "farmer_mixed_work", List.of(),
                "drained", "harvested", "replanted", "repaired", "pumpkins", "bread", "loose");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_farmer_mixed_panic", timeoutTicks = 9_000)
    public static void interruptedFarmerMixedWorkSceneIsStillFinished(GameTestHelper helper) {
        runJobScene(helper, "farmer_mixed_work",
                List.of(new Step("midway", "panic"), new Step("panic", "calm")),
                "drained", "harvested", "replanted", "repaired", "pumpkins", "bread", "loose");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_wanted_items", timeoutTicks = 8_000)
    public static void wantedItemSceneLeavesPickupToVanilla(GameTestHelper helper) {
        runJobScene(helper, "wanted_items_manual", List.of(new Step("repaired", "drop_farmer"),
                new Step("farmer", "drop")), "unreachable", "near", "path", "rejected", "full", "farmer");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_route_capabilities", timeoutTicks = 20_000)
    public static void routeCapabilitySceneGetsEveryVillagerThrough(GameTestHelper helper) {
        runJobScene(helper, "route_capabilities_manual", List.of(
                new Step("ready", "door"), new Step("door", "gate"), new Step("gate_opened", "close_gate"),
                new Step("gate", "obstacle"), new Step("obstacle", "short_ladder"),
                new Step("short_ladder", "tall_ladder"), new Step("tall_ladder", "descent"),
                new Step("descent", "invalid_exit"), new Step("descent", "invalidate_exit"),
                new Step("invalid_exit", "contention")),
                "contention", "door", "gate", "obstacle", "short_ladder", "tall_ladder", "descent",
                "invalid_exit", "exit_blocked");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_begging_reachable", timeoutTicks = 4_000)
    public static void beggingSceneSharesFoodOnce(GameTestHelper helper) {
        runJobScene(helper, "begging_reachable", List.of(), "once", "tried", "transferred");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_begging_unreachable", timeoutTicks = 4_000)
    public static void beggingSceneNeverPaysAcrossTheFence(GameTestHelper helper) {
        runJobScene(helper, "begging_unreachable", List.of(), "unpaid", "tried", "settled");
    }

    /** The {@code hostile} action is taken by a player standing beside the resident. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_scenario_fear", timeoutTicks = 4_000)
    public static void fearSceneFleesEveryThreatAndSettles(GameTestHelper helper) {
        ServerPlayer player = FakePlayerFactory.get(helper.getLevel(),
                new GameProfile(UUID.randomUUID(), "ecap-scene-threat"));
        AABB area = new AABB(helper.absolutePos(BlockPos.ZERO)).expandTowards(
                MixedVillageScene.SIZE, 4.0D, MixedVillageScene.SIZE);
        Consumer<String> beforeAction = action -> {
            if (!"hostile".equals(action)) {
                return;
            }
            Villager resident = helper.getLevel().getEntitiesOfClass(Villager.class, area,
                    villager -> !villager.isNoAi()).get(0);
            player.moveTo(resident.getX() - 2.0D, resident.getY(), resident.getZ(), 0.0F, 0.0F);
            helper.getLevel().addNewPlayer(player);
        };
        Runnable removePlayer = () -> {
            if (player.isAddedToLevel()) {
                helper.getLevel().removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
            }
        };
        runJobScene(helper, "villager_fear", List.of(new Step("ready", "boat"), new Step("boat", "meet"),
                new Step("boat", "plague"), new Step("plague", "corner"), new Step("corner", "idle"),
                new Step("corner", "hostile"), new Step("hostile", "calm")), "calm", player, beforeAction,
                removePlayer, "ready", "boat", "plague", "corner", "hostile");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scene_mayor_repair", timeoutTicks = 3_000)
    public static void mayorDoorRepairSceneRuns(GameTestHelper helper) {
        runJobScene(helper, "mayor_door_repair", List.of(), "released", "repaired");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scene_bank_visit", timeoutTicks = 4_000)
    public static void inventoryBankVisitSceneRuns(GameTestHelper helper) {
        runJobScene(helper, "inventory_bank_visit",
                List.of(new Step("delivered", "panic"), new Step("panic", "calm")), "resumed");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_scene_mayor_follow", timeoutTicks = 3_000)
    public static void mayorCandidateFollowSceneRuns(GameTestHelper helper) {
        long previousDayTime = helper.getLevel().getDayTime();
        BlockPos centre = helper.absolutePos(new BlockPos(MixedVillageScene.SIZE / 2, 1,
                MixedVillageScene.SIZE / 2));
        removeLeftoverVillages(helper, centre);
        ServerPlayer player = MayorTestSupport.connectPlayer(helper, new BlockPos(7, 1, 3));
        Scenario scene;
        try {
            scene = ScenarioRunner.load(helper.getLevel(), centre, "mayor_candidate_follow");
            ScenarioRunner.start();
        } catch (ScenarioRunner.ScenarioException exception) {
            MayorTestSupport.disconnect(player);
            helper.fail("load or start failed: " + exception.getMessage());
            return;
        }
        Runnable finish = () -> {
            try {
                ScenarioRunner.reset();
            } catch (ScenarioRunner.ScenarioException ignored) {
                // Already reset by an earlier failure path.
            }
            MayorTestSupport.disconnect(player);
            helper.getLevel().setDayTime(previousDayTime);
        };
        if (!act(helper, finish, "candidate", player)) {
            return;
        }
        awaitCheckpoint(helper, scene, "following", finish, () -> {
            MayorTestSupport.place(helper, player, new BlockPos(16, 1, 9));
            awaitCheckpoint(helper, scene, "through_door", finish, () -> {
                if (!act(helper, finish, "eligibility_off", player)) {
                    return;
                }
                awaitCheckpoint(helper, scene, "stopped", finish, () -> {
                    finish.run();
                    helper.succeed();
                });
            });
        });
    }

    /** Loads and starts a scene, takes each step in turn, and requires the named checkpoints. */
    private static void runJobScene(GameTestHelper helper, String id, List<Step> steps, String last,
                                    String... alsoPassed) {
        runJobScene(helper, id, steps, last, null, action -> { }, () -> { }, alsoPassed);
    }

    private static void runJobScene(GameTestHelper helper, String id, List<Step> steps, String last,
                                    @Nullable Player player, Consumer<String> beforeAction, Runnable cleanup,
                                    String... alsoPassed) {
        runJobScene(helper, id, steps, last, player, beforeAction, cleanup, 0, null, alsoPassed);
    }

    /**
     * Runs a scene, resets it, and runs it again one block higher and a little aside, which is where
     * a player standing on the first scene's floor loads it.
     */
    private static void runSceneTwice(GameTestHelper helper, String id, String last, String... alsoPassed) {
        runJobScene(helper, id, List.of(), last, null, action -> { }, () -> { }, 0,
                () -> runJobScene(helper, id, List.of(), last, null, action -> { }, () -> { }, 1, null,
                        alsoPassed),
                alsoPassed);
    }

    private static void runJobScene(GameTestHelper helper, String id, List<Step> steps, String last,
                                    @Nullable Player player, Consumer<String> beforeAction, Runnable cleanup,
                                    int lift, @Nullable Runnable then, String... alsoPassed) {
        long previousDayTime = helper.getLevel().getDayTime();
        BlockPos centre = helper.absolutePos(new BlockPos(MixedVillageScene.SIZE / 2 + 3 * lift, 1 + lift,
                MixedVillageScene.SIZE / 2));
        removeLeftoverVillages(helper, centre);
        Scenario scene;
        try {
            scene = ScenarioRunner.load(helper.getLevel(), centre, id);
        } catch (ScenarioRunner.ScenarioException exception) {
            helper.fail("load failed: " + exception.getMessage());
            return;
        }
        Runnable finish = () -> {
            try {
                ScenarioRunner.reset();
            } catch (ScenarioRunner.ScenarioException ignored) {
                // Already reset by an earlier failure path.
            }
            cleanup.run();
            helper.getLevel().setDayTime(previousDayTime);
        };
        try {
            ScenarioRunner.start();
        } catch (ScenarioRunner.ScenarioException exception) {
            finish.run();
            helper.fail("start failed: " + exception.getMessage());
            return;
        }
        nextStep(helper, scene, steps, 0, last, List.of(alsoPassed), action -> {
            beforeAction.accept(action);
            return act(helper, finish, action, player);
        }, finish, then);
    }

    /** Earlier batches may leave a village record reaching into this test area; a scene refuses it. */
    private static void removeLeftoverVillages(GameTestHelper helper, BlockPos centre) {
        VillageRegistryData registry = VillageRegistryData.get(helper.getLevel());
        int half = MixedVillageScene.SIZE / 2;
        for (BlockPos probe : List.of(centre, centre.offset(-half, -1, -half), centre.offset(half - 1, -1, -half),
                centre.offset(-half, -1, half - 1), centre.offset(half - 1, -1, half - 1))) {
            VillageRecord leftover;
            while ((leftover = registry.getVillageFor(probe)) != null) {
                try {
                    registry.removeScenarioVillage(leftover.getVillageId());
                } catch (IllegalStateException ownsState) {
                    // A village with generated state stays; shrink it out of the way instead.
                    leftover.setBoundingBox(new AABB(leftover.getBellPosition()), helper.getLevel());
                    if (registry.getVillageFor(probe) == leftover) {
                        break;
                    }
                }
            }
        }
    }

    private static void nextStep(GameTestHelper helper, Scenario scene, List<Step> steps, int index,
                                 String last, List<String> alsoPassed, Predicate<String> take,
                                 Runnable finish, @Nullable Runnable then) {
        String checkpoint = index < steps.size() ? steps.get(index).after() : last;
        awaitCheckpoint(helper, scene, checkpoint, finish, () -> {
            if (index < steps.size()) {
                if (take.test(steps.get(index).action())) {
                    nextStep(helper, scene, steps, index + 1, last, alsoPassed, take, finish, then);
                }
                return;
            }
            String result = String.join(" | ", scene.result());
            EmeraldCapitalism.LOGGER.info("[ECAP][Scenario] RESULT {}", result);
            boolean passed = alsoPassed.stream().allMatch(name -> scene.status(name) == Status.PASS);
            finish.run();
            if (!passed) {
                failWithDetail(helper, result, "");
                return;
            }
            if (then != null) {
                then.run();
                return;
            }
            helper.succeed();
        });
    }

    private static void awaitCheckpoint(GameTestHelper helper, Scenario scene, String checkpoint,
                                        Runnable finish, Runnable next) {
        Status status = scene.status(checkpoint);
        if (status == Status.PASS) {
            next.run();
            return;
        }
        if (status != Status.WAITING) {
            String result = String.join(" | ", scene.result());
            String actors = String.join(" | ", scene.inspect(null));
            finish.run();
            failWithDetail(helper, scene.id() + " " + checkpoint + " " + status + ": " + result, actors);
            return;
        }
        helper.runAfterDelay(POLL_TICKS, () -> awaitCheckpoint(helper, scene, checkpoint, finish, next));
    }

    private static boolean act(GameTestHelper helper, Runnable finish, String action, Player player) {
        try {
            ScenarioRunner.action(action, player);
            return true;
        } catch (ScenarioRunner.ScenarioException exception) {
            finish.run();
            helper.fail(action + " failed: " + exception.getMessage());
            return false;
        }
    }

    /**
     * The GameTest framework copies a failure message into a lectern book page, which holds at
     * most 1024 characters, so the full inspection goes to the log and the message is cut.
     */
    private static void failWithDetail(GameTestHelper helper, String message, String detail) {
        EmeraldCapitalism.LOGGER.error("[ECAP][Scenario] TEST FAILURE {} || {}", message, detail);
        helper.fail(message.length() <= FAILURE_MESSAGE_LIMIT ? message
                : message.substring(0, FAILURE_MESSAGE_LIMIT) + "... (full text in the log)");
    }

    /** Waits for the runner's own observation to settle {@code checkpoint}. */
    private static void await(GameTestHelper helper, MixedVillageScene scene, Checkpoint checkpoint,
                              Runnable finish, Runnable next) {
        Status status = scene.status(checkpoint);
        if (status == Status.PASS) {
            next.run();
            return;
        }
        if (status == Status.FAIL || status == Status.NOT_RUN) {
            String result = String.join(" | ", scene.result());
            String actors = String.join(" | ", scene.inspect(null));
            finish.run();
            failWithDetail(helper, "mixed village " + checkpoint + " " + status + ": " + result, actors);
            return;
        }
        helper.runAfterDelay(POLL_TICKS, () -> await(helper, scene, checkpoint, finish, next));
    }
}
