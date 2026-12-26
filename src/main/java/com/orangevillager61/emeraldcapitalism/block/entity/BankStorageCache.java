package com.orangevillager61.emeraldcapitalism.block.entity;

import com.orangevillager61.emeraldcapitalism.registry.ECAPItems;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Transient cache of what a Bank's linked storage holds: the chest positions with their
 * content snapshots, the aggregate totals built from them, and the capacity memo.
 * Nothing here is persisted. {@link BankBlockEntity} owns the world access that fills it.
 */
final class BankStorageCache {

    /** Bounds distinct item-component templates retained by the capacity memo. */
    private static final int MAX_CAPACITY_CACHE_ENTRIES = 64;

    /** Insertion order is the "registration order" for chest deposit. */
    private final LinkedHashSet<BlockPos> chestPositions = new LinkedHashSet<>();
    private final Set<BlockPos> chestPositionsView = Collections.unmodifiableSet(chestPositions);
    private final Map<BlockPos, EmeraldChestBlockEntity.StoredCounts> chestSnapshots = new HashMap<>();
    /** Item-level chest totals used by AI and market queries without rescanning slots. */
    private final Map<Item, Integer> chestItemTotals = new HashMap<>();
    private int chestLogCount;
    private int chestCoalCount;
    private int chestEmeraldValue;
    private long inventoryRevision;
    private long capacityCacheRevision = Long.MIN_VALUE;
    private final List<CapacityCacheEntry> capacityCache = new ArrayList<>();

    private int totalEmeraldCount;
    private int totalEmeraldBlockCount;
    private int totalEmeraldOreCount;
    private int totalPumpkinCount;
    private int totalWheatCount;
    private int totalBreadCount;
    private int totalCoalCount;
    private int totalEmeraldGreenDyeCount;
    /** Plank-equivalent stock: one log contributes four planks. */
    private int totalPlankCount;
    /** Number of aggregate inventory refreshes, exposed for bounded performance diagnostics. */
    private long refreshCount;

    /** True when aggregate totals need one event-batched refresh. */
    private boolean totalsDirty = true;
    /** True when a chest content/structure change invalidates capacity answers. */
    private boolean chestStorageDirty = true;

    /** Returns an unmodifiable, insertion-ordered view of the cached chest positions. */
    Set<BlockPos> chestPositions() {
        return chestPositionsView;
    }

    /** Adds a chest, or replaces the snapshot of one already cached. */
    void putChest(BlockPos immutablePos, EmeraldChestBlockEntity.StoredCounts counts) {
        chestPositions.add(immutablePos);
        chestSnapshots.put(immutablePos, counts);
    }

    boolean removeChestsIf(Predicate<BlockPos> gone) {
        return chestPositions.removeIf(pos -> {
            if (!gone.test(pos)) {
                return false;
            }
            chestSnapshots.remove(pos);
            return true;
        });
    }

    /** Drops the cached chests; totals keep their values until the next rebuild. */
    void clearChests() {
        chestPositions.clear();
        chestSnapshots.clear();
    }

    /** Clears the chests and aggregate totals after the block entity is loaded. */
    void resetAfterLoad() {
        clearChests();
        totalEmeraldCount = 0;
        totalEmeraldBlockCount = 0;
        totalEmeraldOreCount = 0;
        totalPumpkinCount = 0;
        totalWheatCount = 0;
        totalBreadCount = 0;
        totalCoalCount = 0;
        totalEmeraldGreenDyeCount = 0;
        totalPlankCount = 0;
    }

    /** Records a chest content or structure change, which also invalidates capacity answers. */
    void markChestStorageDirty() {
        chestStorageDirty = true;
        totalsDirty = true;
    }

    void markTotalsDirty() {
        totalsDirty = true;
    }

    boolean totalsDirty() {
        return totalsDirty;
    }

    boolean chestStorageDirty() {
        return chestStorageDirty;
    }

