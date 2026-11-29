package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

import java.util.List;

/**
 * {@code lumberjack_small_tree} and {@code lumberjack_tall_tree}: one lumberjack fells one tree,
 * keeps its logs, and replants, optionally interrupted by a hostile partway. Callers:
 * {@link ScenarioRunner} for {@code /ecapscenario} and for the automated standing check.
 */
final class LumberjackTreeScene extends LumberjackScene {

    static final String SMALL_ID = "lumberjack_small_tree";
    static final String TALL_ID = "lumberjack_tall_tree";
    private static final BlockPos SAWMILL = new BlockPos(14, 1, 1);
    /** Further from the sawmill than the radius inside which logs count as part of a building. */
    private static final BlockPos TREE = new BlockPos(14, 1, 16);
    private static final BlockPos SPAWN = new BlockPos(14, 1, 3);
    private static final BlockPos HOSTILE = new BlockPos(9, 1, 16);
    /** A lumberjack this close to its sawmill has left the tree. */
    private static final double HOME_DISTANCE = 4.0D;

    private final Villager lumberjack;
    private final int height;
    private boolean interrupted;

    LumberjackTreeScene(String id, ServerLevel level, BlockPos origin) {
        super(id, level, origin);
        height = TALL_ID.equals(id) ? 9 : 4;
        place(SAWMILL, ECAPBlocks.SAWMILL.get());
        buildTree();
        lumberjack = spawnActor("lumberjack", ECAPVillagerProfessions.LUMBERJACK.get(), SPAWN);
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_SAPLING));

        int limit = 600 * height;
        // The point at which to interrupt a run.
        check("midway", limit, 1, () -> standing() <= height / 2);
        check("felled", limit, 1, () -> standing() == 0);
        check("logs_kept", limit, 1, () -> logs(lumberjack) >= height && droppedLogs() == 0);
        check("replanted", limit, 1, () -> level.getBlockState(at(TREE)).is(BlockTags.SAPLINGS));
        check("panic", 200, 1, () -> panicking(lumberjack));
        startsOnRelease("midway", "felled", "logs_kept", "replanted");
    }

    private void buildTree() {
        place(TREE.below(), Blocks.DIRT);
        for (int log = 0; log < height; log++) {
            place(TREE.above(log), Blocks.OAK_LOG);
        }
        BlockPos top = TREE.above(height - 1);
        for (BlockPos leaf : List.of(top.above(), top.north(), top.south(), top.east(), top.west())) {
            place(leaf, Blocks.OAK_LEAVES);
        }
    }

    private int standing() {
        int count = 0;
        for (int log = 0; log < height; log++) {
            if (level.getBlockState(at(TREE.above(log))).is(Blocks.OAK_LOG)) {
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
        if (!interrupted && standing > 0 && standing < height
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
        return List.of("logs standing " + standing() + "/" + height + ", held " + logs(lumberjack)
                + ", dropped " + droppedLogs());
    }
}
