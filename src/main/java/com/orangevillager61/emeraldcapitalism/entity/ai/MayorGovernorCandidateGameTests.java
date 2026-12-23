package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.mojang.authlib.GameProfile;
import com.orangevillager61.emeraldcapitalism.Config;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.test.GameTestVillages;
import com.orangevillager61.emeraldcapitalism.world.village.VillageGovernance;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import com.orangevillager61.emeraldcapitalism.world.village.VillagerPOIRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;

@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class MayorGovernorCandidateGameTests {

    private MayorGovernorCandidateGameTests() {
    }

    @GameTest(template = "empty_3x3x3")
    public static void governorClaimRewardsMayorWithReputation(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Villager mayor = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 1, 1, 1);
        mayor.setVillagerData(mayor.getVillagerData().setProfession(ECAPVillagerProfessions.MAYOR.get()));

        ServerPlayer candidate = createCandidate(level, mayor.blockPosition());
        VillageRecord village = createVillage(helper, mayor);
        helper.assertTrue(village.becomeGovernorCandidate(
                        candidate.getUUID(), Config.governorCandidateOpinionThreshold + 1,
                        level.getGameTime()),
                "could not start the governor claim reputation test");

        helper.assertTrue(VillageGovernance.refresh(level, village),
                "governor claim did not promote the candidate");
        helper.assertTrue(village.isGovernor(candidate.getUUID()),
                "candidate was not appointed Governor");
        helper.assertValueEqual(mayor.getPlayerReputation(candidate), 100,
                "governor claim did not add 100 reputation to the Mayor");
        helper.succeed();
    }

    private static VillageRecord createVillage(GameTestHelper helper, Villager mayor) {
        ServerLevel level = helper.getLevel();
        BlockPos mayorPos = mayor.blockPosition();
        VillageRecord village = VillageRegistryData.get(level).getOrCreateVillage(
                UUID.randomUUID(), mayorPos, GameTestVillages.withinTest(helper, new AABB(mayorPos).inflate(16.0D)));
        village.addMember(new VillagerPOIRecord(
                mayor.getUUID(), mayor.getName().getString(), "MAYOR",
                null, null, null, mayor.getHealth(), VillagerPOIRecord.Status.ACTIVE,
                0, level.getGameTime()));
        return village;
    }

    private static ServerPlayer createCandidate(ServerLevel level, BlockPos position) {
        ServerPlayer candidate = new ServerPlayer(
                level.getServer(), level,
                new GameProfile(UUID.randomUUID(), "ecap-governor-candidate-test"),
                ClientInformation.createDefault());
        candidate.setPos(position.getX() + 0.5D, position.getY(), position.getZ() + 0.5D);
        return candidate;
    }
}
