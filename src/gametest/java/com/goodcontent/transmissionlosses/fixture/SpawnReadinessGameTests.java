// SPDX-License-Identifier: AGPL-3.0-or-later
package com.goodcontent.transmissionlosses.fixture;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.ChunkPos;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("transmission_losses")
@PrefixGameTestTemplate(false)
public final class SpawnReadinessGameTests {
    // GameTestServer moves the START ticket after preparing the original spawn. Both
    // stress tests finish on tick two, while the replacement region is still loading.
    // Once stopped, MinecraftServer.execute can run entity callbacks on I/O threads.
    // Observe the native ticket only: never request chunks or force a save here.
    @GameTest(template = "transmissionlossgametests.empty", timeoutTicks = 1200)
    public static void relocatedSpawnEntitiesLoaded(GameTestHelper helper) {
        var level = helper.getLevel();
        var spawn = new ChunkPos(level.getSharedSpawnPos());
        int radius = 11; // ServerLevel.setDefaultSpawnPos: START at FULL minus 11
        helper.succeedWhen(() -> {
            for (int x = spawn.x - radius; x <= spawn.x + radius; x++) {
                for (int z = spawn.z - radius; z <= spawn.z + radius; z++) {
                    if (!level.areEntitiesLoaded(ChunkPos.asLong(x, z))) {
                        helper.fail("Waiting for relocated spawn entity load at chunk " + x + "," + z);
                    }
                }
            }
        });
    }
}
