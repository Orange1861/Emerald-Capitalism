package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.util.VillagerBreedingSessions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import javax.annotation.Nonnull;
import java.util.Map;

/**
 * Turns every complete three-wheat set in the farmer's own inventory into bread, in the farmer's
 * WORK package. The conversion is instant and moves nothing: it needs no route, so it asks the
 * Brain for no memory and never touches the walk target.
 *
 * <p>Caller: {@code VillagerGoalPackageIntegration#addWorkBehaviors}. Each completed pass runs
 * the conversion once in {@code start} and ends at once; a check every {@link #CHECK_TICKS} ticks
 * keeps the inventory scan off every tick.
 */
public final class FarmerBreadBehavior extends Behavior<Villager> {

    /** Between the village work behavior (1) and vanilla's job-site walker (2) and gate (5). */
    public static final int PRIORITY = 3;

    private static final int WHEAT_PER_BREAD = 3;
    private static final int CHECK_TICKS = 20;

    private long nextCheckTick;

    public FarmerBreadBehavior() {
        super(Map.of(), 1, 1);
    }

    @Override
    protected boolean checkExtraStartConditions(@Nonnull ServerLevel level, @Nonnull Villager farmer) {
        long gameTime = level.getGameTime();
        if (gameTime < nextCheckTick) {
            return false;
        }
        nextCheckTick = gameTime + CHECK_TICKS;
        return farmer.getVillagerData().getProfession() == VillagerProfession.FARMER
                && !farmer.isBaby()
                && !farmer.isSleeping()
                && !farmer.isTrading()
                && !VillagerBreedingSessions.shouldYieldCustomWork(farmer)
                && wheatCount(farmer) >= WHEAT_PER_BREAD
                && breadCapacity(farmer) > 0;
    }

    @Override
    protected void start(@Nonnull ServerLevel level, @Nonnull Villager farmer, long gameTime) {
        int breadCount = Math.min(wheatCount(farmer) / WHEAT_PER_BREAD, breadCapacity(farmer));
        if (breadCount <= 0) {
            return;
        }
        removeWheat(farmer, breadCount * WHEAT_PER_BREAD);
        ItemStack remainder = farmer.getInventory().addItem(new ItemStack(Items.BREAD, breadCount));
        if (!remainder.isEmpty()) {
            // Capacity was preflighted; restore the input if the insertion still came up short.
            farmer.getInventory().addItem(new ItemStack(Items.WHEAT, WHEAT_PER_BREAD * remainder.getCount()));
        }
    }

    @Override
    protected boolean canStillUse(@Nonnull ServerLevel level, @Nonnull Villager farmer, long gameTime) {
        return false;
    }

    private static int wheatCount(Villager farmer) {
        int count = 0;
        for (int slot = 0; slot < farmer.getInventory().getContainerSize(); slot++) {
            ItemStack stack = farmer.getInventory().getItem(slot);
            if (stack.is(Items.WHEAT)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private static int breadCapacity(Villager farmer) {
        int capacity = 0;
        for (int slot = 0; slot < farmer.getInventory().getContainerSize(); slot++) {
            ItemStack stack = farmer.getInventory().getItem(slot);
            if (stack.isEmpty()) {
                capacity += Items.BREAD.getDefaultMaxStackSize();
            } else if (stack.is(Items.BREAD)) {
                capacity += stack.getMaxStackSize() - stack.getCount();
            }
        }
        return capacity;
    }

    private static void removeWheat(Villager farmer, int amount) {
        int remaining = amount;
        for (int slot = 0; slot < farmer.getInventory().getContainerSize() && remaining > 0; slot++) {
            ItemStack stack = farmer.getInventory().getItem(slot);
            if (!stack.is(Items.WHEAT)) {
                continue;
            }
            int removed = Math.min(remaining, stack.getCount());
            stack.shrink(removed);
            remaining -= removed;
            if (stack.isEmpty()) {
                farmer.getInventory().setItem(slot, ItemStack.EMPTY);
            }
        }
    }
}
