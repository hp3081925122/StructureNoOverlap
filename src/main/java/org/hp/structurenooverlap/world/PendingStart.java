package org.hp.structurenooverlap.world;

import org.hp.structurenooverlap.Config;
import org.hp.structurenooverlap.data.AcceptedStructuresData;
import org.hp.structurenooverlap.data.AcceptedStructuresData.AcceptedStructure;

// 仅在结构尚未被引用、定位或保存的窗口内允许替换。不持有区块或结构实例。
public final class PendingStart {
    public interface Access {
        PendingStart structurenooverlap$ticket();
        void structurenooverlap$attach(PendingStart ticket);
    }

    public final AcceptedStructure box;
    public final int slot;
    private final long area;
    private final long height;
    private volatile AcceptedStructuresData owner;
    private volatile boolean revoked;

    public PendingStart(AcceptedStructuresData owner, AcceptedStructure box, int slot, long area, long height) {
        this.owner = owner;
        this.box = box;
        this.slot = slot;
        this.area = area;
        this.height = height;
    }

    public boolean losesTo(AcceptedStructure other, long otherArea, long otherHeight) {
        if (Config.isWhitelisted(box.structureId())) return false;
        int rank = Config.priorityOf(box.structureId().toString());
        int incoming = Config.priorityOf(other.structureId().toString());
        if (rank != incoming) return rank < incoming;
        // 面积相等时比较高度与比较体积等价，同时避免三轴相乘溢出。
        return area != otherArea ? area < otherArea : height < otherHeight;
    }

    public boolean valid() {
        return !revoked;
    }

    public boolean commit() {
        var data = owner;
        if (data != null) data.commit(this);
        return !revoked;
    }

    public boolean forChunk(int x, int z) {
        if (owner == null) return !revoked;
        if (x < box.minX() || x > box.maxX() || z < box.minZ() || z > box.maxZ()) return false;
        return commit();
    }

    // 仅由持有存档锁的登记表调用。
    public void finish(boolean removed) {
        revoked = removed;
        owner = null;
    }
}
