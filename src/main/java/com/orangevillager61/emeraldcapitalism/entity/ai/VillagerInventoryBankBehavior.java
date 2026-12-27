package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import com.orangevillager61.emeraldcapitalism.block.BankBlock;
import com.orangevillager61.emeraldcapitalism.block.entity.BankBlockEntity;
import com.orangevillager61.emeraldcapitalism.attachments.EmeraldCapitalismAttachments;
import com.orangevillager61.emeraldcapitalism.attachments.LumberjackProductionAttachment;
import com.orangevillager61.emeraldcapitalism.market.MarketDemandContext;
import com.orangevillager61.emeraldcapitalism.market.MarketItem;
import com.orangevillager61.emeraldcapitalism.market.MarketPricingEngine;
import com.orangevillager61.emeraldcapitalism.market.MarketRegistry;
import com.orangevillager61.emeraldcapitalism.market.MarketTradeQuote;
import com.orangevillager61.emeraldcapitalism.market.TradeSide;
import com.orangevillager61.emeraldcapitalism.navigation.TaskInterruption;
import com.orangevillager61.emeraldcapitalism.navigation.TaskLifecycle;
import com.orangevillager61.emeraldcapitalism.navigation.TaskStage;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.util.BankEmployeeLookup;
import com.orangevillager61.emeraldcapitalism.util.EmeraldConsolidationUtils;
import com.orangevillager61.emeraldcapitalism.util.VillagerBreedingSessions;
import com.orangevillager61.emeraldcapitalism.util.VillagerInventoryPolicy;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.bank.BankAccountData;
import com.orangevillager61.emeraldcapitalism.world.bank.BankTargets;
import com.orangevillager61.emeraldcapitalism.world.forestry.CharcoalProductionPolicy;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import javax.annotation.Nonnull;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Sends a villager to its village bank for one staggered daily delivery or a full-inventory cleanup.
 *
 * <p>Caller: {@code VillagerGoalPackageIntegration.addCoreBehaviors}, which adds one instance to each
 * villager's CORE package. CORE rather than one instance per activity, because the daily window and
 * the retry delay are one villager's state. The behavior gates itself on the activity instead: a
 * visit starts and runs in IDLE, MEET, and WORK, and one already walking may finish in REST while
 * the bank is close. PANIC, RAID, and the other safety activities stop it.
 *
 * <p>A visit may interrupt ordinary work: it publishes through {@link BrainMovementIntent} at
 * {@link BrainMovementIntent#ERRAND} and republishes every tick, so work behaviors yield and
 * vanilla strolling cannot pull the villager off the route. It waits for any higher rank, and does
 * not start while the villager holds a tree, loads a furnace, repairs a door, or builds a golem.
 *
 * <p>A visit suspended by an interruption is still owed that day. Nothing is persisted.
 */
public final class VillagerInventoryBankBehavior extends Behavior<Villager> implements VillagerTaskSource {

    /** Ahead of the work behaviors and of vanilla's {@code MoveToTargetSink}. */
    public static final int PRIORITY = 0;
    private static final long DAY_LENGTH_TICKS = 24_000L;
    private static final long DAY_END_TICK = 12_000L;
    private static final long DAILY_CHECK_START_TICK = 1_000L;
    private static final long DAILY_CHECK_SPAN_TICKS = 6_000L;
    /** Active bank trips may finish after dusk only when the bank is close. */
    public static final double NIGHT_SAFE_BANK_DISTANCE = 20.0D;
    private static final float SPEED = 0.5F;
    /** Long enough for a lumberjack's walk in from the far trees, with a wait at a ladder. */
    private static final long JOURNEY_TIMEOUT_TICKS = 1_200L;
    private static final int RUN_TICKS = 1_400;
    /** Routes that end in a row without getting closer to the bank before the visit fails. */
    private static final int MAX_STALLED_ROUTES = 3;
    private static final int SUCCESS_COOLDOWN = 20;
    private static final int FAILURE_COOLDOWN = 100;

    private final BrainMovementIntent intent = new BrainMovementIntent(
            "emeraldcapitalism:inventory_bank_visit", BrainMovementIntent.ERRAND, JOURNEY_TIMEOUT_TICKS);
    private final TaskLifecycle task = new TaskLifecycle();

    private BankBlockEntity bank;
    private BlockPos depositPos;
    private double closestDistanceSq;
    private int stalledRoutes;
    private long nextActionTick;
    private long lastDailyCheckDay = -1L;
    private long previousDailyCheckDay = -1L;
    private boolean fullInventoryTrigger;
    private boolean finished;

    public VillagerInventoryBankBehavior() {
        super(Map.of(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE, MemoryStatus.REGISTERED),
                RUN_TICKS, RUN_TICKS);
    }

    @Override
    public VillagerTask currentTask(AbstractVillager worker) {
        return VillagerTask.VISITING_BANK;
    }

    /** The stage of the current or most recent visit. */
    public TaskStage taskStage() {
        return task.stage();
    }

    @Override
    protected boolean checkExtraStartConditions(@Nonnull ServerLevel level, @Nonnull Villager villager) {
        if (level.getGameTime() < nextActionTick
                || !isEligible(villager)
                || !isErrandActivity(villager)
                || !isDaytime(level)
                || !intent.mayPublishOver(villager)) {
            return false;
        }

        Set<VillagerTask> tasks = EnumSet.noneOf(VillagerTask.class);
        ActiveVillagerTasks.collect(villager, tasks);
        // A worker waiting for room is full even if it still has a slot that takes only food.
        boolean inventoryFull = isInventoryFull(villager) || tasks.contains(VillagerTask.INVENTORY_FULL);
        boolean dailyCheckAvailable = isDailyCheckAvailable(level, villager);
        if (!inventoryFull && !dailyCheckAvailable) {
            return false;
        }
        // A lumberjack's trip starts only between production stages: never while it holds a tree,
        // never on the way to load a furnace, and on the way to collect from one only when full.
        // No cooldown, so the gap between two stages is enough to start the visit.
        if (LumberjackTreeClaims.holdsTree(level, villager.getUUID())
                || tasks.contains(VillagerTask.LOADING_FURNACE)
                // A mayor's door errand holds the walk target; a visit would pull against it.
                || tasks.contains(VillagerTask.FETCHING_DOOR_SUPPLIES)
                || tasks.contains(VillagerTask.REPAIRING_DOOR)
                || (!inventoryFull && tasks.contains(VillagerTask.COLLECTING_CHARCOAL))) {
            return false;
        }

        bank = BankEmployeeLookup.findContainingVillageBank(level, villager);
        if (bank == null || !bank.isVillagerDeliveriesEnabled() || !isDeliveryModeEnabled(villager)
                // The bank has reserved this smith for a golem.
                || villager.getUUID().equals(bank.getActiveGolemConstructionVillager())) {
            nextActionTick = level.getGameTime() + FAILURE_COOLDOWN;
            return false;
        }
        BankAccountData.get(level).openAccount(villager.getUUID());
        // A lumberjack's daily visit waits until it is worth the walk: a full batch to sell, or
        // bread to buy. A full inventory goes with whatever the bank will take.
        boolean salesOnly = !inventoryFull && isLumberjackDelivery(villager);
        boolean pendingDelivery = hasLiquidatableItems(level, villager, salesOnly);
        boolean pendingBreadPurchase = !inventoryFull && hasPendingBreadPurchase(level, villager);
        if (!pendingDelivery && !pendingBreadPurchase) {
            // The lumberjack may have a load worth taking later in the day.
            if (dailyCheckAvailable && !salesOnly) {
                lastDailyCheckDay = dayIndex(level);
            }
            nextActionTick = level.getGameTime() + FAILURE_COOLDOWN;
            return false;
        }

        fullInventoryTrigger = inventoryFull;
        return true;
    }

    @Override
    protected void start(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        ActiveVillagerTasks.begin(villager, this);
        finished = false;
        stalledRoutes = 0;
        closestDistanceSq = Double.MAX_VALUE;
        depositPos = BankBlock.getDepositApproachPos(bank.getBlockState(), bank.getBlockPos());
        previousDailyCheckDay = lastDailyCheckDay;
        if (fullInventoryTrigger || isDailyCheckAvailable(level, villager)) {
            lastDailyCheckDay = dayIndex(level);
        }
        task.start();
        task.advance(TaskStage.CLAIM);
        task.advance(TaskStage.MOVE);
        villager.getBrain().eraseMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
        if (!isAtBank(villager)) {
            intent.walkTo(villager, depositPos, SPEED, 0, gameTime);
        }
    }

    @Override
    protected boolean canStillUse(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        // The Brain does not stop a running behavior when its activity ends.
        return !finished
                && isEligible(villager)
                && intent.mayPublishOver(villager)
                && !bank.isRemoved()
                && bank.isVillagerDeliveriesEnabled()
                && isDeliveryModeEnabled(villager)
                && (isErrandActivity(villager) && isDaytime(level)
                        || isFinishingAtNight(level, villager));
    }

    @Override
    protected void tick(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        if (finished) {
            return;
        }
        if (isAtBank(villager)) {
            // Arrival ends the movement leg; the inventory transfer has its own outcome.
            task.routeArrived();
            intent.release(villager);
            boolean transferred = liquidateInventory(level, villager);
            boolean purchased = !fullInventoryTrigger && buyBreadIfNeeded(level, villager);
            if (transferred || purchased) {
                task.complete();
                finish(gameTime, SUCCESS_COOLDOWN);
            } else {
                task.interrupt(TaskInterruption.TARGET_INVALIDATED);
                finish(gameTime, FAILURE_COOLDOWN);
            }
            return;
        }

        switch (intent.observe(villager, gameTime)) {
            case TIMED_OUT -> {
                fail(villager, TaskInterruption.TIMEOUT, gameTime);
                return;
            }
            case ROUTE_ENDED, UNREACHABLE -> {
                // A long walk is planned in legs; only a leg that gets no closer counts.
                double distanceSq = villager.blockPosition().distSqr(depositPos);
                stalledRoutes = distanceSq < closestDistanceSq ? 0 : stalledRoutes + 1;
                closestDistanceSq = Math.min(closestDistanceSq, distanceSq);
                if (stalledRoutes >= MAX_STALLED_ROUTES) {
                    fail(villager, TaskInterruption.UNREACHABLE, gameTime);
                    return;
                }
            }
            default -> {
            }
        }
        // Republished every tick, so a stroll written in the same tick is overwritten.
        intent.walkTo(villager, depositPos, SPEED, 0, gameTime);
    }

    @Override
    protected void stop(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        ActiveVillagerTasks.end(villager, this);
        task.interrupt(stopReason(villager));
        if (task.stage() == TaskStage.SUSPEND) {
            // A visit cut short is still owed today.
            lastDailyCheckDay = previousDailyCheckDay;
        }
        intent.release(villager);
        bank = null;
        depositPos = null;
        finished = false;
    }

    private void fail(Villager villager, TaskInterruption reason, long gameTime) {
        task.interrupt(reason);
        intent.release(villager);
        finish(gameTime, FAILURE_COOLDOWN);
    }

    private void finish(long gameTime, int cooldown) {
        finished = true;
        nextActionTick = gameTime + cooldown;
    }

    /** Ignored by a visit that already ended. */
    private TaskInterruption stopReason(Villager villager) {
        if (bank.isRemoved() || !bank.isVillagerDeliveriesEnabled()
                || !isDeliveryModeEnabled(villager)) {
            return TaskInterruption.TARGET_INVALIDATED;
        }
        if (villager.isSleeping()) {
            return TaskInterruption.SLEEP;
        }
        if (villager.isTrading()) {
            return TaskInterruption.TRADE;
        }
        return villager.getBrain().isActive(Activity.PANIC)
                ? TaskInterruption.PANIC : TaskInterruption.PREEMPTED;
    }

    private boolean isEligible(Villager villager) {
        return !villager.isBaby()
                && !villager.isSleeping()
                && !villager.isTrading()
                && !isSeekingWorkstation(villager)
                && !VillagerBreedingSessions.shouldYieldCustomWork(villager);
    }

    private static boolean isErrandActivity(Villager villager) {
        return villager.getBrain().isActive(Activity.IDLE)
                || villager.getBrain().isActive(Activity.MEET)
                || villager.getBrain().isActive(Activity.WORK);
    }

    /** The schedule turns to REST at dusk, when a visit already close to the bank may still finish. */
    private boolean isFinishingAtNight(ServerLevel level, Villager villager) {
        return !isDaytime(level)
                && (isErrandActivity(villager) || villager.getBrain().isActive(Activity.REST))
                && isWithinNightSafeBankDistance(villager);
    }

    private boolean liquidateInventory(ServerLevel level, Villager villager) {
        boolean transferred = bank.depositVillagerEmeralds(level, villager) > 0;
        int logsToReserve = logsReservedForCharcoal(villager);
        int charcoalToReserve = spareCharcoalReserved(villager);
        int wheatToSell = wheatSaleQuantity(level, villager);
        int breadToSell = breadSaleQuantity(level, villager);
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack held = villager.getInventory().getItem(slot);
            if (held.isEmpty() || held.is(Items.EMERALD) || held.is(Items.EMERALD_BLOCK)
                    || !isDeliverableItem(villager, held)) {
                continue;
            }

            int transferableCount = held.getCount();
            if (held.is(ItemTags.LOGS)) {
                int protectedLogs = Math.min(transferableCount, logsToReserve);
                logsToReserve -= protectedLogs;
                transferableCount -= protectedLogs;
                if (transferableCount <= 0) {
                    continue;
                }
            }
            if (held.is(Items.CHARCOAL)) {
                int protectedCharcoal = Math.min(transferableCount, charcoalToReserve);
                charcoalToReserve -= protectedCharcoal;
                transferableCount -= protectedCharcoal;
                if (transferableCount <= 0) {
                    continue;
                }
            }

            int plannedQuantity = held.getCount();
            if (held.is(Items.WHEAT)) {
                plannedQuantity = Math.min(plannedQuantity, wheatToSell);
            } else if (held.is(Items.BREAD)) {
                plannedQuantity = Math.min(plannedQuantity, breadToSell);
            }
            if (plannedQuantity <= 0) {
                continue;
            }

            while (!held.isEmpty() && transferableCount > 0 && plannedQuantity > 0) {
                MarketItem market = findMarketItem(held);
                int capacity = bank.getItemStorageCapacity(level, held);
                if (capacity <= 0) {
                    break;
                }

                int requested = Math.min(Math.min(transferableCount, plannedQuantity), capacity);
                int quantity = requested;
                MarketTradeQuote quote = null;
                if (market != null) {
                    quote = quote(level, market, requested);
                    if (!isValidQuote(quote)) {
                        break;
                    }
                    quantity = Math.min(requested, quote.quantity());
                }
                if (quantity <= 0) {
                    break;
                }

                ItemStack offered = held.copyWithCount(quantity);
                if (!bank.storeItemInLinkedChests(level, offered)) {
                    break;
                }

                Item deliveredItem = held.getItem();
                held.shrink(quantity);
                villager.getInventory().setItem(slot, held.isEmpty() ? ItemStack.EMPTY : held);
                transferableCount -= quantity;
                plannedQuantity -= quantity;
                if (deliveredItem == Items.WHEAT) {
                    wheatToSell -= quantity;
                } else if (deliveredItem == Items.BREAD) {
                    breadToSell -= quantity;
                }
                if (quote != null) {
                    // A priced item is a sale; an unpriced item is a donation
                    // and therefore does not create an account credit.
                    BankAccountData.get(level).deposit(villager.getUUID(), quote.emeraldAmount());
                }
                bank.markInventoryChanged(level);
                transferred = true;
            }
        }
        return transferred;
    }

    private MarketItem findMarketItem(ItemStack stack) {
        for (MarketItem market : MarketRegistry.entries()) {
            Item marketItem = market.item();
            if (marketItem == stack.getItem()
                    || (BankBlockEntity.isLogMarketItem(marketItem) && stack.is(ItemTags.LOGS))
                    || (BankBlockEntity.isCoalMarketItem(marketItem) && stack.is(ItemTags.COALS))) {
                return market;
            }
        }
        return null;
    }

    private MarketTradeQuote quote(ServerLevel level, MarketItem market, int quantity) {
        MarketDemandContext context = new MarketDemandContext(
                bank.getMarketPopulation(level), bank.getMarketTarget(level, market));
        return MarketPricingEngine.quote(
                market.config(), bank.getMarketStock(level, market.item()), context,
                quantity, TradeSide.SELL);
    }

    private boolean isValidQuote(MarketTradeQuote quote) {
        return quote != null && quote.valid() && quote.quantity() > 0;
    }

    /** With {@code salesOnly}, emeralds to bank and unpriced donations do not count. */
    private boolean hasLiquidatableItems(ServerLevel level, Villager villager, boolean salesOnly) {
        if (!salesOnly && EmeraldConsolidationUtils.countEmeraldValue(villager.getInventory()) > 0
                && bank.getEmeraldStorageCapacity(level) > 0) {
            return true;
        }

        int logsToReserve = logsReservedForCharcoal(villager);
        int charcoalToReserve = spareCharcoalReserved(villager);
        int wheatToSell = wheatSaleQuantity(level, villager);
        int breadToSell = breadSaleQuantity(level, villager);
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.isEmpty() || !isDeliverableItem(villager, stack)) {
                continue;
            }

            int transferableCount = stack.getCount();
            if (stack.is(ItemTags.LOGS)) {
                int protectedLogs = Math.min(transferableCount, logsToReserve);
                logsToReserve -= protectedLogs;
                transferableCount -= protectedLogs;
            }
            if (stack.is(Items.CHARCOAL)) {
                int protectedCharcoal = Math.min(transferableCount, charcoalToReserve);
                charcoalToReserve -= protectedCharcoal;
                transferableCount -= protectedCharcoal;
            }
            if (stack.is(Items.WHEAT)) {
                transferableCount = Math.min(transferableCount, wheatToSell);
            } else if (stack.is(Items.BREAD)) {
                transferableCount = Math.min(transferableCount, breadToSell);
            }
            if (transferableCount > 0 && (!salesOnly || findMarketItem(stack) != null)
                    && hasTransferableQuantity(level, stack, transferableCount)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasTransferableQuantity(ServerLevel level, ItemStack stack, int availableQuantity) {
        int capacity = bank.getItemStorageCapacity(level, stack);
        if (capacity <= 0) {
            return false;
        }

        MarketItem market = findMarketItem(stack);
        if (market == null) {
            return true;
        }

        int requested = Math.min(availableQuantity, capacity);
        return isValidQuote(quote(level, market, requested));
    }

    private int logsReservedForCharcoal(Villager villager) {
        if (!isLumberjackDelivery(villager)) {
            return 0;
        }
        LumberjackProductionAttachment production = villager.getData(
                EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION);
        return CharcoalProductionPolicy.logsReservedForNextBatch(production.getCharcoalQuota(),
                countInventoryItem(villager, ItemTags.LOGS), countInventoryItem(villager, Items.CHARCOAL));
    }

    private int spareCharcoalReserved(Villager villager) {
        return isLumberjackDelivery(villager) ? CharcoalProductionPolicy.SPARE_CHARCOAL : 0;
    }

    private int countInventoryItem(Villager villager, net.minecraft.tags.TagKey<Item> tag) {
        int count = 0;
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.is(tag)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private int countInventoryItem(Villager villager, Item item) {
        int count = 0;
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.is(item)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private boolean isDeliveryModeEnabled(Villager villager) {
        return bank != null && (hasEmeralds(villager)
                || bank.isRandomDeliveriesEnabled()
                || bank.isBreadDeliveriesEnabled() || isLumberjackDelivery(villager));
    }

    private boolean hasEmeralds(Villager villager) {
        return EmeraldConsolidationUtils.countEmeraldValue(villager.getInventory()) > 0;
    }

    private boolean isLumberjackDelivery(Villager villager) {
        return bank != null
                && villager.getVillagerData().getProfession() == ECAPVillagerProfessions.LUMBERJACK.get()
                && bank.isLumberjackDeliveriesEnabled();
    }

    private boolean isDeliverableItem(Villager villager, ItemStack stack) {
        if (bank == null
                || stack.is(Items.EMERALD)
                || stack.is(Items.EMERALD_BLOCK)
                || (stack.is(net.minecraft.world.item.Items.BREAD)
                && !bank.isBreadDeliveriesEnabled())) {
            return false;
        }
        // Bread and surplus farmer wheat are daily bank outputs even though
        // the general inventory policy protects food and farmer inputs.
        boolean dailyBankSale = (stack.is(Items.BREAD) && bank.isBreadDeliveriesEnabled())
                || (stack.is(Items.WHEAT)
                && bank.isRandomDeliveriesEnabled()
                && villager.getVillagerData().getProfession() == VillagerProfession.FARMER);
        if (!dailyBankSale && VillagerInventoryPolicy.isReservedForVillager(villager, stack)) {
            return false;
        }
        if (bank.isRandomDeliveriesEnabled()) {
            return true;
        }
        if (stack.is(Items.BREAD)) {
            return bank.isBreadDeliveriesEnabled();
        }
        return isLumberjackDelivery(villager)
                && (stack.is(ItemTags.LOGS) || stack.is(ItemTags.COALS) || stack.is(Items.STICK));
    }

    private boolean hasPendingBreadPurchase(ServerLevel level, Villager villager) {
        if (bank == null || !bank.isBreadDeliveriesEnabled()) {
            return false;
        }
        int currentBread = countInventoryItem(villager, Items.BREAD);
        int purchaseQuantity = BankTargets.breadPurchaseQuantity(currentBread, bank.getFoodDays());
        if (purchaseQuantity <= 0 || bank.getMarketStock(level, Items.BREAD)
                < breadVillageReserve(level)) {
            return false;
        }
        int quantity = Math.min(purchaseQuantity,
                bank.getMarketStock(level, Items.BREAD) - breadVillageReserve(level));
        quantity = Math.min(quantity, breadStorageCapacity(villager));
        return isValidQuote(quote(level, Items.BREAD, quantity, TradeSide.BUY));
    }

    private boolean buyBreadIfNeeded(ServerLevel level, Villager villager) {
        if (!hasPendingBreadPurchase(level, villager)) {
            return false;
        }
        int currentBread = countInventoryItem(villager, Items.BREAD);
        int requestedQuantity = BankTargets.breadPurchaseQuantity(currentBread, bank.getFoodDays());
        int quantity = Math.min(requestedQuantity,
                bank.getMarketStock(level, Items.BREAD) - breadVillageReserve(level));
        quantity = Math.min(quantity, breadStorageCapacity(villager));
        MarketTradeQuote quote = quote(level, Items.BREAD, quantity, TradeSide.BUY);
        if (!isValidQuote(quote)) {
            return false;
        }

        ItemStack bread = bank.withdrawExactItem(level, Items.BREAD, quote.quantity());
        if (bread.isEmpty() || bread.getCount() != quote.quantity()) {
            if (!bread.isEmpty() && !bank.storeItemInLinkedChests(level, bread)) {
                com.orangevillager61.emeraldcapitalism.util.EntityDropUtils.spawn(villager, level, bread);
            }
            return false;
        }

        ItemStack[] inventoryBeforePurchase = snapshotInventory(villager);
        ItemStack remainder = villager.getInventory().addItem(bread);
        if (!remainder.isEmpty()) {
            restoreInventory(villager, inventoryBeforePurchase);
            if (!bank.storeItemInLinkedChests(level, bread)) {
                com.orangevillager61.emeraldcapitalism.util.EntityDropUtils.spawn(villager, level, bread);
            }
            return false;
        }

        BankAccountData.get(level).withdraw(villager.getUUID(), quote.emeraldAmount());
        bank.markInventoryChanged(level);
        return true;
    }

    private ItemStack[] snapshotInventory(Villager villager) {
        ItemStack[] contents = new ItemStack[villager.getInventory().getContainerSize()];
        for (int slot = 0; slot < contents.length; slot++) {
            contents[slot] = villager.getInventory().getItem(slot).copy();
        }
        return contents;
    }

    private void restoreInventory(Villager villager, ItemStack[] contents) {
        for (int slot = 0; slot < contents.length; slot++) {
            villager.getInventory().setItem(slot, contents[slot].copy());
        }
        villager.getInventory().setChanged();
    }

    private MarketTradeQuote quote(ServerLevel level, Item item, int quantity, TradeSide side) {
        if (quantity <= 0) {
            return null;
        }
        MarketItem market = findMarketItem(new ItemStack(item));
        if (market == null) {
            return null;
        }
        MarketDemandContext context = new MarketDemandContext(
                bank.getMarketPopulation(level), bank.getMarketTarget(level, market));
        return MarketPricingEngine.quote(
                market.config(), bank.getMarketStock(level, market.item()), context,
                quantity, side);
    }

    private int breadSaleQuantity(ServerLevel level, Villager villager) {
        if (bank == null || !bank.isBreadDeliveriesEnabled()) {
            return 0;
        }
        int available = BankTargets.breadSaleQuantity(
                countInventoryItem(villager, Items.BREAD), bank.getFoodDays());
        return Math.min(available,
                bank.getItemStorageCapacity(level, new ItemStack(Items.BREAD, available)));
    }

    private int wheatSaleQuantity(ServerLevel level, Villager villager) {
        if (bank == null || !bank.isRandomDeliveriesEnabled()
                || villager.getVillagerData().getProfession() != VillagerProfession.FARMER) {
            return 0;
        }
        int available = BankTargets.wheatSaleQuantity(countInventoryItem(villager, Items.WHEAT));
        if (available <= 0) {
            return 0;
        }
        int capacity = bank.getItemStorageCapacity(level, new ItemStack(Items.WHEAT, available));
        return Math.min(available, capacity) / BankTargets.WHEAT_TRADE_BATCH
                * BankTargets.WHEAT_TRADE_BATCH;
    }

    private int breadVillageReserve(ServerLevel level) {
        return BankTargets.breadTarget(bank.getMarketPopulation(level), bank.getFoodDays());
    }

    private int breadStorageCapacity(Villager villager) {
        int capacity = 0;
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.isEmpty()) {
                capacity += Items.BREAD.getDefaultMaxStackSize();
            } else if (stack.is(Items.BREAD)) {
                capacity += stack.getMaxStackSize() - stack.getCount();
            }
        }
        return capacity;
    }

    private boolean isInventoryFull(Villager villager) {
        // A partially filled stack still occupies a slot and can block a
        // different pickup, which is the condition this cleanup task repairs.
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Vanilla rewrites {@code WALK_TARGET} every tick while a villager heads for a potential
     * job site, so a bank visit running alongside it turns the villager back and forth.
     */
    private static boolean isSeekingWorkstation(Villager villager) {
        return villager.getBrain().hasMemoryValue(MemoryModuleType.POTENTIAL_JOB_SITE);
    }

    private boolean isAtBank(Villager villager) {
        return BankBlock.isAtDepositApproach(
                bank.getBlockState(), bank.getBlockPos(), villager.position());
    }

    private boolean isDailyCheckAvailable(ServerLevel level, Villager villager) {
        long timeOfDay = Math.floorMod(level.getDayTime(), DAY_LENGTH_TICKS);
        return timeOfDay < DAY_END_TICK
                && dayIndex(level) != lastDailyCheckDay
                && timeOfDay >= DAILY_CHECK_START_TICK
                + Math.floorMod(villager.getUUID().getLeastSignificantBits(), DAILY_CHECK_SPAN_TICKS);
    }

    private static boolean isDaytime(ServerLevel level) {
        return Math.floorMod(level.getDayTime(), DAY_LENGTH_TICKS) < DAY_END_TICK;
    }

    private static long dayIndex(ServerLevel level) {
        return Math.floorDiv(level.getDayTime(), DAY_LENGTH_TICKS);
    }

    private boolean isWithinNightSafeBankDistance(Villager villager) {
        BlockPos bankPos = bank.getBlockPos();
        double deltaX = villager.getX() - (bankPos.getX() + 0.5D);
        double deltaZ = villager.getZ() - (bankPos.getZ() + 0.5D);
        return deltaX * deltaX + deltaZ * deltaZ
                <= NIGHT_SAFE_BANK_DISTANCE * NIGHT_SAFE_BANK_DISTANCE;
    }
}
