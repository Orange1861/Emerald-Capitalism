package com.orangevillager61.emeraldcapitalism.world.forestry;

/** Scheduling rules for the lumberjack's resumable tree search. */
public final class TreeSearchPlan {

    private TreeSearchPlan() {
    }

    /**
     * Positions of a vertical scan column left in the same 16-block section after {@code y}, so a
     * section that cannot hold a log is passed over without spending scan budget on each position.
     *
     * @param y                 world height of the position just rejected
     * @param remainingInColumn positions of the column above {@code y}
     */
    public static int positionsLeftInSection(int y, int remainingInColumn) {
        return Math.max(0, Math.min(15 - Math.floorMod(y, 16), remainingInColumn));
    }

    /**
     * Ticks to wait after a completed search found no tree. A wider radius is searched at once;
     * only a lumberjack that has searched the widest radius rests.
     */
    public static int delayAfterEmptySearch(int searchedRange, int maxRange, int restTicks) {
        return searchedRange >= maxRange ? restTicks : 1;
    }
}
