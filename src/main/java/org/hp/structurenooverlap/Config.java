package org.hp.structurenooverlap;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class Config {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("structurenooverlap.json");

    public static volatile boolean preferLargerStructures = true;
    private static volatile java.util.Map<String, Integer> structurePriorities = java.util.Map.of();

    public static int priorityOf(String id) {
        return structurePriorities.getOrDefault(id, 0);
    }

    private static boolean validPriority(Object input) {
        if (!(input instanceof String value)) return false;
        int split = value.lastIndexOf('=');
        if (split < 1 || !value.substring(0, split).trim().matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) return false;
        try {
            Integer.parseInt(value.substring(split + 1).trim());
            return true;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static void loadPriorities(List<? extends String> values) {
        var result = new java.util.LinkedHashMap<String, Integer>();
        for (String value : values) {
            if (!validPriority(value)) continue;
            int split = value.lastIndexOf('=');
            result.put(value.substring(0, split).trim(), Integer.parseInt(value.substring(split + 1).trim()));
        }
        structurePriorities = java.util.Collections.unmodifiableMap(result);
    }

    public static boolean preventStructureOverlap = true;
    public static int maxCancelledRecords = 1000;
    public static List<String> structureWhitelist = List.of("minecraft:stronghold");
    public static List<String> namespaceWhitelist = List.of("cataclysm", "bosses_of_mass_destruction");
    public static boolean logCancelledStructures = true;

    public static boolean isWhitelisted(Identifier structureId) {
        String namespace = structureId.getNamespace();
        if (namespaceWhitelist.contains(namespace)) {
            return true;
        }

        String fullId = structureId.toString();
        if (structureWhitelist.contains(fullId)) {
            return true;
        }

        return false;
    }

    public static void load() {
        if (Files.notExists(CONFIG_PATH)) {
            save();
            return;
        }

        try (Reader reader = Files.newBufferedReader(CONFIG_PATH, StandardCharsets.UTF_8)) {
            JsonElement root = JsonParser.parseReader(reader);
            if (!root.isJsonObject()) {
                LOGGER.warn("Ignoring invalid StructureNoOverlap config because the root is not an object");
                save();
                return;
            }

            JsonObject config = root.getAsJsonObject();
            preventStructureOverlap = readBoolean(config, "preventStructureOverlap", true);
            preferLargerStructures = readBoolean(config, "preferLargerStructures", true);
            loadPriorities(readStringList(config, "structurePriorities"));
            if (!config.has("preferLargerStructures") || !config.has("structurePriorities")) {
                if (!config.has("preferLargerStructures")) config.addProperty("preferLargerStructures", true);
                if (!config.has("structurePriorities")) config.add("structurePriorities", new JsonArray());
                try {
                    Files.writeString(CONFIG_PATH, GSON.toJson(config), StandardCharsets.UTF_8);
                } catch (IOException error) {
                    LOGGER.warn("Could not update structure priority defaults", error);
                }
            }
            maxCancelledRecords = readInteger(config, "maxCancelledRecords", 1000, 100, 10000);
            structureWhitelist = readStructureWhitelist(config);
            namespaceWhitelist = readNamespaceWhitelist(config);
            logCancelledStructures = readBoolean(config, "logCancelledStructures", true);
        } catch (IOException | RuntimeException exception) {
            LOGGER.error("Failed to load StructureNoOverlap config", exception);
            save();
        }
    }

    public static void save() {
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            JsonObject config = new JsonObject();
            config.addProperty("preventStructureOverlap", preventStructureOverlap);
            config.addProperty("preferLargerStructures", preferLargerStructures);
            JsonArray priorities = new JsonArray();
            structurePriorities.forEach((id, rank) -> priorities.add(id + "=" + rank));
            config.add("structurePriorities", priorities);
            config.addProperty("maxCancelledRecords", maxCancelledRecords);
            config.add("structureWhitelist", toJsonArray(structureWhitelist));
            config.add("namespaceWhitelist", toJsonArray(namespaceWhitelist));
            config.addProperty("logCancelledStructures", logCancelledStructures);
            try (Writer writer = Files.newBufferedWriter(CONFIG_PATH, StandardCharsets.UTF_8)) {
                GSON.toJson(config, writer);
            }
        } catch (IOException exception) {
            LOGGER.error("Failed to save StructureNoOverlap config", exception);
        }
    }

    private static boolean readBoolean(JsonObject config, String key, boolean defaultValue) {
        JsonElement value = config.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()
            ? value.getAsBoolean()
            : defaultValue;
    }

    private static int readInteger(JsonObject config, String key, int defaultValue, int minimum, int maximum) {
        try {
            JsonElement value = config.get(key);
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
                return defaultValue;
            }
            return Math.max(minimum, Math.min(maximum, value.getAsInt()));
        } catch (RuntimeException exception) {
            return defaultValue;
        }
    }

    private static List<String> readStructureWhitelist(JsonObject config) {
        List<String> values = readStringList(config, "structureWhitelist");
        return values.stream().filter(Config::validateStructureId).toList();
    }

    private static List<String> readNamespaceWhitelist(JsonObject config) {
        List<String> values = readStringList(config, "namespaceWhitelist");
        return values.stream().filter(Config::validateNamespace).toList();
    }

    private static List<String> readStringList(JsonObject config, String key) {
        JsonElement value = config.get(key);
        if (value == null || !value.isJsonArray()) {
            return List.of();
        }

        List<String> values = new ArrayList<>();
        for (JsonElement element : value.getAsJsonArray()) {
            if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
                values.add(element.getAsString());
            }
        }
        return List.copyOf(values);
    }

    private static JsonArray toJsonArray(List<String> values) {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array;
    }

    private static boolean validateStructureId(String id) {
        return id.contains(":") && Identifier.tryParse(id) != null;
    }

    private static boolean validateNamespace(String namespace) {
        return !namespace.isEmpty() && namespace.matches("[a-z0-9_.-]+");
    }
}
