package org.hp.structurenooverlap.mixin;

import net.minecraft.server.level.ServerLevel;
import org.hp.structurenooverlap.world.DimensionClaims;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ServerLevel.class, remap = false)
public abstract class ServerLevelMixin implements DimensionClaims.Access {
    @Unique private volatile DimensionClaims structurenooverlap$data;

    // 在维度创建线程读取存档，避免生成线程并发修改原版存档缓存。
    @Inject(method = "<init>", at = @At("RETURN"))
    private void structurenooverlap$load(CallbackInfo ci) {
        structurenooverlap$data = new DimensionClaims((ServerLevel)(Object)this);
    }

    @Override
    public DimensionClaims structurenooverlap$claims() {
        return structurenooverlap$data;
    }
}
