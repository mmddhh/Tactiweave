package cc.sighs.tactiweave.platform.server.encounter;

import cc.sighs.tactiweave.gametest.TestPlayers;

import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;

/** A's real explosion cannot grant B an entity effect or an environment step. */
public final class EnvironmentDomainChecks {
    public static void run(GameTestHelper helper) {
        var level=helper.getLevel();var base=new BlockPos(87001,151,1);Set<Long> forced=new HashSet<>();
        // Two player-centered fields only stay independent when their 35-radius hulls do not overlap;
        // the anchors are therefore kept well beyond the ~70-block overlap range.
        int secondOffset = 120;
        for(int x=(base.getX()-24)>>4;x<=(base.getX()+secondOffset+40)>>4;x++)
            for(int z=(base.getZ()-24)>>4;z<=(base.getZ()+24)>>4;z++){
                level.getChunk(x,z);if(level.setChunkForced(x,z,true))forced.add(ChunkPos.pack(x,z));
            }
        level.waitForEntities(net.minecraft.world.level.ChunkPos.containing(base), 1);
        level.waitForEntities(net.minecraft.world.level.ChunkPos.containing(base.east(secondOffset)), 1);
        for(var pos:BlockPos.betweenClosed(base.offset(-7,-1,-4),base.offset(secondOffset+7,3,4)))
            level.setBlockAndUpdate(pos,pos.getY()<base.getY()?Blocks.OBSIDIAN.defaultBlockState():Blocks.AIR.defaultBlockState());
        var first=TestPlayers.creative(helper);first.setPos(base.getX()+.5,base.getY(),base.getZ()+.5);
        var second=TestPlayers.creative(helper);second.setPos(base.getX()+secondOffset+.5,base.getY(),base.getZ()+.5);
        var service=ServerRuntime.encounters(level.getServer());List<Entity> entities=new ArrayList<>();
        Runnable cleanup=()->{
            for(var player:List.of(first,second)){UUID id=service.encounterOf(player.getUUID());if(id!=null)service.lifecycle().stop(id);}
            entities.forEach(Entity::discard);
            for(long key:forced){var chunk=ChunkPos.unpack(key);level.setChunkForced(chunk.x(),chunk.z(),false);}forced.clear();
        };
        helper.runAtTickTime(30,()->{
            service.lifecycle().requestStart(first,UUID.randomUUID());service.lifecycle().requestStart(second,UUID.randomUUID());
            UUID a=service.encounterOf(first.getUUID()),b=service.encounterOf(second.getUUID());
            helper.assertTrue(a!=null && b!=null && !a.equals(b),"independent domains not established");
            var exposed=EntityType.COW.create(level,EntitySpawnReason.COMMAND);
            var protectedCow=EntityType.COW.create(level,EntitySpawnReason.COMMAND);
            exposed.setPos(base.getX()+2.5,base.getY(),base.getZ()+.5);
            // B's member must stay inside B's own field, which is now anchored far from A.
            protectedCow.setPos(base.getX()+secondOffset-2.5,base.getY(),base.getZ()+.5);
            for(var cow:List.of(exposed,protectedCow)){cow.setNoAi(true);level.addFreshEntity(cow);entities.add(cow);}
            float health=protectedCow.getHealth();var position=protectedCow.position();
            var tnt=new PrimedTnt(level,base.getX()+7.5,base.getY(),base.getZ()+.5,null);
            tnt.setFuse(1);tnt.setNoGravity(true);tnt.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            level.addFreshEntity(tnt);entities.add(tnt);
            service.combat().endCurrentTurn(a,UUID.randomUUID(),service.state(a).version());
            helper.runAfterDelay(5,()->{
                helper.assertTrue(tnt.isRemoved() && exposed.getHealth()<health,"fixture did not execute an effective TNT explosion");
                helper.assertTrue(protectedCow.getHealth()==health && protectedCow.position().distanceToSqr(position)<.001,
                    "A explosion damaged or pushed B's paused domain");
                helper.assertTrue(service.world().environmentTimeAt(level,second.blockPosition())==0,"A's step advanced B's clock");
                cleanup.run();helper.succeed();
            });
        });
        helper.runAtTickTime(199,cleanup);
    }
}
