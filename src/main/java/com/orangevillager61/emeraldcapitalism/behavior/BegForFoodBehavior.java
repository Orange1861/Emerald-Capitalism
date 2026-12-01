package com.orangevillager61.emeraldcapitalism.behavior;

import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.attachments.EmeraldCapitalismAttachments;
import com.orangevillager61.emeraldcapitalism.attachments.VillagerStatsAttachment;
import com.orangevillager61.emeraldcapitalism.entity.ai.ActiveVillagerTasks;
import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerTaskSource;
import com.orangevillager61.emeraldcapitalism.util.VillagerBreedingSessions;
import com.orangevillager61.emeraldcapitalism.util.VillagerFoodSelection;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.village.VillageHostility;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorUtils;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import javax.annotation.Nonnull;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Brain behavior that lets starving adult villagers walk to a nearby food donor.
 *
 * <p>Caller: {@link VillagerGoalPackageIntegration}, which adds one instance to each of the IDLE,
 * MEET, and WORK packages; each instance runs only while its own activity is active, so panic,
 * raid, rest, and play end it. It starts only while {@code WALK_TARGET} is absent. From then on
 * it holds its walk target, so ordinary work cannot pull the beggar away and restart the
 * countdown; a safety flight outranks it and ends it.
 *
 * <p>Food moves only after the beggar has stayed within reach of the donor, in sight of them, for
 * the whole countdown, and only if the donor still qualifies then. Donors must share the beggar's
 * village association. Only a completed transfer starts the persisted cooldown.
 */
public final class BegForFoodBehavior extends Behavior<Villager> implements VillagerTaskSource {

    private static final int MAX_ITEMS_TO_SHARE = 5;
    private static final int DONOR_MIN_HUNGER = 10;
    private static final double MAX_DISTANCE = 16.0D;
    private static final double INTERACTION_DISTANCE = 3.0D;
    private static final float SPEED_MODIFIER = 0.6F;
    private static final int CLOSE_ENOUGH = 1;
    private static final int BEG_DURATION = 30;
    private static final int BEGGING_COOLDOWN = 600;
    /** The longest one session may take, walking and countdown together. */
    private static final int SESSION_TICKS = 400;
    private static final long NO_DONOR_RETRY_TICKS = 20L;
    private static final long FAILURE_RETRY_TICKS = 200L;

    private final Activity activity;
    private final BrainMovementIntent intent = new BrainMovementIntent(
            "emeraldcapitalism:beg_for_food", BrainMovementIntent.BEGGING, SESSION_TICKS);
    @Nullable
    private UUID donorId;
    @Nullable
    private EntityTracker donorLookTracker;
    private long nextStartTick = Long.MIN_VALUE;
    private long startedAt;
    private boolean finished;

    /** @param activity the activity whose package holds this instance */
    public BegForFoodBehavior(Activity activity) {
        super(Map.of(
                MemoryModuleType.NEAREST_VISIBLE_LIVING_ENTITIES, MemoryStatus.VALUE_PRESENT,
                MemoryModuleType.WALK_TARGET, MemoryStatus.VALUE_ABSENT,
                MemoryModuleType.LOOK_TARGET, MemoryStatus.REGISTERED
        ), SESSION_TICKS, SESSION_TICKS);
        this.activity = Objects.requireNonNull(activity, "activity");
    }

    @Override
    public VillagerTask currentTask(AbstractVillager worker) {
        return VillagerTask.ASKING_FOR_FOOD;
    }

    @Override
    protected boolean checkExtraStartConditions(@Nonnull ServerLevel level, @Nonnull Villager villager) {
        long gameTime = level.getGameTime();
        if (gameTime < nextStartTick || !isAbleToBeg(villager)) {
            return false;
        }
        VillagerStatsAttachment stats = villager.getData(EmeraldCapitalismAttachments.VILLAGER_STATS);
        // A donor already recorded means the instance of another activity has not stopped yet.
        if (stats.getBegDonorUUID() != null || gameTime - stats.getLastBegTime() < BEGGING_COOLDOWN) {
            return false;
        }
        // Normal eating handles stocked villagers, which also prevents donor ping-pong.
        if (countTotalFood(villager.getInventory()) > 0) {
            return false;
        }
        Villager donor = findDonor(level, villager);
        if (donor == null) {
            nextStartTick = gameTime + NO_DONOR_RETRY_TICKS;
            return false;
        }
        donorId = donor.getUUID();
        return true;
    }

    @Override
    protected void start(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        ActiveVillagerTasks.begin(villager, this);
        VillagerStatsAttachment stats = villager.getData(EmeraldCapitalismAttachments.VILLAGER_STATS);
        stats.setBegTime(0);
        stats.setBegDonorUUID(donorId);
        startedAt = gameTime;
        finished = false;
        Villager donor = resolveDonor(level, stats);
        if (donor != null) {
            approach(villager, donor, gameTime);
        }
    }

    @Override
    protected boolean canStillUse(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        if (finished || !villager.getBrain().isActive(activity) || !isAbleToBeg(villager)
                || !intent.mayPublishOver(villager)) {
            return false;
        }
        Villager donor = resolveDonor(level,
                villager.getData(EmeraldCapitalismAttachments.VILLAGER_STATS));
        return donor != null && isValidDonor(level, villager, donor);
    }

