package org.hp.structurenooverlap.data;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockBox;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.PersistentState;

import org.hp.structurenooverlap.world.PendingStart;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class AcceptedStructuresData extends RevisionData {

    private static final String STATE_ID = "accepted_structures";

    public static final PersistentState.Type<AcceptedStructuresData> TYPE = new PersistentState.Type<>(
        AcceptedStructuresData::new,
        AcceptedStructuresData::load,
        null
    );

    private final Map<String, AcceptedStructure> acceptedStructures = new LinkedHashMap<>();

    private final Map<AcceptedStructure, PendingStart> pending = new java.util.IdentityHashMap<>();

    public synchronized void track(PendingStart ticket) {
        pending.put(ticket.box, ticket);
    }

    public synchronized PendingStart pending(AcceptedStructure box) {
        return pending.get(box);
    }

    public synchronized void commit(PendingStart ticket) {
        if (pending.remove(ticket.box) != null) ticket.finish(false);
    }

    public synchronized void pin(Identifier id, ChunkPos pos) {
        if (pending.isEmpty()) return;
        var box = acceptedStructures.get(id + "|" + pos.toLong());
        if (box != null) {
            var ticket = pending.get(box);
            if (ticket != null) commit(ticket);
        }
    }

    public synchronized void replace(PendingStart ticket) {
        var box = ticket.box;
        pending.remove(box);
        ticket.finish(true);
        acceptedStructures.remove(box.structureId() + "|" + box.chunkPos().toLong());
        markDirty();
    }

    public static AcceptedStructure bounds(Identifier structureId, ChunkPos chunkPos, BlockBox boundingBox) {
        return new AcceptedStructure(
            structureId,
            chunkPos,
            boundingBox.getCenter().asLong(),
            boundingBox.getMinX() >> 4,
            boundingBox.getMinY() >> 4,
            boundingBox.getMinZ() >> 4,
            boundingBox.getMaxX() >> 4,
            boundingBox.getMaxY() >> 4,
            boundingBox.getMaxZ() >> 4
        );
    }

    public void recordAccepted(Identifier structureId, ChunkPos chunkPos, BlockBox boundingBox) {
        recordAccepted(bounds(structureId, chunkPos, boundingBox));
    }

    public synchronized boolean contains(Identifier id, ChunkPos pos) {
        return acceptedStructures.containsKey(id + "|" + pos.toLong());
    }

    public synchronized void recordAccepted(AcceptedStructure entry) {
        String key = entry.structureId() + "|" + entry.chunkPos().toLong();
        if (acceptedStructures.putIfAbsent(key, entry) == null) {
            markDirty();
        }
    }

    public synchronized List<AcceptedStructure> getAcceptedStructures() {
        return List.copyOf(acceptedStructures.values());
    }

    @Override
    public NbtCompound writeNbt(NbtCompound nbt, RegistryWrapper.WrapperLookup registryLookup) {
        NbtList list = new NbtList();
        for (AcceptedStructure accepted : snapshot()) {
            NbtCompound structureNbt = new NbtCompound();
            structureNbt.putString("structure", accepted.structureId().toString());
            structureNbt.putLong("chunk", accepted.chunkPos().toLong());
            structureNbt.putLong("center", accepted.center());
            structureNbt.putIntArray("bounds", accepted.bounds());
            list.add(structureNbt);
        }
        nbt.put("accepted", list);
        return nbt;
    }

    private static AcceptedStructuresData load(NbtCompound nbt, RegistryWrapper.WrapperLookup registryLookup) {
        AcceptedStructuresData data = new AcceptedStructuresData();
        NbtList list = nbt.getList("accepted", 10);
        for (int i = 0; i < list.size(); i++) {
            NbtCompound structureNbt = list.getCompound(i);
            Identifier structureId = Identifier.tryParse(structureNbt.getString("structure"));
            int[] bounds = structureNbt.getIntArray("bounds");
            if (structureId == null || bounds.length != 6) {
                continue;
            }
            ChunkPos chunkPos = new ChunkPos(structureNbt.getLong("chunk"));
            AcceptedStructure accepted = new AcceptedStructure(
                structureId,
                chunkPos,
                structureNbt.getLong("center"),
                bounds[0], bounds[1], bounds[2], bounds[3], bounds[4], bounds[5]
            );
            data.acceptedStructures.put(structureId + "|" + chunkPos.toLong(), accepted);
        }
        return data;
    }

    public static AcceptedStructuresData get(ServerWorld world) {
        return world.getPersistentStateManager().getOrCreate(TYPE, STATE_ID);
    }

    public record AcceptedStructure(
        Identifier structureId,
        ChunkPos chunkPos,
        long center,
        int minX,
        int minY,
        int minZ,
        int maxX,
        int maxY,
        int maxZ
    ) {
        public int[] bounds() {
            return new int[]{minX, minY, minZ, maxX, maxY, maxZ};
        }
    }
    private synchronized List<AcceptedStructure> snapshot() {
        // 世界存档和区块存档的先后顺序不固定，进入任一快照后便不能再撤回起点。
        if (!pending.isEmpty()) {
            for (var ticket : pending.values()) ticket.finish(false);
            pending.clear();
        }
        snapshotTaken();
        return List.copyOf(acceptedStructures.values());
    }
}
