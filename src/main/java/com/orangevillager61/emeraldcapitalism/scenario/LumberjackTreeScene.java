package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code lumberjack_small_tree} and {@code lumberjack_tall_tree}: one lumberjack fells one tree,
 * keeps its logs, and replants, optionally interrupted by a hostile partway. The small tree is a
 * straight trunk; the tall tree is a large oak with a trunk and four limbs that reach out along
 * both horizontal axes. Callers:
 * {@link ScenarioRunner} for {@code /ecapscenario} and for the automated standing check.
 */
final class LumberjackTreeScene extends LumberjackScene {

    static final String SMALL_ID = "lumberjack_small_tree";
    static final String TALL_ID = "lumberjack_tall_tree";
    private static final BlockPos SAWMILL = new BlockPos(1, 1, 1);
    /**
     * Every log of the tree lies more than 14 blocks from the sawmill on at least one horizontal axis,
     * which is the radius inside which logs count as part of a building and are never cut.
     */
    private static final BlockPos TREE = new BlockPos(16, 1, 17);
    private static final BlockPos SPAWN = new BlockPos(3, 1, 3);
    private static final BlockPos HOSTILE = new BlockPos(12, 1, 16);
    /** A lumberjack this close to its sawmill has left the tree. */
    private static final double HOME_DISTANCE = 4.0D;

    private static final int SMALL_LIMIT = 2_400;
    private static final int TALL_LIMIT = 6_000;
    /** The trunk of the tall tree, in logs. */
    private static final int TALL_TRUNK = 8;
    private static final int SMALL_TRUNK = 4;
    /**
     * Branches of the tall tree as offsets from the tree's base. Each log touches the one before it
     * at a face or an edge, as the branches of a large oak do, and the four limbs leave the trunk at
     * different heights and in different directions.
     */
    private static final List<Branch> TALL_BRANCHES = List.of(
            new Branch(Direction.Axis.X, new int[][]{{1, 4, 0}, {2, 5, 0}}),
            new Branch(Direction.Axis.X, new int[][]{{-1, 5, 0}, {-2, 6, 0}, {-3, 6, 0}}),
            new Branch(Direction.Axis.Z, new int[][]{{0, 6, 1}, {1, 7, 1}}),
            new Branch(Direction.Axis.Z, new int[][]{{0, 3, -1}, {0, 4, -2}, {1, 4, -3}}));

    private record Branch(Direction.Axis axis, int[][] offsets) {
    }

    private final Villager lumberjack;
    /** Every log of the tree, as offsets from the scene's origin. */
    private final List<BlockPos> treeLogs = new ArrayList<>();
    private boolean interrupted;

    LumberjackTreeScene(String id, ServerLevel level, BlockPos origin) {
        super(id, level, origin);
        boolean tall = TALL_ID.equals(id);
        place(SAWMILL, ECAPBlocks.SAWMILL.get());
        buildTree(tall ? TALL_TRUNK : SMALL_TRUNK, tall ? TALL_BRANCHES : List.of());
        lumberjack = spawnActor("lumberjack", ECAPVillagerProfessions.LUMBERJACK.get(), SPAWN);
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_SAPLING));

        int total = treeLogs.size();
        int limit = tall ? TALL_LIMIT : SMALL_LIMIT;
        // The point at which to interrupt a run.
        check("midway", limit, 1, () -> standing() <= total / 2);
        check("felled", limit, 1, () -> standing() == 0);
        check("logs_kept", limit, 1, () -> logs(lumberjack) >= total && droppedLogs() == 0);
        check("replanted", limit, 1, () -> level.getBlockState(at(TREE)).is(BlockTags.SAPLINGS));
        check("panic", 200, 1, () -> panicking(lumberjack));
        startsOnRelease("midway", "felled", "logs_kept", "replanted");
    }

    private void buildTree(int trunk, List<Branch> branches) {
        place(TREE.below(), Blocks.DIRT);
        for (int log = 0; log < trunk; log++) {
            placeLog(TREE.above(log), Direction.Axis.Y);
        }
        List<BlockPos> tips = new ArrayList<>();
        tips.add(TREE.above(trunk - 1));
        for (Branch branch : branches) {
            BlockPos tip = TREE;
            for (int[] offset : branch.offsets()) {
                tip = TREE.offset(offset[0], offset[1], offset[2]);
                placeLog(tip, branch.axis());
            }
            tips.add(tip);
        }
        // A crown at the end of each limb and on top of the trunk.
        for (BlockPos tip : tips) {
            for (Direction side : Direction.values()) {
                BlockPos leaf = tip.relative(side);
                if (!treeLogs.contains(leaf) && level.getBlockState(at(leaf)).isAir()) {
                    place(leaf, Blocks.OAK_LEAVES);
                }
            }
        }
    }

    private void placeLog(BlockPos local, Direction.Axis axis) {
        level.setBlock(at(local), Blocks.OAK_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, axis),
                Block.UPDATE_ALL);
        treeLogs.add(local);
    }

    private int standing() {
        int count = 0;
        for (BlockPos log : treeLogs) {
            if (level.getBlockState(at(log)).is(Blocks.OAK_LOG)) {
                count++;
            }
        }
        return count;
    }

    private int droppedLogs() {
        return droppedItems().stream()
                .filter(item -> item.getItem().is(ItemTags.LOGS))
                .mapToInt(item -> item.getItem().getCount())
                .sum();
    }

    @Override
    protected void watch() {
        int standing = standing();
        if (!interrupted && standing > 0 && standing < treeLogs.size()
                && lumberjack.blockPosition().closerThan(at(SAWMILL), HOME_DISTANCE)) {
            violate("felled", "the lumberjack went home with " + standing + " logs standing");
        }
    }

    @Override
    public List<String> actions() {
        return List.of("panic", "calm");
    }

    @Override
    protected String perform(String actionId) {
        // Leaving the tree is allowed once something outside the job has interrupted it.
        interrupted = true;
        String message;
        if ("panic".equals(actionId)) {
            message = showHostile(HOSTILE) + "; watching for the lumberjack to panic";
            begin("panic");
        } else {
            removeHostile();
            message = "the pillager is gone; watching for the lumberjack to finish the tree";
        }
        // Restarting gives the job its full time again from the interruption.
        begin("felled");
        begin("logs_kept");
        begin("replanted");
        return message;
    }

    @Override
    protected List<String> totals() {
        return List.of("logs standing " + standing() + "/" + treeLogs.size() + ", held " + logs(lumberjack)
                + ", dropped " + droppedLogs());
    }
}
