package org.hp.structurenooverlap.world;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.hp.structurenooverlap.data.AcceptedStructuresData;
import org.hp.structurenooverlap.data.CancelledStructuresData;
import org.hp.structurenooverlap.data.LocatedStructuresData;

import java.util.Map;
import org.hp.structurenooverlap.Config;
import org.hp.structurenooverlap.data.AcceptedStructuresData.AcceptedStructure;

public final class DimensionClaims {
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("structurenooverlap");

    public interface Access {
        DimensionClaims structurenooverlap$claims();
    }

    public final AcceptedStructuresData accepted;
    public final CancelledStructuresData cancelled;
    public final LocatedStructuresData located;
    private final ClaimGrid grid = new ClaimGrid();

    public DimensionClaims(ServerLevel level) {
        accepted = AcceptedStructuresData.get(level);
        cancelled = CancelledStructuresData.get(level);
        located = LocatedStructuresData.get(level);
        for (var existing : accepted.getAcceptedStructures()) grid.add(existing);
    }

    public static DimensionClaims of(ServerLevel level) {
        return ((Access)(Object)level).structurenooverlap$claims();
    }

    // 旧存档若同时存在两种记录，已接受的真实起点优先。
    public boolean skipped(ResourceLocation id, ChunkPos pos) {
        synchronized (accepted) {
            return cancelled.isCancelled(id, pos) && !accepted.contains(id, pos);
        }
    }

    public Map<Long, StructureSectionClaim> sections() {
        synchronized (accepted) {
            return grid.sections();
        }
    }

    // 外部调用和放置阶段兜底没有可撤销的原版起点，直接锁定。
    public boolean claim(AcceptedStructure box, boolean protectedTarget) {
        return claim(box, protectedTarget, null, 0L, 0L);
    }

    public boolean claim(AcceptedStructure box, boolean protectedTarget, PendingStart.Access source, long area, long height) {
        synchronized (accepted) {
            var id = box.structureId();
            var pos = box.chunkPos();
            if (accepted.contains(id, pos)) {
                accepted.pin(id, pos);
                return true;
            }
            if (cancelled.isCancelled(id, pos)) return false;
            boolean ranked = source != null && !protectedTarget && Config.preferLargerStructures;
            if (!protectedTarget) {
                var first = grid.conflict(box);
                if (first != null) {
                    var earlier = ranked ? accepted.pending(first) : null;
                    if (earlier == null || !earlier.losesTo(box, area, height)) return reject(box, first);
                    // 必须同时胜过所有冲突目标，不能先删小结构再发现还有锁定的结构。
                    var conflicts = grid.conflicts(box);
                    for (var other : conflicts) {
                        var ticket = accepted.pending(other);
                        if (ticket == null || !ticket.losesTo(box, area, height)) return reject(box, other);
                    }
                    for (var other : conflicts) {
                        var ticket = accepted.pending(other);
                        grid.remove(ticket);
                        accepted.replace(ticket);
                        reject(other, box);
                        LOGGER.debug("Replaced pending start {} at {} with {} at {}", other.structureId(), other.chunkPos(), id, pos);
                    }
                }
            }
            accepted.recordAccepted(box);
            int slot = grid.add(box);
            if (ranked) {
                var ticket = new PendingStart(accepted, box, slot, area, height);
                accepted.track(ticket);
                source.structurenooverlap$attach(ticket);
            }
            return true;
        }
    }

    private boolean reject(AcceptedStructure loser, AcceptedStructure winner) {
        cancelled.recordCancelled(loser.structureId(), loser.chunkPos());
        if (Config.logCancelledStructures) {
            LOGGER.info("Structure generation cancelled: {} at {} (conflicts with {})",
                loser.structureId(), loser.chunkPos(), winner.structureId());
        }
        return false;
    }
}
