package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.WallTorchBlock;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.PlayLevelSoundEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Natural-AI tests for the lumberjack's mining sound, torch-marked trees and shared canopies. */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class LumberjackSoundAndTorchGameTests {

    /** Long enough to fell the tree several times over if the torch were ignored. */
    private static final long MARKED_TICKS = 800L;

    private LumberjackSoundAndTorchGameTests() {
    }

    /** The only tree is left alone while it carries a torch, then felled once the torch is gone. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_sound_torch", timeoutTicks = 2_400)
    public static void lumberjackKeepsATorchMarkedTreeAndKnocksLikeAPlayer(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(2_500L);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        for (int x = 0; x < 20; x++) {
            for (int z = 0; z < 20; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.DIRT);
            }
        }
        BlockPos sawmill = new BlockPos(15, 1, 1);
        helper.setBlock(sawmill, ECAPBlocks.SAWMILL.get());
        BlockPos tree = new BlockPos(16, 1, 18);
        buildTree(helper, tree);
        BlockPos torch = tree.above().north();
        helper.setBlock(torch, Blocks.WALL_TORCH.defaultBlockState()
                .setValue(WallTorchBlock.FACING, Direction.NORTH));

        BlockPos treeBase = helper.absolutePos(tree);
        SoundType wood = Blocks.OAK_LOG.defaultBlockState().getSoundType();
        List<PlayLevelSoundEvent.AtPosition> knocks = new ArrayList<>();
        Consumer<PlayLevelSoundEvent.AtPosition> listener = event -> {
            if (event.getLevel() == level && event.getSource() == SoundSource.BLOCKS
                    && event.getSound() != null && event.getSound().value() == wood.getHitSound()
                    && BlockPos.containing(event.getPosition()).equals(treeBase)) {
                knocks.add(event);
            }
        };
        NeoForge.EVENT_BUS.addListener(PlayLevelSoundEvent.AtPosition.class, listener);

        Villager lumberjack = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 12, 1, 4);
        lumberjack.setVillagerData(lumberjack.getVillagerData()
                .setProfession(ECAPVillagerProfessions.LUMBERJACK.get()));
        lumberjack.setVillagerXp(1);
        lumberjack.refreshBrain(level);
        lumberjack.getBrain().setMemory(MemoryModuleType.JOB_SITE,
                GlobalPos.of(level.dimension(), helper.absolutePos(sawmill)));

        AtomicBoolean unmarked = new AtomicBoolean();
        helper.runAtTickTime(MARKED_TICKS, () -> {
            for (int height = 0; height < 3; height++) {
                helper.assertTrue(level.getBlockState(helper.absolutePos(tree.above(height)))
                        .is(Blocks.OAK_LOG), "the torch-marked tree was cut");
            }
            helper.assertValueEqual(knocks.size(), 0, "hit sounds while the tree was marked");
            helper.setBlock(torch, Blocks.AIR);
            unmarked.set(true);
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(unmarked.get(), "the torch is still on the tree");
            helper.assertFalse(level.getBlockState(treeBase).is(Blocks.OAK_LOG),
                    "the unmarked tree has not been felled");
            NeoForge.EVENT_BUS.unregister(listener);
            // An oak log takes 60 ticks by hand, and a player knocks every fourth tick.
            helper.assertValueEqual(knocks.size(), 15, "hit sounds for one oak log");
            PlayLevelSoundEvent.AtPosition knock = knocks.getFirst();
            helper.assertValueEqual(knock.getOriginalVolume(), (wood.getVolume() + 1.0F) / 8.0F,
                    "hit sound volume");
            helper.assertValueEqual(knock.getOriginalPitch(), wood.getPitch() * 0.5F, "hit sound pitch");
            // A lumberjack left alive goes on to fell the trees of neighbouring tests.
            lumberjack.discard();
        });
    }

    /** Felling one of two trees with joined crowns leaves the other its own leaves. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_shared_canopy", timeoutTicks = 1_200)
    public static void fellingATreeLeavesItsNeighboursCanopy(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(2_500L);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        for (int x = 0; x < 20; x++) {
            for (int z = 0; z < 20; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.DIRT);
            }
        }
        BlockPos sawmill = new BlockPos(15, 1, 1);
        helper.setBlock(sawmill, ECAPBlocks.SAWMILL.get());
        BlockPos felled = new BlockPos(14, 1, 18);
        BlockPos neighbour = felled.east(4);
        buildTree(helper, felled);
        buildTree(helper, neighbour);
        BlockPos bridge = felled.above(2).east(2);
        helper.setBlock(bridge, Blocks.OAK_LEAVES);
        // The torch decides which of the two is felled.
        helper.setBlock(neighbour.above().north(), Blocks.WALL_TORCH.defaultBlockState()
                .setValue(WallTorchBlock.FACING, Direction.NORTH));

        Villager lumberjack = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 12, 1, 4);
        lumberjack.setVillagerData(lumberjack.getVillagerData()
                .setProfession(ECAPVillagerProfessions.LUMBERJACK.get()));
        lumberjack.setVillagerXp(1);
        lumberjack.refreshBrain(level);
        lumberjack.getBrain().setMemory(MemoryModuleType.JOB_SITE,
                GlobalPos.of(level.dimension(), helper.absolutePos(sawmill)));

        BlockPos felledTop = felled.above(2);
        BlockPos neighbourTop = neighbour.above(2);
        helper.succeedWhen(() -> {
            // The last log is replaced by air or a sapling once the whole tree is finished.
            helper.assertFalse(level.getBlockState(helper.absolutePos(felledTop.west()))
                    .is(Blocks.OAK_LEAVES), "the felled tree still has its outer leaves");
            for (BlockPos own : List.of(felledTop.above(), felledTop.east(), felledTop.north(),
                    felledTop.south())) {
                helper.assertFalse(level.getBlockState(helper.absolutePos(own)).is(Blocks.OAK_LEAVES),
                        "a leaf of the felled tree was left at " + own);
            }
            for (BlockPos kept : List.of(bridge, neighbourTop.above(), neighbourTop.west(),
                    neighbourTop.east(), neighbourTop.north(), neighbourTop.south())) {
                helper.assertTrue(level.getBlockState(helper.absolutePos(kept)).is(Blocks.OAK_LEAVES),
                        "the neighbouring tree lost its leaf at " + kept);
            }
            lumberjack.discard();
        });
    }

    private static void buildTree(GameTestHelper helper, BlockPos base) {
        for (int height = 0; height < 3; height++) {
            helper.setBlock(base.above(height), Blocks.OAK_LOG);
        }
        BlockPos top = base.above(2);
        for (BlockPos leaf : List.of(top.above(), top.west(), top.east(), top.north(), top.south())) {
            helper.setBlock(leaf, Blocks.OAK_LEAVES);
        }
    }
}
