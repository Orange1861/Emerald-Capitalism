package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import com.orangevillager61.emeraldcapitalism.block.BankBlock;
import com.orangevillager61.emeraldcapitalism.block.entity.BankBlockEntity;
import com.orangevillager61.emeraldcapitalism.navigation.ClaimLedger;
import com.orangevillager61.emeraldcapitalism.navigation.TaskInterruption;
import com.orangevillager61.emeraldcapitalism.navigation.TaskLifecycle;
import com.orangevillager61.emeraldcapitalism.navigation.TaskStage;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.util.BankEmployeeLookup;
import com.orangevillager61.emeraldcapitalism.util.EntityDropUtils;
import com.orangevillager61.emeraldcapitalism.util.VillagerBreedingSessions;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import org.jetbrains.annotations.Nullable;

import javax.annotation.Nonnull;
import java.util.Map;

/**
 * Makes a mayor collect wood from the village bank and rebuild one missing village door.
 *
 * <p>Caller: {@code VillagerGoalPackageIntegration.addWorkBehaviors}, which adds one instance to
 * the mayor's WORK package. The door is held by a {@code DOOR_REPAIR} claim in the village's claim
 * ledger. Both walks are published through {@link BrainMovementIntent} and republished every tick,
 * so vanilla's job-site strolling cannot pull the mayor off the errand; a higher-ranked intent
 * (following the governor candidate, a safety flight) ends the task.
 *
 * <p>A stop refunds the carried door to the bank. An unload never reaches {@code stop}, so a task
 * that starts with an oak door already in the inventory goes straight to the missing door.
 */
public final class MayorDoorRepairBehavior extends Behavior<Villager> implements VillagerTaskSource {

    public static final int PRIORITY = 1;

    private static final int PLANKS_PER_DOOR = 6;
    private static final double MAX_RANGE = 32.0D;
    private static final double DOOR_REACH_SQ = 2.25D;
    private static final float SPEED = 0.6F;
    private static final int DOOR_CLOSE_ENOUGH = 1;
    /** The last three slots of a villager inventory are kept for food. */
    private static final int FOOD_SLOTS = 3;
    private static final long NO_WORK_RETRY_TICKS = 100L;
    private static final long FAILURE_RETRY_TICKS = 100L;
    private static final long JOURNEY_TIMEOUT_TICKS = 600L;
    private static final int RUN_TICKS = 1_400;

    private final BrainMovementIntent intent = new BrainMovementIntent(
            "emeraldcapitalism:mayor_door_repair", BrainMovementIntent.ORDINARY, JOURNEY_TIMEOUT_TICKS);
    private final TaskLifecycle task = new TaskLifecycle();
    @Nullable
    private VillageRecord village;
    @Nullable
    private BankBlockEntity bank;
    @Nullable
    private BlockPos door;
    @Nullable
    private ClaimLedger.Claim claim;
    private boolean carryingDoor;
    private boolean finished;
    private long nextStartTick = Long.MIN_VALUE;

    public MayorDoorRepairBehavior() {
        super(Map.of(
                MemoryModuleType.WALK_TARGET, MemoryStatus.VALUE_ABSENT,
                MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE, MemoryStatus.REGISTERED
        ), RUN_TICKS, RUN_TICKS);
    }

    @Override
    @Nullable
    public VillagerTask currentTask(AbstractVillager worker) {
        if (door == null) {
            return null;
        }
        return carryingDoor ? VillagerTask.REPAIRING_DOOR : VillagerTask.FETCHING_DOOR_SUPPLIES;
    }

