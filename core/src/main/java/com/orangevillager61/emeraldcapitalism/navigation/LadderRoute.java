package com.orangevillager61.emeraldcapitalism.navigation;

import java.util.Optional;

/**
 * Reads the next climb out of a planned route: a run of consecutive nodes in one column that
 * changes height on climbable blocks, and the node where the route leaves it.
 */
public final class LadderRoute {

    /** The nodes of a route, in travel order. */
    public interface Nodes {
        int count();

        int x(int index);

        int y(int index);

        int z(int index);
    }

    /** Whether the block at a position can be climbed. */
    public interface Climbable {
        boolean test(int x, int y, int z);
    }

    /**
     * One climb.
     *
     * @param x          column of the climb
     * @param z          column of the climb
     * @param firstIndex first node in the column
     * @param lastIndex  last node in the column
     * @param rungY      height of a climbable block in the column, for claiming the ladder segment
     * @param targetY    height to climb to before leaving the column
     * @param exitIndex  node beside the column the route continues to, or -1 if it names none
     */
    public record Climb(int x, int z, int firstIndex, int lastIndex, int rungY, int targetY, int exitIndex) {
    }

    private LadderRoute() {
    }

    /**
     * The first climb at or after the node before {@code nextIndex}; the route's follower may
     * already have passed the climb's first node.
     */
    public static Optional<Climb> nextClimb(Nodes nodes, int nextIndex, Climbable climbable) {
        int count = nodes.count();
        for (int index = Math.max(0, nextIndex - 1); index + 1 < count; index++) {
            if (!sameColumn(nodes, index, index + 1) || nodes.y(index) == nodes.y(index + 1)) {
                continue;
            }
            int rungY;
            if (climbable.test(nodes.x(index), nodes.y(index), nodes.z(index))) {
                rungY = nodes.y(index);
            } else if (climbable.test(nodes.x(index), nodes.y(index + 1), nodes.z(index))) {
                rungY = nodes.y(index + 1);
            } else {
                continue;
            }
            int direction = Integer.signum(nodes.y(index + 1) - nodes.y(index));
            int last = index + 1;
            while (last + 1 < count && sameColumn(nodes, last, last + 1)
                    && Integer.signum(nodes.y(last + 1) - nodes.y(last)) == direction) {
                last++;
            }
            int endY = nodes.y(last);
            int exit = last + 1;
            if (exit < count && besideAndLevel(nodes, last, exit)) {
                // A route that steps up off the column is left at the higher height.
                return Optional.of(new Climb(nodes.x(index), nodes.z(index), index, last, rungY,
                        Math.max(endY, nodes.y(exit)), exit));
            }
            return Optional.of(new Climb(nodes.x(index), nodes.z(index), index, last, rungY, endY, -1));
        }
        return Optional.empty();
    }

    private static boolean sameColumn(Nodes nodes, int first, int second) {
        return nodes.x(first) == nodes.x(second) && nodes.z(first) == nodes.z(second);
    }

    private static boolean besideAndLevel(Nodes nodes, int from, int to) {
        return Math.abs(nodes.x(to) - nodes.x(from)) + Math.abs(nodes.z(to) - nodes.z(from)) == 1
                && Math.abs(nodes.y(to) - nodes.y(from)) <= 1;
    }
}
