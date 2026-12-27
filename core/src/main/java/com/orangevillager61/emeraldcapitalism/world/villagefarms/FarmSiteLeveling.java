package com.orangevillager61.emeraldcapitalism.world.villagefarms;

import java.util.Arrays;

/**
 * How high an outskirt farm's flat platform sits over uneven ground, and how the ground
 * around it is graded. The platform stays near the top of the ground under it, so a farm
 * mostly raises low spots, and the surroundings slope to it one block per block.
 */
public final class FarmSiteLeveling {
    /** Deepest cut below natural ground that leveling a farm may make. */
    public static final int MAX_CUT = 2;
    /** Largest height difference across a footprint that a farm may be built on. */
    public static final int MAX_RELIEF = 6;
    /** Highest the ground beside a farm may stand above its platform. */
    public static final int MAX_WALL = 4;
    /** The relief limit used only to give a village its minimum number of farms. */
    public static final int FALLBACK_RELIEF = 10;
    /** The wall limit used only to give a village its minimum number of farms. */
    public static final int FALLBACK_WALL = 8;
    /** How far out from a farm the ground is graded; enough to slope down the deepest fill or wall. */
    public static final int GRADE_RADIUS = 8;

    private FarmSiteLeveling() {
    }

    /**
     * The height a column beside a farm is graded to: its own ground, limited to one
     * block of rise or fall from the platform for each block of distance from the farm.
     *
     * @param distance horizontal distance from the farm footprint, at least 1
     */
    public static int gradedHeight(int groundHeight, int platformY, int distance) {
        return Math.max(platformY - distance, Math.min(platformY + distance, groundHeight));
    }

    /**
     * The platform height for a footprint: its median ground height, raised as far
     * as needed to cut no more than {@link #MAX_CUT} into the highest column.
     *
     * @param groundHeights ground height of every footprint column; not empty
     */
    public static int platformY(int[] groundHeights) {
        int[] sorted = groundHeights.clone();
        Arrays.sort(sorted);
        return Math.max(sorted[sorted.length / 2], sorted[sorted.length - 1] - MAX_CUT);
    }
}
