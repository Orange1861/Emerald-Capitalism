package com.orangevillager61.emeraldcapitalism.test;

import com.mojang.authlib.GameProfile;
import com.orangevillager61.emeraldcapitalism.entity.ai.ActiveVillagerTasks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPPoiTypes;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillagerPOIRecord;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.block.Blocks;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Fixtures shared by the mayor GameTests: a working mayor, a connected player, and waiting. */
final class MayorTestSupport {

    /** Inside vanilla's villager WORK hours. */
    static final long WORK_DAY_TIME = 2_500L;

    private MayorTestSupport() {
    }

    static void installFloor(GameTestHelper helper) {
        for (int x = 0; x < 20; x++) {
            for (int z = 0; z < 20; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE.defaultBlockState());
            }
        }
    }

    /**
     * A mayor with its ordinary AI, a member of {@code village}, employed at a village manager and
     * already in its WORK activity.
     */
    static Villager workingMayor(GameTestHelper helper, VillageRecord village, BlockPos local) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(WORK_DAY_TIME);
        Villager mayor = helper.spawn(EntityType.VILLAGER, local);
        mayor.setVillagerData(mayor.getVillagerData().setProfession(ECAPVillagerProfessions.MAYOR.get()));
        mayor.refreshBrain(level);
        mayor.setVillagerXp(1);
        BlockPos managerLocal = local.south();
        helper.setBlock(managerLocal, ECAPBlocks.VILLAGE_MANAGER.get().defaultBlockState());
        BlockPos manager = helper.absolutePos(managerLocal);
        level.getPoiManager().take(type -> type.is(ECAPPoiTypes.MAYOR.getKey()),
                (type, found) -> found.equals(manager), manager, 1);
        mayor.getBrain().setMemory(MemoryModuleType.JOB_SITE, GlobalPos.of(level.dimension(), manager));
        mayor.getBrain().setActiveActivityIfPossible(Activity.WORK);
        helper.assertTrue(mayor.getBrain().isActive(Activity.WORK), "the mayor did not start in WORK");
        village.addMember(new VillagerPOIRecord(
                mayor.getUUID(), mayor.getName().getString(), "MAYOR",
                null, null, null, mayor.getHealth(), VillagerPOIRecord.Status.ACTIVE,
                0, level.getGameTime()));
        return mayor;
    }

    /** A survival player on the server's player list, where the mod looks candidates up. */
    static ServerPlayer connectPlayer(GameTestHelper helper, BlockPos local) {
        ServerLevel level = helper.getLevel();
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(
                new GameProfile(UUID.randomUUID(), "ecap-mayor-test"), false);
        ServerPlayer player = new ServerPlayer(
                level.getServer(), level, cookie.gameProfile(), cookie.clientInformation()) {
            @Override
            public boolean isSpectator() {
                return false;
            }
        };
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        place(helper, player, local);
        return player;
    }

    static void place(GameTestHelper helper, ServerPlayer player, BlockPos local) {
        BlockPos pos = helper.absolutePos(local);
        player.moveTo(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D, 0.0F, 0.0F);
    }

    static void disconnect(ServerPlayer player) {
        if (player.getServer().getPlayerList().getPlayer(player.getUUID()) == player) {
            player.getServer().getPlayerList().remove(player);
        }
    }

    static boolean hasTask(Villager villager, VillagerTask task) {
        Set<VillagerTask> tasks = EnumSet.noneOf(VillagerTask.class);
        ActiveVillagerTasks.collect(villager, tasks);
        return tasks.contains(task);
    }

    /** Runs {@code then} on the first tick {@code met} holds; fails after {@code limit} ticks. */
    static void until(GameTestHelper helper, int limit, BooleanSupplier met, String failure, Runnable then) {
        if (met.getAsBoolean()) {
            then.run();
        } else if (limit <= 0) {
            helper.fail(failure);
        } else {
            helper.runAfterDelay(1, () -> until(helper, limit - 1, met, failure, then));
        }
    }

    /** Fails on any of the next {@code ticks} ticks where {@code met} does not hold. */
    static void holds(GameTestHelper helper, int ticks, BooleanSupplier met, String failure, Runnable then) {
        if (!met.getAsBoolean()) {
            helper.fail(failure);
        } else if (ticks <= 0) {
            then.run();
        } else {
            helper.runAfterDelay(1, () -> holds(helper, ticks - 1, met, failure, then));
        }
    }
}
