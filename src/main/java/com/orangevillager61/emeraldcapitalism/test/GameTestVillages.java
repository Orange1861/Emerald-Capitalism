package com.orangevillager61.emeraldcapitalism.test;

import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.AABB;

/**
 * Village records outlive the GameTest that made them, and a bank-backed one wins every lookup it
 * covers. A fixture village must therefore stay close to its own test structure, or be removed
 * before its test succeeds when the test needs it to be larger or scans it (a scan widens the bounds).
 */
public final class GameTestVillages {

    /** Test structures are at least five blocks apart, so this margin never reaches a neighbor. */
    private static final double MARGIN = 2.0D;

    private GameTestVillages() {
    }

    /** Cuts the horizontal extent of fixture village bounds back to this test's structure and margin. */
    public static AABB withinTest(GameTestHelper helper, AABB bounds) {
        AABB test = helper.getBounds().inflate(MARGIN, 0.0D, MARGIN);
        return bounds.intersect(new AABB(test.minX, bounds.minY, test.minZ, test.maxX, bounds.maxY, test.maxZ));
    }
}
