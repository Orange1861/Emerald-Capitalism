package com.orangevillager61.emeraldcapitalism.navigation;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LadderRouteTest {

    /** A ladder filling heights 1 to 5 of the column at x 1, z 0. */
    private static final LadderRoute.Climbable LADDER = (x, y, z) -> x == 1 && z == 0 && y >= 1 && y <= 5;

    private static LadderRoute.Nodes route(int[]... nodes) {
        return new LadderRoute.Nodes() {
            @Override
            public int count() {
                return nodes.length;
            }

            @Override
            public int x(int index) {
                return nodes[index][0];
            }

            @Override
            public int y(int index) {
                return nodes[index][1];
            }

            @Override
            public int z(int index) {
                return nodes[index][2];
            }
        };
    }

    private static int[] node(int x, int y, int z) {
        return new int[] {x, y, z};
    }

    private static Optional<LadderRoute.Climb> read(LadderRoute.Nodes nodes, int nextIndex) {
        return LadderRoute.nextClimb(nodes, nextIndex, LADDER);
    }

    @Test
    void aRouteThatLeavesPartwayDownStopsAtThatHeight() {
        LadderRoute.Nodes nodes = route(node(2, 5, 1), node(2, 4, 0), node(1, 4, 0), node(1, 3, 0),
                node(1, 2, 0), node(1, 2, 1));
        assertEquals(new LadderRoute.Climb(1, 0, 2, 4, 4, 2, 5), read(nodes, 0).orElseThrow());
    }

    @Test
    void aRouteThatStepsUpOffTheLadderClimbsToTheHigherNode() {
        LadderRoute.Nodes nodes = route(node(1, 1, 0), node(1, 2, 0), node(1, 3, 0), node(1, 4, 0),
                node(1, 5, 1), node(2, 5, 2));
        assertEquals(new LadderRoute.Climb(1, 0, 0, 3, 1, 5, 4), read(nodes, 0).orElseThrow());
    }

    @Test
    void aStepDownOffTheLadderIsStillLeftFromTheLastRung() {
        LadderRoute.Nodes nodes = route(node(1, 3, 0), node(1, 2, 0), node(1, 1, 1));
        LadderRoute.Climb climb = read(nodes, 0).orElseThrow();
        assertEquals(2, climb.targetY());
        assertEquals(2, climb.exitIndex());
    }

    @Test
    void aRouteEndingOnTheLadderNamesNoExit() {
        LadderRoute.Climb climb = read(route(node(1, 1, 0), node(1, 2, 0), node(1, 3, 0)), 0).orElseThrow();
        assertEquals(3, climb.targetY());
        assertEquals(-1, climb.exitIndex());
    }

    @Test
    void aFollowerOneNodeIntoTheClimbStillSeesIt() {
        LadderRoute.Nodes nodes = route(node(1, 1, 0), node(1, 2, 0), node(1, 3, 0), node(1, 3, 1));
        assertEquals(1, read(nodes, 2).orElseThrow().firstIndex());
    }

    @Test
    void aClimbAlreadyPassedIsNotReadAgain() {
        LadderRoute.Nodes nodes = route(node(1, 1, 0), node(1, 2, 0), node(1, 3, 0), node(1, 3, 1),
                node(1, 3, 2));
        assertTrue(read(nodes, 3).isEmpty());
    }

    @Test
    void reversingTheDirectionEndsTheClimb() {
        LadderRoute.Climb climb = read(route(node(1, 1, 0), node(1, 3, 0), node(1, 2, 0)), 0).orElseThrow();
        assertEquals(1, climb.lastIndex());
        assertEquals(3, climb.targetY());
    }

    @Test
    void walkingAcrossALadderOrChangingHeightWithoutOneIsNotAClimb() {
        assertTrue(read(route(node(0, 2, 0), node(1, 2, 0), node(2, 2, 0)), 0).isEmpty());
        assertTrue(read(route(node(4, 1, 4), node(4, 2, 4)), 0).isEmpty());
    }

    @Test
    void anEmptyOrSingleNodeRouteHasNoClimb() {
        assertTrue(read(route(), 0).isEmpty());
        assertTrue(read(route(node(1, 1, 0)), 0).isEmpty());
    }
}
