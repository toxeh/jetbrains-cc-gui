package com.github.claudecodegui.session;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Keeps native page boundaries and local submissions anchored to their identities. */
public final class CodexHistoryMerger {
    private CodexHistoryMerger() { }

    /** Merges an older page with the current transcript without comparing prompt text. */
    public static List<ClaudeSession.Message> merge(List<ClaudeSession.Message> older, List<ClaudeSession.Message> current) {
        List<ClaudeSession.Message> result = new ArrayList<>();
        Map<String, Integer> positions = new HashMap<>();
        for (List<ClaudeSession.Message> page : List.of(older, current)) {
            for (ClaudeSession.Message message : page) {
                String key = identity(message.raw);
                String item = itemIdentity(message.raw);
                Integer position = key == null ? null : positions.get(key);
                if (position == null && item != null) {
                    position = positions.get(item);
                }
                if (position == null) {
                    position = result.size();
                    result.add(message);
                } else {
                    JsonObject previous = result.get(position).raw;
                    // A local draft or preview must not overwrite native confirmation.
                    if (!(previous != null && string(previous, "codexItemId") != null
                            && (message.raw == null || string(message.raw, "codexItemId") == null))) {
                        result.set(position, message);
                    }
                }
                if (key != null) {
                    positions.put(key, position);
                }
                if (item != null) {
                    positions.put(item, position);
                }
            }
        }
        return result;
    }

    /** Reconciles a complete single-source load, retaining only unconfirmed work from another source. */
    public static List<ClaudeSession.Message> reconcile(List<ClaudeSession.Message> loaded, List<ClaudeSession.Message> current) {
        String source = loaded.stream().map(message -> source(message.raw)).filter(java.util.Objects::nonNull)
                .findFirst().orElse(null);
        List<ClaudeSession.Message> retained = current.stream().filter(message -> source == null
                || source.equals(source(message.raw)) || (message.raw != null
                && string(message.raw, "clientMessageId") != null && string(message.raw, "codexItemId") == null)).toList();
        return merge(loaded, retained);
    }

    /**
     * A shared-thread refresh reads the whole persisted transcript. Rollout rows from
     * older versions can lack an identity; appending them from the previous snapshot
     * would duplicate them at each focus change. Keep the live copy of identified
     * native rows (including local attachments) and any still-pending submission.
     */
    static List<ClaudeSession.Message> reconcileShared(List<ClaudeSession.Message> loaded, List<ClaudeSession.Message> current) {
        Set<String> items = new HashSet<>();
        for (ClaudeSession.Message row : loaded) {
            String item = itemIdentity(row.raw);
            if (item != null) {
                items.add(item);
            }
        }
        // A lagging writer may expose a complete page that still predates locally
        // confirmed items. The next refresh can retry without losing the live tail.
        if (!items.isEmpty() && current.stream().filter(row -> !isDisplayOnly(row)).map(row -> itemIdentity(row.raw))
                .anyMatch(item -> item != null && !items.contains(item))) {
            return current;
        }
        List<ClaudeSession.Message> retained = current.stream().filter(message ->
                message.type == ClaudeSession.Message.Type.USER && string(message.raw, "clientMessageId") != null
                        && (itemIdentity(message.raw) == null || items.contains(itemIdentity(message.raw)))).toList();
        List<ClaudeSession.Message> merged = merge(loaded, retained);
        if (current.stream().noneMatch(CodexHistoryMerger::isDisplayOnly)) {
            return merged;
        }

        // Live plan notifications and old compaction notifications may have no
        // persisted item. Restore them next to their original transcript anchor.
        Map<String, Integer> positions = new HashMap<>();
        for (int i = 0; i < merged.size(); i++) {
            String key = displayAnchor(merged.get(i));
            if (key != null) {
                positions.put(key, i);
            }
        }
        Map<Integer, List<ClaudeSession.Message>> inserts = new HashMap<>();
        int boundary = 0;
        for (ClaudeSession.Message row : current) {
            Integer position = positions.get(displayAnchor(row));
            if (position != null) {
                boundary = position + 1;
                if (isDisplayOnly(row)) {
                    // A live assistant bubble may contain both a native item and a todo.
                    merged.set(position, row);
                }
            } else if (isDisplayOnly(row)) {
                inserts.computeIfAbsent(boundary, ignored -> new ArrayList<>()).add(row);
            } else if (!isPendingSubmission(row) && boundary < loaded.size()) {
                // Older rollouts have no identifiers. Use their display order as the
                // anchor for transient markers; persisted rows still come from disk.
                boundary++;
            }
        }
        List<ClaudeSession.Message> result = new ArrayList<>();
        for (int i = 0; i <= merged.size(); i++) {
            result.addAll(inserts.getOrDefault(i, List.of()));
            if (i < merged.size()) {
                result.add(merged.get(i));
            }
        }
        return result;
    }

    private static String displayAnchor(ClaudeSession.Message row) {
        String item = itemIdentity(row.raw);
        if (item != null) {
            return item;
        }
        String id = identity(row.raw);
        return id != null ? id : displayMarker(row);
    }

    static boolean isDisplayOnly(ClaudeSession.Message row) {
        return displayMarker(row) != null;
    }

    private static String displayMarker(ClaudeSession.Message row) {
        String item = string(row.raw, "codexItemId");
        if (item != null && item.startsWith("codex-compaction-")) {
            return item;
        }
        JsonArray blocks = MessageStructure.findContentArray(row.raw);
        if (blocks != null) {
            for (JsonElement block : blocks) {
                if (!block.isJsonObject()) {
                    continue;
                }
                JsonObject tool = block.getAsJsonObject();
                String id = string(tool, "id");
                if ("todowrite".equals(string(tool, "name")) && id != null && id.startsWith("codex-plan-")) {
                    return id;
                }
            }
        }
        return null;
    }

    static boolean isPendingSubmission(ClaudeSession.Message row) {
        return row.type == ClaudeSession.Message.Type.USER && string(row.raw, "clientMessageId") != null
                && itemIdentity(row.raw) == null;
    }

    static boolean hasNativeIdentity(ClaudeSession.Message row) {
        return itemIdentity(row.raw) != null;
    }

    private static String source(JsonObject raw) {
        if (raw == null) {
            return null;
        }
        String explicit = string(raw, "historySource");
        return explicit != null ? explicit : string(raw, "codexItemId") != null ? "native" : "legacy";
    }

    /** Returns a stable submission/item key, or null for unclassified legacy rows. */
    public static String identity(JsonObject raw) {
        if (raw == null) {
            return null;
        }
        String clientId = string(raw, "clientMessageId");
        if (clientId != null && !clientId.isBlank()) {
            return "client:" + clientId;
        }
        String item = itemIdentity(raw);
        if (item != null) {
            return item;
        }
        String uuid = string(raw, "uuid");
        return uuid == null ? null : "uuid:" + uuid;
    }

    private static String itemIdentity(JsonObject raw) {
        String item = string(raw, "codexItemId");
        return item == null ? null : "item:" + string(raw, "codexThreadId") + ":" + string(raw, "codexTurnId") + ":" + item;
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }
}
