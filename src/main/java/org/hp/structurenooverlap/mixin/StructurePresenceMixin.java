package org.hp.structurenooverlap.mixin;

import org.hp.structurenooverlap.world.PendingStart;
import net.minecraft.structure.StructureStart;

import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.gen.StructureAccessor;
import net.minecraft.world.gen.structure.Structure;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.StructurePresence;
import net.minecraft.world.gen.chunk.placement.StructurePlacement;
import org.hp.structurenooverlap.Config;
import org.hp.structurenooverlap.world.DimensionClaims;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(StructureAccessor.class)
public abstract class StructurePresenceMixin {
    // 过滤搜索中的候选而非最终结果，让原版和使用同一入口的罗盘继续寻找下一处。
    @Inject(method = "getStructurePresence", at = @At("RETURN"), cancellable = true)
    private void structurenooverlap$filter(ChunkPos pos, Structure structure, StructurePlacement placement, boolean reference,
            CallbackInfoReturnable<StructurePresence> ci) {
        if (!Config.preventStructureOverlap || ci.getReturnValue() == StructurePresence.START_NOT_PRESENT) return;
        var access = ((StructureAccessorAccessor)(Object)this).structurenooverlap$getWorld();
        if (!(access instanceof ServerWorld level)) return;
        var claims = DimensionClaims.of(level);
        if (claims == null) return;
        boolean present = ci.getReturnValue() == StructurePresence.START_PRESENT;
        if (!present && !claims.cancelled.hasRecords()) return;
        var id = level.getRegistryManager().get(net.minecraft.registry.RegistryKeys.STRUCTURE).getId(structure);
        if (id != null && present) claims.accepted.pin(id, pos);
        if (id != null && claims.skipped(id, pos) && !Config.isWhitelisted(id)) {
            ci.setReturnValue(StructurePresence.START_NOT_PRESENT);
        }
    }

    // 搜索需要加载区块时，在返回实际起点前锁定，覆盖原版和罗盘的慢速查询路径。
    @Inject(method = "getStructureStart", at = @At("RETURN"))
    private void structurenooverlap$protectResult(CallbackInfoReturnable<StructureStart> ci) {
        var start = ci.getReturnValue();
        if (start == null) return;
        var ticket = ((PendingStart.Access)(Object)start).structurenooverlap$ticket();
        if (ticket != null) ticket.commit();
    }
}
