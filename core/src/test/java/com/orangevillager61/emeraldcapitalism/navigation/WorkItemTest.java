package com.orangevillager61.emeraldcapitalism.navigation;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkItemTest {

    /** Same packing as {@code BlockPos.asLong()}. */
    private static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFFL);
    }

    @Test
    void positionsUnpackFromTheBlockPosLayoutIncludingNegatives() {
        long packed = pack(-17, -60, 33);
        assertEquals(-17, WorkItem.blockX(packed));
        assertEquals(-60, WorkItem.blockY(packed));
        assertEquals(33, WorkItem.blockZ(packed));
        WorkItem item = new WorkItem(WorkItem.Kind.MATURE_CROP, packed);
        assertEquals(-2, item.chunkX());
        assertEquals(2, item.chunkZ());
    }

    @Test
    void theThreeKindsAreDistinctItemsAtOnePosition() {
        WorkItemInventory inventory = new WorkItemInventory();
        long target = pack(4, 64, 4);
        assertTrue(inventory.add(new WorkItem(WorkItem.Kind.MATURE_CROP, target)));
        assertTrue(inventory.add(new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, target)));
        assertTrue(inventory.add(new WorkItem(WorkItem.Kind.FARMLAND_REPAIR, target)));
        assertEquals(3, inventory.size());
        assertEquals(1, inventory.count(WorkItem.Kind.ATTACHED_PUMPKIN));
    }

    @Test
    void aSecondSightingOfTheSameItemLeavesOneItem() {
        WorkItemInventory inventory = new WorkItemInventory();
        WorkItem pumpkin = new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, pack(9, 70, 9));
        assertTrue(inventory.add(pumpkin));
        assertFalse(inventory.add(new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, pack(9, 70, 9))));
        assertEquals(1, inventory.size());
        assertTrue(inventory.remove(pumpkin));
        assertFalse(inventory.remove(pumpkin));
        assertEquals(0, inventory.size());
    }

    @Test
    void itemsAreGroupedByChunkAlignedCell() {
        WorkItemInventory inventory = new WorkItemInventory();
        inventory.add(new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, pack(1, 64, 1)));
        inventory.add(new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, pack(15, 64, 15)));
        inventory.add(new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, pack(16, 64, 0)));
        assertEquals(2, inventory.inCell(WorkItem.Kind.ATTACHED_PUMPKIN, 0, 0).size());
        assertEquals(1, inventory.inCell(WorkItem.Kind.ATTACHED_PUMPKIN, 1, 0).size());
        assertTrue(inventory.inCell(WorkItem.Kind.MATURE_CROP, 0, 0).isEmpty());
        assertEquals(3, inventory.all(WorkItem.Kind.ATTACHED_PUMPKIN).size());
    }

    @Test
    void claimKeysCarryVillageFarmerProfessionKindAndTarget() {
        UUID village = UUID.randomUUID();
        UUID otherVillage = UUID.randomUUID();
        WorkItem pumpkin = new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, pack(3, 64, 3));
        ClaimLedger.Key key = pumpkin.claimKey(village);
        assertEquals("farmer", key.profession());
        assertEquals(ClaimLedger.Kind.ATTACHED_PUMPKIN, key.kind());
        assertNotEquals(key, pumpkin.claimKey(otherVillage));
        assertNotEquals(key, new WorkItem(WorkItem.Kind.MATURE_CROP, pack(3, 64, 3)).claimKey(village));

        ClaimLedger ledger = new ClaimLedger();
        assertTrue(ledger.tryClaim(key, UUID.randomUUID()).isPresent());
        assertTrue(ledger.tryClaim(key, UUID.randomUUID()).isEmpty());
        assertTrue(ledger.tryClaim(pumpkin.claimKey(otherVillage), UUID.randomUUID()).isPresent());
    }

    @Test
    void nullsAreRejected() {
        assertThrows(NullPointerException.class, () -> new WorkItem(null, 0L));
        assertThrows(NullPointerException.class, () -> new WorkItemInventory().add(null));
    }
}
