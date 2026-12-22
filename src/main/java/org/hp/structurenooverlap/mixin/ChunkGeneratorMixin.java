package org.hp.structurenooverlap.mixin;

import org.hp.structurenooverlap.world.PendingStart;
import net.minecraft.world.StructureWorldAccess;
import net.minecraft.world.chunk.Chunk;

import net.minecraft.server.world.ServerWorld;
import net.minecraft.structure.StructureStart;
import net.minecraft.structure.StructureSet;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.registry.Registry;
import net.minecraft.util.registry.RegistryEntry;
import net.minecraft.world.ChunkRegion;
import net.minecraft.world.WorldAccess;
import net.minecraft.world.StructureHolder;
import net.minecraft.world.gen.StructureAccessor;
import net.minecraft.world.gen.chunk.ChunkGenerator;
import net.minecraft.world.gen.chunk.placement.StructurePlacement;
import net.minecraft.world.gen.structure.Structure;
import org.hp.structurenooverlap.api.StructureOverlapChecker;
import org.hp.structurenooverlap.compat.ExplorerCompassSearchContext;
import org.hp.structurenooverlap.data.AcceptedStructuresData;
import org.hp.structurenooverlap.world.StructureSectionClaim;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorMixin implements StructureOverlapChecker {

    @Unique private volatile org.hp.structurenooverlap.world.DimensionClaims structurenooverlap$lastClaims;
    @Unique private volatile Map<Long, Boolean> structurenooverlap$overlapChecks;

    // 结构起点写入前检测，避免写入已取消的起点。
    @Redirect(
        method = "trySetStructureStart",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/gen/StructureAccessor;setStructureStart(Lnet/minecraft/util/math/ChunkSectionPos;Lnet/minecraft/world/gen/structure/Structure;Lnet/minecraft/structure/StructureStart;Lnet/minecraft/world/StructureHolder;)V"
        )
    )
    private void structurenooverlap$checkBeforeStart(
        StructureAccessor structureAccessor,
        net.minecraft.util.math.ChunkSectionPos sectionPos,
        Structure structure,
        StructureStart start,
        StructureHolder structureHolder
    ) {
        WorldAccess worldAccess = ((StructureAccessorAccessor) (Object) structureAccessor).structurenooverlap$getWorld();
        ServerWorld serverWorld;
        if (worldAccess instanceof ServerWorld directServerWorld) {
            serverWorld = directServerWorld;
        } else if (worldAccess instanceof ChunkRegion chunkRegion) {
            serverWorld = chunkRegion.toServerWorld();
        } else {
            structureAccessor.setStructureStart(sectionPos, structure, start, structureHolder);
            return;
        }

        Identifier structureId = serverWorld.getRegistryManager()
            .get(Registry.STRUCTURE_KEY)
            .getId(structure);
        if (structureId == null || structurenooverlap$evaluate(start, structureId, serverWorld, true)) {
            structureAccessor.setStructureStart(sectionPos, structure, start, structureHolder);
        }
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

    @Shadow
    public abstract Stream<RegistryEntry<StructureSet>> streamStructureSets();

    @Override
    public boolean tryClaimStructure(
        StructureStart start,
        Identifier structureId,
        ServerWorld level
    ) {
        return structurenooverlap$evaluate(start, structureId, level, false);
    }

    @Unique
    private boolean structurenooverlap$evaluate(StructureStart start, Identifier structureId, ServerWorld level, boolean creating) {
        if (!org.hp.structurenooverlap.Config.preventStructureOverlap
                || org.hp.structurenooverlap.Config.isWhitelisted(structureId)
                || start.getChildren().isEmpty()) return true;
        var claims = org.hp.structurenooverlap.world.DimensionClaims.of(level);
        if (claims == null) return true;
        if (structurenooverlap$lastClaims != claims) structurenooverlap$lastClaims = claims;
        ChunkPos chunkPos = start.getPos();
        if (claims.accepted.contains(structureId, chunkPos)) {
            claims.accepted.pin(structureId, chunkPos);
            return true;
        }
        if (claims.cancelled.isCancelled(structureId, chunkPos)) return false;

        boolean protectedTarget = ExplorerCompassSearchContext.allows(level, chunkPos, start.getStructure());
        if (!protectedTarget && claims.located.hasTargets(structureId)) {
            List<StructurePlacement> placements = new ArrayList<>();
            streamStructureSets().forEach(structureSetEntry -> {
                StructureSet structureSet = structureSetEntry.value();
                if (structureSet.structures().stream().anyMatch(entry -> entry.structure().value() == start.getStructure())) {
                    placements.add(structureSet.placement());
                }
            });
            protectedTarget = claims.located.isLocatedTarget(structureId, start, placements);
        }
        var bounds = start.getBoundingBox();
        var box = AcceptedStructuresData.bounds(structureId, chunkPos, bounds);
        if (!creating || protectedTarget || !org.hp.structurenooverlap.Config.preferLargerStructures) {
            return claims.claim(box, protectedTarget);
        }
        long width = (long) bounds.getMaxX() - bounds.getMinX() + 1;
        long depth = (long) bounds.getMaxZ() - bounds.getMinZ() + 1;
        long height = (long) bounds.getMaxY() - bounds.getMinY() + 1;
        return claims.claim(box, false, (PendingStart.Access)(Object)start, width * depth, height);
    }

    // 仅在引用确实落入该起点覆盖的区块时锁定，邻区扫描经过不会提前锁定。
    @Redirect(method = "addStructureReferences", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/structure/StructureStart;hasChildren()Z"))
    private boolean structurenooverlap$reference(StructureStart start, StructureWorldAccess region,
            StructureAccessor manager, Chunk chunk) {
        if (!start.hasChildren()) return false;
        var ticket = ((PendingStart.Access)(Object)start).structurenooverlap$ticket();
        if (ticket == null) return true;
        var pos = chunk.getPos();
        return ticket.forChunk(pos.x, pos.z);
    }
}
