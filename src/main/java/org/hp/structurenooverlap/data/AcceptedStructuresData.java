package org.hp.structurenooverlap.data;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.saveddata.SavedDataType;

import org.hp.structurenooverlap.world.PendingStart;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class AcceptedStructuresData extends RevisionData {

    private static final Codec<AcceptedStructure> ACCEPTED_STRUCTURE_CODEC = RecordCodecBuilder.create(instance -> instance.group(
        Identifier.CODEC.fieldOf("structure").forGetter(AcceptedStructure::structureId),
        Codec.LONG.fieldOf("chunk").forGetter(accepted -> accepted.chunkPos().pack()),
        Codec.LONG.fieldOf("center").forGetter(AcceptedStructure::center),
        Codec.INT.fieldOf("min_x").forGetter(AcceptedStructure::minX),
        Codec.INT.fieldOf("min_y").forGetter(AcceptedStructure::minY),
        Codec.INT.fieldOf("min_z").forGetter(AcceptedStructure::minZ),
        Codec.INT.fieldOf("max_x").forGetter(AcceptedStructure::maxX),
        Codec.INT.fieldOf("max_y").forGetter(AcceptedStructure::maxY),
        Codec.INT.fieldOf("max_z").forGetter(AcceptedStructure::maxZ)
    ).apply(instance, AcceptedStructuresData::decodeAccepted));

    public static final SavedDataType<AcceptedStructuresData> TYPE = new SavedDataType<>(
        Identifier.fromNamespaceAndPath("structurenooverlap", "accepted_structures"),
        AcceptedStructuresData::new,
        RecordCodecBuilder.create(instance -> instance.group(
            ACCEPTED_STRUCTURE_CODEC.listOf().fieldOf("accepted")
                .forGetter(AcceptedStructuresData::snapshot)
        ).apply(instance, AcceptedStructuresData::fromLoaded))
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
        var box = acceptedStructures.get(id + "|" + pos.pack());
        if (box != null) {
            var ticket = pending.get(box);
            if (ticket != null) commit(ticket);
        }
    }

    public synchronized void replace(PendingStart ticket) {
        var box = ticket.box;
        pending.remove(box);
        ticket.finish(true);
        acceptedStructures.remove(box.structureId() + "|" + box.chunkPos().pack());
        setDirty();
    }

    public static AcceptedStructure bounds(Identifier structureId, ChunkPos chunkPos, BoundingBox boundingBox) {
        return new AcceptedStructure(
            structureId,
            chunkPos,
            boundingBox.getCenter().asLong(),
            boundingBox.minX() >> 4,
            boundingBox.minY() >> 4,
            boundingBox.minZ() >> 4,
            boundingBox.maxX() >> 4,
            boundingBox.maxY() >> 4,
            boundingBox.maxZ() >> 4
        );
    }

    public void recordAccepted(Identifier structureId, ChunkPos chunkPos, BoundingBox boundingBox) {
        recordAccepted(bounds(structureId, chunkPos, boundingBox));
    }

    public synchronized boolean contains(Identifier id, ChunkPos pos) {
        return acceptedStructures.containsKey(id + "|" + pos.pack());
    }

    public synchronized void recordAccepted(AcceptedStructure entry) {
        String key = entry.structureId() + "|" + entry.chunkPos().pack();
        if (acceptedStructures.putIfAbsent(key, entry) == null) {
            setDirty();
        }
    }

    public synchronized List<AcceptedStructure> getAcceptedStructures() {
        return List.copyOf(acceptedStructures.values());
    }

    private static AcceptedStructuresData fromLoaded(List<AcceptedStructure> loaded) {
        AcceptedStructuresData data = new AcceptedStructuresData();
        for (AcceptedStructure accepted : loaded) {
            data.acceptedStructures.put(accepted.key(), accepted);
        }
        return data;
    }

    private static AcceptedStructure decodeAccepted(
        Identifier structureId,
        long chunk,
        long center,
        int minX,
        int minY,
        int minZ,
        int maxX,
        int maxY,
        int maxZ
    ) {
        return new AcceptedStructure(
            structureId,
            ChunkPos.unpack(chunk),
            center,
            minX,
            minY,
            minZ,
            maxX,
            maxY,
            maxZ
        );
    }

    public static AcceptedStructuresData get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(TYPE);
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
        public String key() {
            return structureId + "|" + chunkPos.pack();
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
