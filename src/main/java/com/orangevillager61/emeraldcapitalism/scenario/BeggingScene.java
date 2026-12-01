package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.attachments.EmeraldCapitalismAttachments;
import com.orangevillager61.emeraldcapitalism.attachments.VillagerStatsAttachment;
import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.List;

/**
 * {@code begging_reachable} and {@code begging_unreachable}: a starving farmer and a donor with
 * ten bread who stays held in place. In the reachable scene the farmer walks over and is given
 * five once; in the unreachable scene the donor stands inside a fence ring, in sight but out of
 * reach, and nothing may move. Callers: {@link ScenarioRunner} for {@code /ecapscenario} and for
 * the automated standing check.
 */
final class BeggingScene extends PenScene {

    static final String REACHABLE_ID = "begging_reachable";
    static final String UNREACHABLE_ID = "begging_unreachable";
    private static final long IDLE_TIME = 500L;
    private static final BlockPos COMPOSTER = new BlockPos(3, 1, 5);
    private static final BlockPos BELL = new BlockPos(3, 1, 15);
    private static final BlockPos BEGGAR = new BlockPos(3, 1, 10);
    private static final BlockPos DONOR = new BlockPos(14, 1, 10);
    /** Far enough that no spot outside the ring is within reach of the donor. */
    private static final int RING_RADIUS = 4;
    private static final int STARTING_BREAD = 10;
    private static final int SHARED_BREAD = 5;
    private static final String OWNER = "emeraldcapitalism:beg_for_food";

    private final boolean reachable;
    private final Villager beggar;
    private final Villager donor;
    private boolean tried;

    BeggingScene(String id, ServerLevel level, BlockPos origin) {
        super(id, level, origin);
        reachable = REACHABLE_ID.equals(id);
        place(COMPOSTER, Blocks.COMPOSTER);
        place(BELL, Blocks.BELL);
        if (!reachable) {
            for (int offset = -RING_RADIUS; offset <= RING_RADIUS; offset++) {
                place(DONOR.offset(offset, 0, -RING_RADIUS), Blocks.OAK_FENCE);
                place(DONOR.offset(offset, 0, RING_RADIUS), Blocks.OAK_FENCE);
                place(DONOR.offset(-RING_RADIUS, 0, offset), Blocks.OAK_FENCE);
                place(DONOR.offset(RING_RADIUS, 0, offset), Blocks.OAK_FENCE);
            }
            // A fence placed without neighbor shapes has no arms; update each against the ring.
            connectRing();
        }
        beggar = spawnActor("beggar", VillagerProfession.FARMER, BEGGAR);
        donor = spawnActor("donor", VillagerProfession.NONE, DONOR);
        stats(beggar).setHungerLevel(0);
        stats(donor).setHungerLevel(20);
        donor.getInventory().addItem(new ItemStack(Items.BREAD, STARTING_BREAD));

        // The 600-tick cooldown also covers the first moments of a new world.
        check("tried", 1_600, 1, () -> tried);
        if (reachable) {
            check("transferred", 1_600, 1, () -> count(donor, Items.BREAD) == STARTING_BREAD - SHARED_BREAD);
            check("once", 2_400, 40, () -> count(donor, Items.BREAD) == STARTING_BREAD - SHARED_BREAD
                    && stats(beggar).getBegDonorUUID() == null);
            startsOnRelease("tried", "transferred", "once");
        } else {
            check("unpaid", 2_400, 60, () -> tried && count(donor, Items.BREAD) == STARTING_BREAD);
            check("settled", 2_400, 3, () -> tried && stats(beggar).getBegDonorUUID() == null
                    && !OWNER.equals(walkOwner()));
            startsOnRelease("tried", "unpaid", "settled");
        }
    }

    private void connectRing() {
        for (BlockPos pos : BlockPos.betweenClosed(
                at(DONOR.offset(-RING_RADIUS, 0, -RING_RADIUS)), at(DONOR.offset(RING_RADIUS, 0, RING_RADIUS)))) {
            if (level.getBlockState(pos).is(Blocks.OAK_FENCE)) {
                level.setBlock(pos, Block.updateFromNeighbourShapes(level.getBlockState(pos), level, pos),
                        Block.UPDATE_ALL);
            }
        }
    }

    /** The donor stays held for the whole scene, so its position is the one the run sheet names. */
    @Override
    public void release() {
        super.release();
        donor.setNoAi(true);
    }

    private static VillagerStatsAttachment stats(Villager villager) {
        return villager.getData(EmeraldCapitalismAttachments.VILLAGER_STATS);
    }

    private static int count(Villager villager, Item item) {
        int count = 0;
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.is(item)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private String walkOwner() {
        return BrainMovementIntent.ownerOf(
                beggar.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null));
    }

    @Override
    protected void watch() {
        tried |= OWNER.equals(walkOwner()) || stats(beggar).getBegDonorUUID() != null;
        if (!reachable && count(donor, Items.BREAD) != STARTING_BREAD) {
            violate("unpaid", "the donor gave food to a beggar who could not reach them");
        }
        if (reachable && count(donor, Items.BREAD) < STARTING_BREAD - SHARED_BREAD) {
            violate("once", "the donor was asked twice");
        }
    }

    @Override
    public List<String> actions() {
        return List.of("idle", "work", "meet", "rest");
    }

    @Override
    protected String perform(String actionId) {
        long time = switch (actionId) {
            case "idle" -> IDLE_TIME;
            case "work" -> WORK_TIME;
            case "meet" -> MixedVillageScene.MEET_TIME;
            default -> REST_TIME;
        };
        level.setDayTime(time);
        return "time set to " + time + " (" + actionId + ")";
    }

    @Override
    protected List<String> totals() {
        return List.of("donor bread " + count(donor, Items.BREAD) + ", beggar bread "
                + count(beggar, Items.BREAD) + ", dropped stacks " + droppedItems().size());
    }

    @Override
    protected String describe(Villager villager) {
        return format("hunger", stats(villager).getHungerLevel(), "bread", count(villager, Items.BREAD),
                "begging", stats(villager).getBegDonorUUID() != null,
                "walkOwner", String.valueOf(BrainMovementIntent.ownerOf(
                        villager.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null))));
    }
}