    @Override
    protected boolean checkExtraStartConditions(@Nonnull ServerLevel level, @Nonnull Villager villager) {
        long gameTime = level.getGameTime();
        if (gameTime < nextStartTick || !isEligible(villager)) {
            return false;
        }
        nextStartTick = gameTime + NO_WORK_RETRY_TICKS;
        BankBlockEntity foundBank = BankEmployeeLookup.findContainingVillageBank(level, villager);
        if (foundBank == null || foundBank.getVillageId() == null) {
            return false;
        }
        VillageRecord record = VillageRegistryData.get(level).getVillages().get(foundBank.getVillageId());
        if (record == null || !record.isDoorRepairEnabled()
                || (!record.hasMember(villager.getUUID()) && !record.getBoundingBox()
                        .contains(villager.getX(), villager.getY(), villager.getZ()))) {
            return false;
        }
        BlockPos nearest = record.getNearestUnclaimedMissingDoor(villager.blockPosition(), MAX_RANGE,
                pos -> level.isLoaded(pos) && level.isLoaded(pos.above())
                        && level.getBlockState(pos).canBeReplaced()
                        && level.getBlockState(pos.above()).canBeReplaced());
        if (nearest == null) {
            return false;
        }
        if (villager.getInventory().countItem(Items.OAK_DOOR) < 1
                && (foundBank.getTotalPlankCount() < PLANKS_PER_DOOR
                        || !hasRoom(villager, Items.OAK_PLANKS, PLANKS_PER_DOOR)
                        || !hasRoom(villager, Items.OAK_DOOR, 1))) {
            return false;
        }
        village = record;
        bank = foundBank;
        door = nearest.immutable();
        return true;
    }

    @Override
    protected void start(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        ActiveVillagerTasks.begin(villager, this);
        finished = false;
        task.start();
        task.advance(TaskStage.CLAIM);
        claim = village.claimDoorPosition(door, villager.getUUID()).orElse(null);
        if (claim == null) {
            fail(TaskInterruption.TARGET_INVALIDATED, gameTime);
            return;
        }
        villager.getBrain().eraseMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
        carryingDoor = villager.getInventory().countItem(Items.OAK_DOOR) > 0;
        task.advance(TaskStage.MOVE);
        walk(villager, gameTime);
    }

    @Override
    protected boolean canStillUse(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        // The Brain does not stop a running behavior when its activity ends.
        return !finished && villager.getBrain().isActive(Activity.WORK) && isEligible(villager)
                && intent.mayPublishOver(villager)
                && village != null && bank != null && !bank.isRemoved()
                && village.isDoorRepairEnabled()
                && village.getMissingDoorRegistry().contains(door)
                && claim != null && village.getClaimLedger().isCurrent(claim);
    }

    @Override
    protected void tick(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        if (finished) {
            return;
        }
        switch (intent.observe(villager, gameTime)) {
            case UNREACHABLE -> {
                fail(TaskInterruption.UNREACHABLE, gameTime);
                return;
            }
            case TIMED_OUT -> {
                fail(TaskInterruption.TIMEOUT, gameTime);
                return;
            }
            default -> {
            }
        }
        if (!carryingDoor && BankBlock.isAtDepositApproach(
                bank.getBlockState(), bank.getBlockPos(), villager.position())) {
            task.routeArrived();
            intent.release(villager);
            if (!craftDoor(level, villager)) {
                fail(TaskInterruption.TARGET_INVALIDATED, gameTime);
                return;
            }
            carryingDoor = true;
            task.advance(TaskStage.CONTINUE);
            task.advance(TaskStage.MOVE);
        } else if (carryingDoor && isAtDoor(villager)) {
            task.routeArrived();
            intent.release(villager);
            if (!placeDoor(level, villager)) {
                fail(TaskInterruption.TARGET_INVALIDATED, gameTime);
                return;
            }
            carryingDoor = false;
            task.complete();
            if (village.markDoorRepaired(door)) {
                VillageRegistryData.get(level).setDirty();
            }
            finished = true;
            return;
        }
        walk(villager, gameTime);
    }

    @Override
    protected void stop(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        ActiveVillagerTasks.end(villager, this);
        task.interrupt(stopReason(villager));
        if (carryingDoor) {
            refundDoor(level, villager);
        }
        if (claim != null) {
            village.getClaimLedger().release(claim);
        }
        EmeraldCapitalism.LOGGER.debug("[ECAP][MayorRepair] STOP mayor={} door={} stage={} reason={}",
                villager.getUUID(), door, task.stage(), task.lastInterruption());
        intent.release(villager);
        village = null;
        bank = null;
        door = null;
        claim = null;
        carryingDoor = false;
        finished = false;
    }

    private void fail(TaskInterruption reason, long gameTime) {
        task.interrupt(reason);
        nextStartTick = gameTime + FAILURE_RETRY_TICKS;
        finished = true;
    }

