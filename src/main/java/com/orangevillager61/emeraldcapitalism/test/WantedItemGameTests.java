package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.entity.ai.ActiveVillagerTasks;
import com.orangevillager61.emeraldcapitalism.entity.ai.MovementRequestManager;
import com.orangevillager61.emeraldcapitalism.entity.ai.MovementRequestSpec;
import com.orangevillager61.emeraldcapitalism.entity.ai.MovementRequestSubmission;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.util.VillagerPickupCompat;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Vanilla's wanted-item pursuit with the mod installed: ordinary villager AI in a small walled
 * cell, so the item is always inside the four blocks vanilla walks for one.
 */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class WantedItemGameTests {

    private static final BlockPos START = new BlockPos(2, 1, 2);
    private static final BlockPos ITEM = new BlockPos(5, 1, 2);

    private WantedItemGameTests() {
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_wanted_items", timeoutTicks = 600)
    public static void aFarmerWalksToDroppedSeedsAndStoresThem(GameTestHelper helper) {
        Villager farmer = villager(helper, VillagerProfession.FARMER);
        expectWalkAndPickup(helper, farmer, Items.WHEAT_SEEDS);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_wanted_items", timeoutTicks = 600)
    public static void anUnemployedVillagerWalksToADroppedEmerald(GameTestHelper helper) {
        expectWalkAndPickup(helper, villager(helper, VillagerProfession.NONE), Items.EMERALD);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_wanted_items", timeoutTicks = 600)
    public static void aLumberjackWalksToADroppedLog(GameTestHelper helper) {
        expectWalkAndPickup(helper, villager(helper, ECAPVillagerProfessions.LUMBERJACK.get()), Items.OAK_LOG);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_wanted_items", timeoutTicks = 600)
    public static void aRejectedItemIsNeverSensedOrPursued(GameTestHelper helper) {
        Villager villager = villager(helper, VillagerProfession.NONE);
        helper.assertFalse(VillagerPickupCompat.wants(villager, helper.getLevel(),
                new ItemStack(Items.COBBLESTONE)), "cobblestone must be rejected");
        expectLeftAlone(helper, villager, drop(helper, Items.COBBLESTONE, ITEM));
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_wanted_items", timeoutTicks = 600)
    public static void aFullInventoryIsNeverSensedOrPursued(GameTestHelper helper) {
        Villager villager = villager(helper, VillagerProfession.NONE);
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            villager.getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
        }
        helper.assertFalse(VillagerPickupCompat.wants(villager, helper.getLevel(), new ItemStack(Items.BREAD)),
                "a full inventory must reject bread");
        expectLeftAlone(helper, villager, drop(helper, Items.BREAD, ITEM));
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_wanted_items", timeoutTicks = 900)
    public static void anItemRemovedMidRouteLeavesNothingStale(GameTestHelper helper) {
        Villager villager = villager(helper, VillagerProfession.NONE);
        ItemEntity[] first = {drop(helper, Items.BREAD, ITEM)};
        ItemEntity[] second = new ItemEntity[1];
        boolean[] removed = {false};
        helper.onEachTick(() -> {
            if (removed[0]) {
                return;
            }
            if (!first[0].isAlive()) {
                // A stroll reached it before the sensor did: try again from the other end.
                villager.getInventory().removeItemType(Items.BREAD, 1);
                first[0] = dropAway(helper, villager, Items.BREAD);
            } else if (tracks(villager, first[0])) {
                removed[0] = true;
                first[0].discard();
                helper.runAfterDelay(100, () -> {
                    helper.assertFalse(tracks(villager, first[0]), "the walk still tracks the removed item");
                    second[0] = dropAway(helper, villager, Items.EMERALD);
                });
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(second[0] != null, "the first item was never pursued");
            helper.assertValueEqual(villager.getInventory().countItem(Items.EMERALD), 1, "next item not stored");
            helper.assertValueEqual(villager.getInventory().countItem(Items.BREAD), 0, "removed item stored");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_wanted_items", timeoutTicks = 900)
    public static void anOutOfReachItemLeavesNoModStateAndALaterOneIsStillPickedUp(GameTestHelper helper) {
        Villager villager = villager(helper, VillagerProfession.NONE);
        helper.setBlock(ITEM, Blocks.STONE.defaultBlockState());
        helper.setBlock(ITEM.above(), Blocks.STONE.defaultBlockState());
        ItemEntity high = drop(helper, Items.BREAD, ITEM.above(2));
        helper.assertTrue(VillagerPickupCompat.wants(villager, helper.getLevel(), high.getItem()),
                "the control item must be eligible");
        ItemEntity[] low = new ItemEntity[1];
        helper.runAfterDelay(200, () -> {
            helper.assertTrue(high.isAlive(), "the out-of-reach item was collected");
            java.util.Set<VillagerTask> tasks = java.util.EnumSet.noneOf(VillagerTask.class);
            ActiveVillagerTasks.collect(villager, tasks);
            helper.assertTrue(MovementRequestManager.activeHandle(villager) == null && tasks.isEmpty(),
                    "an out-of-reach item left mod movement or task state behind");
            high.discard();
            low[0] = drop(helper, Items.EMERALD, ITEM.west());
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(low[0] != null, "waiting for the reachable item");
            helper.assertValueEqual(villager.getInventory().countItem(Items.EMERALD), 1,
                    "reachable item not stored after the unreachable one");
        });
    }

    /** A finished movement request must not put the walk target it displaced back. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_wanted_items", timeoutTicks = 600)
    public static void aCancelledMovementRequestDoesNotReviveAnOldWalkTarget(GameTestHelper helper) {
        Villager villager = villager(helper, VillagerProfession.NONE);
        BlockPos old = helper.absolutePos(new BlockPos(1, 1, 1));
        villager.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(old, 0.5F, 0));
        MovementRequestSubmission request = MovementRequestManager.submit(villager, new MovementRequestSpec(
                "regression:wanted-item", "after-work", helper.absolutePos(new BlockPos(4, 1, 3)), 0.5F, 0,
                "social-interaction-v1", "ground-ladder-v1", MovementRequestManager.PRIORITY_WORK, null));
        helper.assertTrue(request.accepted(), "request rejected");
        helper.assertTrue(MovementRequestManager.cancel(villager, request.handle()), "request not cancelled");
        helper.assertFalse(villager.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET),
                "the finished request revived the walk target it displaced");
        expectWalkAndPickup(helper, villager, Items.BREAD);
    }

    /** A four by three glass cell with the villager at one end. */
    private static Villager villager(GameTestHelper helper, VillagerProfession profession) {
        ServerLevel level = helper.getLevel();
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        for (int x = 1; x <= 6; x++) {
            for (int z = 0; z <= 4; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE.defaultBlockState());
                if (x == 1 || x == 6 || z == 0 || z == 4) {
                    helper.setBlock(new BlockPos(x, 1, z), Blocks.GLASS.defaultBlockState());
                    helper.setBlock(new BlockPos(x, 2, z), Blocks.GLASS.defaultBlockState());
                }
            }
        }
        Villager villager = helper.spawn(EntityType.VILLAGER, START);
        if (profession != VillagerProfession.NONE) {
            villager.setVillagerData(villager.getVillagerData().setProfession(profession));
            villager.refreshBrain(level);
            villager.setVillagerXp(1);
        }
        return villager;
    }

    private static ItemEntity drop(GameTestHelper helper, Item item, BlockPos local) {
        BlockPos pos = helper.absolutePos(local);
        ItemEntity entity = new ItemEntity(helper.getLevel(), pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D,
                new ItemStack(item), 0.0D, 0.0D, 0.0D);
        entity.setNoPickUpDelay();
        helper.getLevel().addFreshEntity(entity);
        return entity;
    }

    private static boolean tracks(Villager villager, ItemEntity item) {
        return villager.getBrain().getMemory(MemoryModuleType.WALK_TARGET)
                .map(target -> target.getTarget() instanceof EntityTracker tracker && tracker.getEntity() == item)
                .orElse(false);
    }

    private static void expectWalkAndPickup(GameTestHelper helper, Villager villager, Item item) {
        helper.assertTrue(VillagerPickupCompat.wants(villager, helper.getLevel(), new ItemStack(item)),
                "the villager must be eligible for " + item);
        int before = villager.getInventory().countItem(item);
        ItemEntity[] dropped = {drop(helper, item, ITEM)};
        boolean[] pursued = {false};
        helper.onEachTick(() -> {
            pursued[0] |= tracks(villager, dropped[0]);
            if (!pursued[0] && !dropped[0].isAlive()) {
                // A stroll reached it before the sensor did: try again from the other end.
                villager.getInventory().removeItemType(item, 1);
                dropped[0] = dropAway(helper, villager, item);
            }
        });
        helper.succeedWhen(() -> {
            helper.assertValueEqual(villager.getInventory().countItem(item), before + 1, "item not stored");
            helper.assertTrue(pursued[0], "vanilla never published a walk to the item");
        });
    }

    /** Drops {@code item} at the end of the cell the villager is farther from. */
    private static ItemEntity dropAway(GameTestHelper helper, Villager villager, Item item) {
        boolean nearStart = villager.getX() < helper.absolutePos(START).getX() + 2.0D;
        return drop(helper, item, nearStart ? ITEM : START);
    }

    private static void expectLeftAlone(GameTestHelper helper, Villager villager, ItemEntity item) {
        helper.onEachTick(() -> helper.assertFalse(tracks(villager, item), "a refused item was pursued"));
        helper.runAfterDelay(200, () -> {
            helper.assertTrue(item.isAlive(), "a refused item was collected");
            helper.assertTrue(MovementRequestManager.activeHandle(villager) == null,
                    "a refused item left a movement request");
            helper.succeed();
        });
    }
}
