package com.orangevillager61.emeraldcapitalism.world.villagefarms;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FarmSiteLevelingTest {
    @Test
    void flatGroundKeepsItsHeight() {
        assertEquals(64, FarmSiteLeveling.platformY(new int[]{64, 64, 64, 64}));
    }

    @Test
    void highColumnsRaiseThePlatformSoTheCutStaysShallow() {
        assertEquals(65, FarmSiteLeveling.platformY(new int[]{64, 64, 64, 67}));
    }

    @Test
    void lowColumnsDoNotLowerThePlatform() {
        assertEquals(64, FarmSiteLeveling.platformY(new int[]{61, 64, 64, 64}));
    }

    @Test
    void gradingSlopesOneBlockPerBlockTowardThePlatform() {
        assertEquals(65, FarmSiteLeveling.gradedHeight(72, 64, 1));
        assertEquals(67, FarmSiteLeveling.gradedHeight(72, 64, 3));
        assertEquals(61, FarmSiteLeveling.gradedHeight(50, 64, 3));
    }

    @Test
    void gradingLeavesGroundAlreadyWithinTheSlope() {
        assertEquals(65, FarmSiteLeveling.gradedHeight(65, 64, 1));
        assertEquals(60, FarmSiteLeveling.gradedHeight(60, 64, 8));
    }

    @Test
    void leavesTheCallersHeightsInOrder() {
        int[] heights = {70, -61, 5};
        FarmSiteLeveling.platformY(heights);
        assertArrayEquals(new int[]{70, -61, 5}, heights);
    }

    @Test
    void rejectsAnEmptyFootprint() {
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> FarmSiteLeveling.platformY(new int[0]));
    }
}