    /** Ignored by a task that already ended. */
    private TaskInterruption stopReason(Villager villager) {
        if (villager.getVillagerData().getProfession() != ECAPVillagerProfessions.MAYOR.get()) {
            return TaskInterruption.PROFESSION_CHANGE;
        }
        if (villager.isSleeping()) {
            return TaskInterruption.SLEEP;
        }
        if (villager.isTrading()) {
            return TaskInterruption.TRADE;
        }
        if (village != null && !village.getMissingDoorRegistry().contains(door)) {
            return TaskInterruption.TARGET_INVALIDATED;
        }
        return villager.getBrain().isActive(Activity.PANIC)
                ? TaskInterruption.PANIC : TaskInterruption.PREEMPTED;
    }

    private void walk(Villager villager, long gameTime) {
        if (carryingDoor) {
            intent.walkTo(villager, door, SPEED, DOOR_CLOSE_ENOUGH, gameTime);
        } else {
            intent.walkTo(villager,
                    BankBlock.getDepositApproachPos(bank.getBlockState(), bank.getBlockPos()),
                    SPEED, 0, gameTime);
        }
    }

    /** Matches the sink's own arrival rule, so a walk it has ended always counts as arrived. */
    private boolean isAtDoor(Villager villager) {
        return door.distManhattan(villager.blockPosition()) <= DOOR_CLOSE_ENOUGH
                || villager.distanceToSqr(door.getX() + 0.5D, door.getY(), door.getZ() + 0.5D)
                <= DOOR_REACH_SQ;
    }

    private static boolean isEligible(Villager villager) {
        return villager.level() instanceof ServerLevel
                && villager.getVillagerData().getProfession() == ECAPVillagerProfessions.MAYOR.get()
                && !villager.isBaby()
                && !villager.isSleeping()
                && !villager.isTrading()
                && !VillagerBreedingSessions.shouldYieldCustomWork(villager);
    }

    private boolean craftDoor(ServerLevel level, Villager villager) {
        ItemStack planks = bank.withdrawExactPlanks(level, PLANKS_PER_DOOR);
        if (planks.isEmpty()) {
            return false;
        }
        if (!hasRoom(villager, Items.OAK_DOOR, 1)) {
            returnPlanks(level, villager, planks);
            return false;
        }
        villager.getInventory().addItem(new ItemStack(Items.OAK_DOOR));
        return true;
    }

    private boolean placeDoor(ServerLevel level, Villager villager) {
        VillageRecord.DoorPlacement placement = village.getDoorPlacement(door);
        if (placement == null || villager.getInventory().countItem(Items.OAK_DOOR) < 1) {
            return false;
        }
        BlockState lower = Blocks.OAK_DOOR.defaultBlockState()
                .setValue(DoorBlock.FACING, placement.facing())
                .setValue(DoorBlock.HINGE, placement.hinge());
        if (!level.getBlockState(door).canBeReplaced()
                || !level.getBlockState(door.above()).canBeReplaced()
                || !lower.canSurvive(level, door)) {
            return false;
        }
        // The door leaves the inventory first: placing it publishes block changes that end the task.
        removeOne(villager, Items.OAK_DOOR);
        level.setBlock(door, lower, Block.UPDATE_ALL);
        level.setBlock(door.above(), lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER),
                Block.UPDATE_ALL);
        return true;
    }

    private void refundDoor(ServerLevel level, Villager villager) {
        if (removeOne(villager, Items.OAK_DOOR)) {
            returnPlanks(level, villager, new ItemStack(Items.OAK_PLANKS, PLANKS_PER_DOOR));
        }
    }

    private void returnPlanks(ServerLevel level, Villager villager, ItemStack planks) {
        if (bank.isRemoved() || !bank.storeItemInLinkedChests(level, planks)) {
            EntityDropUtils.spawn(villager, level, planks, 0.0F);
        }
    }

    private static boolean hasRoom(Villager villager, Item item, int amount) {
        int capacity = 0;
        for (int slot = 0; slot < villager.getInventory().getContainerSize() - FOOD_SLOTS; slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.isEmpty()) {
                capacity += item.getDefaultMaxStackSize();
            } else if (stack.is(item)) {
                capacity += stack.getMaxStackSize() - stack.getCount();
            }
        }
        return capacity >= amount;
    }

    private static boolean removeOne(Villager villager, Item item) {
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.is(item)) {
                stack.shrink(1);
                villager.getInventory().setItem(slot, stack.isEmpty() ? ItemStack.EMPTY : stack);
                return true;
            }
        }
        return false;
    }
}
