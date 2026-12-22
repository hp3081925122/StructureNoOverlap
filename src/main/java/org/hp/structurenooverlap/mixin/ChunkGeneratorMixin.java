package org.hp.structurenooverlap.mixin;

import org.hp.structurenooverlap.world.PendingStart;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;

import net.minecraft.core.SectionPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.StructureAccess;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import org.hp.structurenooverlap.api.StructureOverlapChecker;
import org.hp.structurenooverlap.compat.ExplorerCompassSearchContext;
import org.hp.structurenooverlap.data.AcceptedStructuresData;
import org.hp.structurenooverlap.world.StructureSectionClaim;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Mixin(ChunkGenerator.class)
public class ChunkGeneratorMixin implements StructureOverlapChecker {

    @Unique private volatile org.hp.structurenooverlap.world.DimensionClaims structurenooverlap$lastClaims;
    @Unique private volatile Map<Long, Boolean> structurenooverlap$overlapChecks;

    // 结构起点写入前检测，避免写入已取消的起点。
    @Redirect(
        method = "tryGenerateStructure",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/StructureManager;setStartForStructure(Lnet/minecraft/core/SectionPos;Lnet/minecraft/world/level/levelgen/structure/Structure;Lnet/minecraft/world/level/levelgen/structure/StructureStart;Lnet/minecraft/world/level/chunk/StructureAccess;)V"
        )
    )
    private void structurenooverlap$checkBeforeStart(
        StructureManager structureManager,
        SectionPos sectionPos,
        Structure structure,
        StructureStart start,
        StructureAccess structureAccess
    ) {
        LevelAccessor levelAccessor = ((StructureManagerAccessor) (Object) structureManager).structurenooverlap$getLevel();
        if (!(levelAccessor instanceof ServerLevelAccessor serverLevelAccessor)) {
            structureManager.setStartForStructure(sectionPos, structure, start, structureAccess);
            return;
        }

        ServerLevel serverLevel = serverLevelAccessor.getLevel();
        ResourceLocation structureId = serverLevel.registryAccess().registryOrThrow(net.minecraft.core.Registry.STRUCTURE_REGISTRY).getKey(structure);
        if (structureId == null) {
            structureManager.setStartForStructure(sectionPos, structure, start, structureAccess);
            return;
        }
        if (!structurenooverlap$evaluate(start, structureId, serverLevel, true)) {
            return;
        }

        structureManager.setStartForStructure(sectionPos, structure, start, structureAccess);
    }

    @Shadow
    private List<StructurePlacement> getPlacementsForStructure(Holder<Structure> structure, RandomState randomState) {
        throw new AssertionError();
    }

    @Override
    public Map<Long, StructureSectionClaim> getStructureSectionClaims() {
        var claims = structurenooverlap$lastClaims;
        return claims == null ? Map.of() : claims.sections();
    }

    @Override
    public synchronized Map<Long, Boolean> getOverlapChecks() {
        if (structurenooverlap$overlapChecks == null) structurenooverlap$overlapChecks = new ConcurrentHashMap<>();
        return structurenooverlap$overlapChecks;
    }

    @Override
    public List<StructurePlacement> getStructurePlacements(Holder<Structure> structure, RandomState randomState) {
        return getPlacementsForStructure(structure, randomState);
    }

    @Override
    public boolean tryClaimStructure(
        StructureStart start,
        ResourceLocation structureId,
        ServerLevel level
    ) {
        return structurenooverlap$evaluate(start, structureId, level, false);
    }

    @Unique
    private boolean structurenooverlap$evaluate(StructureStart start, ResourceLocation structureId, ServerLevel level, boolean creating) {
        if (!org.hp.structurenooverlap.Config.preventStructureOverlap
                || org.hp.structurenooverlap.Config.isWhitelisted(structureId)
                || start.getPieces().isEmpty()) return true;
        var claims = org.hp.structurenooverlap.world.DimensionClaims.of(level);
        if (claims == null) return true;
        if (structurenooverlap$lastClaims != claims) structurenooverlap$lastClaims = claims;
        ChunkPos chunkPos = start.getChunkPos();
        if (claims.accepted.contains(structureId, chunkPos)) {
            claims.accepted.pin(structureId, chunkPos);
            return true;
        }
        if (claims.cancelled.isCancelled(structureId, chunkPos)) return false;

        boolean protectedTarget = ExplorerCompassSearchContext.allows(level, chunkPos, start.getStructure());
        if (!protectedTarget && claims.located.hasTargets(structureId)) {
            protectedTarget = claims.located.isLocatedTarget(structureId, start, level);
        }
        var bounds = start.getBoundingBox();
        var box = AcceptedStructuresData.bounds(structureId, chunkPos, bounds);
        if (!creating || protectedTarget || !org.hp.structurenooverlap.Config.preferLargerStructures) {
            return claims.claim(box, protectedTarget);
        }
        long width = (long) bounds.maxX() - bounds.minX() + 1;
        long depth = (long) bounds.maxZ() - bounds.minZ() + 1;
        long height = (long) bounds.maxY() - bounds.minY() + 1;
        return claims.claim(box, false, (PendingStart.Access)(Object)start, width * depth, height);
    }

    // 仅在引用确实落入该起点覆盖的区块时锁定，邻区扫描经过不会提前锁定。
    @Redirect(method = "createReferences", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/levelgen/structure/StructureStart;isValid()Z"))
    private boolean structurenooverlap$reference(StructureStart start, WorldGenLevel region,
            StructureManager manager, ChunkAccess chunk) {
        if (!start.isValid()) return false;
        var ticket = ((PendingStart.Access)(Object)start).structurenooverlap$ticket();
        if (ticket == null) return true;
        var pos = chunk.getPos();
        return ticket.forChunk(pos.x, pos.z);
    }
}
