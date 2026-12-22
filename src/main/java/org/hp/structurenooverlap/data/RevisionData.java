package org.hp.structurenooverlap.data;

import net.minecraft.world.PersistentState;

// 生成线程可能在序列化快照和原版清除脏标记之间写入，保留此间的更新供下次保存。
abstract class RevisionData extends PersistentState {
    private long revision;
    private long written;

    protected final void snapshotTaken() {
        written = revision;
    }

    @Override
    public synchronized void setDirty(boolean dirty) {
        if (dirty) revision++;
        super.setDirty(dirty || revision != written);
    }

    @Override
    public synchronized boolean isDirty() {
        return super.isDirty();
    }
}