    @Override
    protected void tick(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        VillagerStatsAttachment stats = villager.getData(EmeraldCapitalismAttachments.VILLAGER_STATS);
        Villager donor = resolveDonor(level, stats);
        if (donor == null || !isValidDonor(level, villager, donor)) {
            return;
        }
        if (!hasReached(villager, donor)) {
            stats.setBegTime(0);
            releaseDonorLook(donor);
            if (intent.observe(villager, gameTime) == BrainMovementIntent.Status.UNREACHABLE) {
                // The failure belongs to this journey; leave nothing for vanilla to act on.
                villager.getBrain().eraseMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
                nextStartTick = gameTime + FAILURE_RETRY_TICKS;
                finished = true;
                return;
            }
            approach(villager, donor, gameTime);
            return;
        }
        // Republished every tick, so another writer cannot keep the target during the countdown.
        approach(villager, donor, gameTime);
        holdDonorLook(villager, donor);
        stats.setBegTime(stats.getBegTime() + 1);
        if (stats.getBegTime() >= BEG_DURATION) {
            transferFood(donor, villager);
            stats.setLastBegTime(gameTime);
            finished = true;
        }
    }

    @Override
    protected void stop(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        ActiveVillagerTasks.end(villager, this);
        VillagerStatsAttachment stats = villager.getData(EmeraldCapitalismAttachments.VILLAGER_STATS);
        Villager donor = resolveDonor(level, stats);
        if (donor != null) {
            releaseDonorLook(donor);
        }
        stats.resetBeggingState();
        intent.release(villager);
        if (!finished && gameTime - startedAt >= SESSION_TICKS) {
            nextStartTick = gameTime + FAILURE_RETRY_TICKS;
        }
        donorId = null;
        donorLookTracker = null;
    }

    private static boolean isAbleToBeg(Villager villager) {
        return !villager.isBaby() && !villager.isSleeping() && !villager.isTrading()
                && !VillagerBreedingSessions.shouldYieldCustomWork(villager)
                && villager.getData(EmeraldCapitalismAttachments.VILLAGER_STATS).isStarving();
    }

    private void approach(Villager villager, Villager donor, long gameTime) {
        intent.walkTo(villager, donor.blockPosition(), SPEED_MODIFIER, CLOSE_ENOUGH, gameTime);
        intent.lookAt(villager, donor);
    }

    private static boolean hasReached(Villager villager, Villager donor) {
        return villager.distanceToSqr(donor) <= INTERACTION_DISTANCE * INTERACTION_DISTANCE
                && villager.hasLineOfSight(donor);
    }

    private void holdDonorLook(Villager villager, Villager donor) {
        if (donorLookTracker == null) {
            donorLookTracker = new EntityTracker(villager, true);
        }
        donor.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, donorLookTracker);
    }

    /** Erases only the exact look target this session gave the donor. */
    private void releaseDonorLook(Villager donor) {
        if (donorLookTracker != null && donor.getBrain()
                .getMemory(MemoryModuleType.LOOK_TARGET).orElse(null) == donorLookTracker) {
            donor.getBrain().eraseMemory(MemoryModuleType.LOOK_TARGET);
        }
    }

    @Nullable
    private static Villager findDonor(ServerLevel level, Villager beggar) {
        return beggar.getBrain().getMemory(MemoryModuleType.NEAREST_VISIBLE_LIVING_ENTITIES)
                .flatMap(entities -> entities.findClosest(entity ->
                        entity instanceof Villager candidate && candidate != beggar
                                && isValidDonor(level, beggar, candidate)))
                .map(entity -> (Villager) entity)
                .orElse(null);
    }

    @Nullable
    private static Villager resolveDonor(ServerLevel level, VillagerStatsAttachment stats) {
        UUID id = stats.getBegDonorUUID();
        return id != null && level.getEntity(id) instanceof Villager villager ? villager : null;
    }

    private static boolean isValidDonor(ServerLevel level, Villager beggar, Villager donor) {
        return donor.isAlive() && !donor.isBaby() && canDonate(donor)
                && beggar.distanceToSqr(donor) < MAX_DISTANCE * MAX_DISTANCE
                && sharesVillage(level, beggar, donor);
    }

    /** Both in the same village, or both outside every village. */
    private static boolean sharesVillage(ServerLevel level, Villager beggar, Villager donor) {
        VillageRecord own = VillageHostility.findVillage(level, beggar.blockPosition());
        VillageRecord theirs = VillageHostility.findVillage(level, donor.blockPosition());
        return Objects.equals(own == null ? null : own.getVillageId(),
                theirs == null ? null : theirs.getVillageId());
    }

    private static boolean canDonate(Villager villager) {
        VillagerStatsAttachment stats = villager.getData(EmeraldCapitalismAttachments.VILLAGER_STATS);
        return !stats.isStarving() && stats.getHungerLevel() >= DONOR_MIN_HUNGER
                && countTotalFood(villager.getInventory()) >= 2;
    }

    /** Throws the beggar up to half the donor's food, at most five items. */
    private static void transferFood(Villager donor, Villager beggar) {
        SimpleContainer inventory = donor.getInventory();
        int maxToGive = Math.min(MAX_ITEMS_TO_SHARE, countTotalFood(inventory) / 2);
        int given = 0;
        while (given < maxToGive) {
            int slot = VillagerFoodSelection.findBestFoodSlot(inventory);
            if (slot < 0) {
                break;
            }
            ItemStack stack = inventory.getItem(slot);
            ItemStack thrown = stack.split(Math.min(maxToGive - given, stack.getCount()));
            if (stack.isEmpty()) {
                inventory.setItem(slot, ItemStack.EMPTY);
            }
            given += thrown.getCount();
            BehaviorUtils.throwItem(donor, thrown, beggar.position());
        }
        EmeraldCapitalism.LOGGER.debug("Villager {} donated {} food items to starving villager {}",
                donor.getUUID(), given, beggar.getUUID());
    }

    /** Counts food items, rather than their nutrition, in an inventory. */
    private static int countTotalFood(SimpleContainer inventory) {
        int total = 0;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty() && stack.get(DataComponents.FOOD) != null) {
                total += stack.getCount();
            }
        }
        return total;
    }
}