    /**
     * Rebuilds aggregate totals from the chest snapshots and the processor's live slots.
     * Processor-only updates do not invalidate chest capacity answers, so they can use
     * {@code invalidateCapacity=false}.
     *
     * @return {@code true} if any aggregate total changed
     */
    boolean rebuild(@Nullable EmeraldOreProcessorBlockEntity processor, boolean invalidateCapacity) {
        refreshCount++;
        if (invalidateCapacity) {
            inventoryRevision++;
            capacityCache.clear();
            capacityCacheRevision = inventoryRevision;
            chestStorageDirty = false;
        }
        totalsDirty = false;
        chestItemTotals.clear();
        chestLogCount = 0;
        chestCoalCount = 0;
        chestEmeraldValue = 0;

        InventoryTotals totals = new InventoryTotals();
        for (EmeraldChestBlockEntity.StoredCounts counts : chestSnapshots.values()) {
            totals.add(counts);
            chestEmeraldValue = Math.addExact(chestEmeraldValue, counts.emeraldValue());
            chestLogCount = Math.addExact(chestLogCount, counts.logs());
            chestCoalCount = Math.addExact(chestCoalCount, counts.coal());
            for (Map.Entry<Item, Integer> entry : counts.itemCounts().entrySet()) {
                chestItemTotals.merge(entry.getKey(), entry.getValue(), Math::addExact);
            }
        }
        if (processor != null) {
            for (int slot = 0; slot < processor.getContainerSize(); slot++) {
                totals.add(processor.getItem(slot));
            }
        }
        if (totals.emeraldValue == totalEmeraldCount && totals.emeraldBlocks == totalEmeraldBlockCount
                && totals.emeraldOre == totalEmeraldOreCount
                && totals.pumpkins == totalPumpkinCount && totals.wheat == totalWheatCount
                && totals.bread == totalBreadCount && totals.coal == totalCoalCount
                && totals.emeraldGreenDye == totalEmeraldGreenDyeCount
                && totals.plankEquivalent == totalPlankCount) {
            return false;
        }
        totalEmeraldCount = totals.emeraldValue;
        totalEmeraldBlockCount = totals.emeraldBlocks;
        totalEmeraldOreCount = totals.emeraldOre;
        totalPumpkinCount = totals.pumpkins;
        totalWheatCount = totals.wheat;
        totalBreadCount = totals.bread;
        totalCoalCount = totals.coal;
        totalEmeraldGreenDyeCount = totals.emeraldGreenDye;
        totalPlankCount = totals.plankEquivalent;
        return true;
    }

    /** Returns the memoized free space for this stack type, or {@code null} if not known. */
    @Nullable
    Integer cachedCapacity(ItemStack template) {
        if (capacityCacheRevision != inventoryRevision) {
            capacityCache.clear();
            capacityCacheRevision = inventoryRevision;
        }
        for (CapacityCacheEntry entry : capacityCache) {
            if (ItemStack.isSameItemSameComponents(entry.template(), template)) {
                return entry.capacity();
            }
        }
        return null;
    }

    void rememberCapacity(ItemStack template, int capacity) {
        if (capacityCache.size() < MAX_CAPACITY_CACHE_ENTRIES) {
            capacityCache.add(new CapacityCacheEntry(template.copy(), capacity));
        }
    }

    int chestItemStock(Item item) {
        return chestItemTotals.getOrDefault(item, 0);
    }

    int chestLogCount() {
        return chestLogCount;
    }

    int chestCoalCount() {
        return chestCoalCount;
    }

    int chestEmeraldValue() {
        return chestEmeraldValue;
    }

    int totalEmeraldCount() {
        return totalEmeraldCount;
    }

    int totalEmeraldBlockCount() {
        return totalEmeraldBlockCount;
    }

    int totalEmeraldOreCount() {
        return totalEmeraldOreCount;
    }

    int totalPumpkinCount() {
        return totalPumpkinCount;
    }

    int totalWheatCount() {
        return totalWheatCount;
    }

    int totalBreadCount() {
        return totalBreadCount;
    }

    int totalCoalCount() {
        return totalCoalCount;
    }

    int totalEmeraldGreenDyeCount() {
        return totalEmeraldGreenDyeCount;
    }

    int totalPlankCount() {
        return totalPlankCount;
    }

    long refreshCount() {
        return refreshCount;
    }

    private record CapacityCacheEntry(ItemStack template, int capacity) {
    }

    /** Mutable accumulator used to combine chest snapshots with processor slots. */
    private static final class InventoryTotals {
        private int emeraldValue;
        private int emeraldBlocks;
        private int emeraldOre;
        private int pumpkins;
        private int wheat;
        private int bread;
        private int coal;
        private int emeraldGreenDye;
        private int plankEquivalent;

        private void add(EmeraldChestBlockEntity.StoredCounts counts) {
            emeraldValue += counts.emeraldValue();
            emeraldBlocks += counts.emeraldBlocks();
            emeraldOre += counts.emeraldOre();
            pumpkins += counts.pumpkins();
            wheat += counts.wheat();
            bread += counts.bread();
            coal += counts.coal();
            emeraldGreenDye += counts.emeraldGreenDye();
            plankEquivalent += counts.plankEquivalent();
        }

        private void add(ItemStack stack) {
            int count = stack.getCount();
            if (stack.is(Items.EMERALD)) {
                emeraldValue += count;
            } else if (stack.is(Items.EMERALD_BLOCK)) {
                emeraldBlocks += count;
                emeraldValue += count * 9;
            } else if (stack.is(Items.EMERALD_ORE) || stack.is(Items.DEEPSLATE_EMERALD_ORE)) {
                emeraldOre += count;
            }
            if (stack.is(Items.PUMPKIN)) pumpkins += count;
            if (stack.is(Items.WHEAT)) wheat += count;
            if (stack.is(Items.BREAD)) bread += count;
            if (stack.is(ItemTags.COALS)) coal += count;
            if (stack.is(ECAPItems.EMERALD_GREEN_DYE.get())) emeraldGreenDye += count;
            if (stack.is(ItemTags.PLANKS)) plankEquivalent += count;
            if (stack.is(ItemTags.LOGS)) plankEquivalent += count * 4;
        }
    }
}
