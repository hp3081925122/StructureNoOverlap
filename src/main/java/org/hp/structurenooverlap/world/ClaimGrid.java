package org.hp.structurenooverlap.world;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.hp.structurenooverlap.data.AcceptedStructuresData.AcceptedStructure;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// 调用方在维度锁内执行查找和登记。区域只做粗筛，判定使用原有的三维区段边界。
public final class ClaimGrid {
    private static final int SHIFT = 3;
    private static final int MAX_TILES = 1024;
    private final Long2ObjectOpenHashMap<List<AcceptedStructure>> tiles = new Long2ObjectOpenHashMap<>();
    private final List<AcceptedStructure> all = new ArrayList<>();
    private final List<AcceptedStructure> large = new ArrayList<>();
    private Map<Long, StructureSectionClaim> sections;

    private static long tile(int x, int z) {
        return (long)x << 32 | (z & 0xffffffffL);
    }

    private static boolean oversize(AcceptedStructure box) {
        return ((box.maxX() >> SHIFT) - (box.minX() >> SHIFT) + 1L)
            * ((box.maxZ() >> SHIFT) - (box.minZ() >> SHIFT) + 1L) > MAX_TILES;
    }

    private final java.util.ArrayDeque<Integer> freeSlots = new java.util.ArrayDeque<>();

    public int add(AcceptedStructure box) {
        int slot;
        if (freeSlots.isEmpty()) {
            slot = all.size();
            all.add(box);
        } else {
            slot = freeSlots.pop();
            all.set(slot, box);
        }
        if (oversize(box)) {
            large.add(box);
        } else {
            for (int x = box.minX() >> SHIFT; x <= box.maxX() >> SHIFT; x++) {
                for (int z = box.minZ() >> SHIFT; z <= box.maxZ() >> SHIFT; z++) {
                    long key = tile(x, z);
                    var bucket = tiles.get(key);
                    if (bucket == null) {
                        bucket = new ArrayList<>(2);
                        tiles.put(key, bucket);
                    }
                    bucket.add(box);
                }
            }
        }
        if (sections != null) expand(box);
        return slot;
    }

    public AcceptedStructure conflict(AcceptedStructure box) {
        if (oversize(box)) return first(all, box);
        if (!large.isEmpty()) {
            var hit = first(large, box);
            if (hit != null) return hit;
        }
        for (int x = box.minX() >> SHIFT; x <= box.maxX() >> SHIFT; x++) {
            for (int z = box.minZ() >> SHIFT; z <= box.maxZ() >> SHIFT; z++) {
                var bucket = tiles.get(tile(x, z));
                if (bucket == null) continue;
                var hit = first(bucket, box);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static AcceptedStructure first(List<AcceptedStructure> bucket, AcceptedStructure a) {
        for (int i = 0; i < bucket.size(); i++) {
            var b = bucket.get(i);
            if (intersects(a, b)) return b;
        }
        return null;
    }

    private static boolean intersects(AcceptedStructure a, AcceptedStructure b) {
        return b != null && a.maxX() >= b.minX() && a.minX() <= b.maxX()
            && a.maxZ() >= b.minZ() && a.minZ() <= b.maxZ()
            && a.maxY() >= b.minY() && a.minY() <= b.maxY();
    }

    // 仅首次冲突可能被替换时才收集其余冲突，跨区域重复命中按对象身份去重。
    public java.util.Set<AcceptedStructure> conflicts(AcceptedStructure box) {
        var hits = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<AcceptedStructure, Boolean>());
        if (oversize(box)) {
            collect(hits, all, box);
        } else {
            collect(hits, large, box);
            for (int x = box.minX() >> SHIFT; x <= box.maxX() >> SHIFT; x++) {
                for (int z = box.minZ() >> SHIFT; z <= box.maxZ() >> SHIFT; z++) {
                    var bucket = tiles.get(tile(x, z));
                    if (bucket != null) collect(hits, bucket, box);
                }
            }
        }
        return hits;
    }

    private static void collect(java.util.Set<AcceptedStructure> hits, List<AcceptedStructure> list, AcceptedStructure a) {
        for (var b : list) if (intersects(a, b)) hits.add(b);
    }

    public void remove(PendingStart ticket) {
        var box = ticket.box;
        if (all.get(ticket.slot) != box) throw new IllegalStateException("Stale structure claim");
        all.set(ticket.slot, null);
        freeSlots.push(ticket.slot);
        if (oversize(box)) {
            large.remove(box);
        } else {
            for (int x = box.minX() >> SHIFT; x <= box.maxX() >> SHIFT; x++) {
                for (int z = box.minZ() >> SHIFT; z <= box.maxZ() >> SHIFT; z++) {
                    long key = tile(x, z);
                    var bucket = tiles.get(key);
                    bucket.remove(box);
                    if (bucket.isEmpty()) tiles.remove(key);
                }
            }
        }
        // 替换只允许删除没有任何受保护重叠的旧起点。兼容表按受影响范围修正。
        if (sections != null) {
            for (int x = box.minX(); x <= box.maxX(); x++) {
                for (int y = box.minY(); y <= box.maxY(); y++) {
                    for (int z = box.minZ(); z <= box.maxZ(); z++) {
                        sections.remove(net.minecraft.util.math.ChunkSectionPos.asLong(x, y, z));
                    }
                }
            }
            for (var remaining : conflicts(box)) expand(remaining);
        }
    }

    // 兼容旧查询接口，仅外部调用时展开。正常生成、定位和读档均不需要逐区段建表。
    public Map<Long, StructureSectionClaim> sections() {
        if (sections == null) {
            sections = new ConcurrentHashMap<>();
            for (var box : all) if (box != null) expand(box);
        }
        return sections;
    }

    private void expand(AcceptedStructure box) {
        var claim = new StructureSectionClaim(System.nanoTime(), box.structureId().toString(), box.center());
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int y = box.minY(); y <= box.maxY(); y++) {
                for (int z = box.minZ(); z <= box.maxZ(); z++) {
                    sections.putIfAbsent(net.minecraft.util.math.ChunkSectionPos.asLong(x, y, z), claim);
                }
            }
        }
    }
}
