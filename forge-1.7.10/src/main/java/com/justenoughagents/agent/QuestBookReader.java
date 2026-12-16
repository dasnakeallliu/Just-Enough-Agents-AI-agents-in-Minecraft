package com.justenoughagents.agent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Pure Java 8 reader for Minecraft 1.12.2 quest books:
 * - Better Questing (config/betterquesting/DefaultQuests.json AND split DefaultQuests/ folder)
 * - FTB Quests 1.12.2 (config/ftbquests/normal/chapters/*.snbt)
 * - HQM (config/hqm/default/sets/*.json)
 */
public final class QuestBookReader {
    private QuestBookReader() {
    }

    public static String searchQuests(Path gameDir, String query, int limit) {
        if (gameDir == null) return "Game directory unavailable.";
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(limit <= 0 ? 12 : limit, 25));

        List<String> results = new ArrayList<String>();
        readBetterQuesting(gameDir, q, cap, results);
        if (results.size() < cap) {
            readFtbQuests112(gameDir, q, cap - results.size(), results);
        }
        if (results.size() < cap) {
            readHqmQuests(gameDir, q, cap - results.size(), results);
        }

        if (results.isEmpty()) {
            return q.isEmpty()
                    ? "No Better Questing, FTB Quests, or HQM quest files found under config/."
                    : "No quests matching '" + query + "' found in Better Questing / FTB Quests / HQM.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Quest Book Matches (").append(results.size()).append("):\n");
        for (String r : results) {
            sb.append(r).append("\n");
        }
        return sb.toString().trim();
    }

    private static void readBetterQuesting(Path gameDir, String q, int cap, List<String> out) {
        Path bqRoot = gameDir.resolve("config").resolve("betterquesting");
        if (!Files.isDirectory(bqRoot)) return;

        // 1. Classic single-file Better Questing: config/betterquesting/DefaultQuests.json
        Path singleFile = bqRoot.resolve("DefaultQuests.json");
        if (Files.isRegularFile(singleFile)) {
            try {
                String raw = new String(Files.readAllBytes(singleFile), StandardCharsets.UTF_8);
                JsonElement rootEl = new JsonParser().parse(raw);
                if (rootEl.isJsonObject()) {
                    JsonObject root = rootEl.getAsJsonObject();
                    JsonObject db = getObject(root, "questDatabase:9", "questDatabase");
                    if (db != null) {
                        for (Map.Entry<String, JsonElement> e : db.entrySet()) {
                            if (out.size() >= cap) return;
                            if (!e.getValue().isJsonObject()) continue;
                            String formatted = formatBqQuest(e.getValue().getAsJsonObject(), q);
                            if (formatted != null) out.add(formatted);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. Better Questing Unofficial (BQU) split folder: config/betterquesting/DefaultQuests/Quests/**/*.json
        Path splitQuests = bqRoot.resolve("DefaultQuests").resolve("Quests");
        if (Files.isDirectory(splitQuests) && out.size() < cap) {
            try (Stream<Path> walk = Files.walk(splitQuests, 6)) {
                List<Path> files = walk.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                        .collect(Collectors.<Path>toList());
                for (Path f : files) {
                    if (out.size() >= cap) break;
                    try {
                        String raw = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                        if (!q.isEmpty() && !raw.toLowerCase(Locale.ROOT).contains(q)) continue;
                        JsonElement el = new JsonParser().parse(raw);
                        if (el.isJsonObject()) {
                            String formatted = formatBqQuest(el.getAsJsonObject(), q);
                            if (formatted != null) out.add(formatted);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static String formatBqQuest(JsonObject questObj, String q) {
        JsonObject props = getObject(questObj, "properties:10", "properties");
        JsonObject bq = props != null ? getObject(props, "betterquesting:10", "betterquesting") : null;
        String name = bq != null ? getString(bq, "name:8", "name") : "";
        String desc = bq != null ? getString(bq, "desc:8", "desc") : "";
        String questId = getString(questObj, "questID:3", "questID");

        // Extract required item IDs from tasks:9
        List<String> reqItems = new ArrayList<String>();
        JsonObject tasks = getObject(questObj, "tasks:9", "tasks");
        if (tasks != null) {
            for (Map.Entry<String, JsonElement> te : tasks.entrySet()) {
                if (!te.getValue().isJsonObject()) continue;
                JsonObject tObj = te.getValue().getAsJsonObject();
                JsonObject reqs = getObject(tObj, "requiredItems:9", "requiredItems");
                if (reqs != null) {
                    for (Map.Entry<String, JsonElement> ie : reqs.entrySet()) {
                        if (!ie.getValue().isJsonObject()) continue;
                        JsonObject itemObj = ie.getValue().getAsJsonObject();
                        String itemId = getString(itemObj, "id:8", "id");
                        String dmg = getString(itemObj, "Damage:2", "Damage");
                        String cnt = getString(itemObj, "Count:3", "Count");
                        if (!itemId.isEmpty()) {
                            String full = itemId + (!dmg.isEmpty() && !"0".equals(dmg) ? "@" + dmg : "");
                            if (!cnt.isEmpty() && !"1".equals(cnt)) full += " x" + cnt;
                            if (reqItems.size() < 6) reqItems.add(full);
                        }
                    }
                }
            }
        }

        String searchable = (name + " " + desc + " " + String.join(" ", reqItems)).toLowerCase(Locale.ROOT);
        if (!q.isEmpty() && !searchable.contains(q)) {
            return null;
        }
        if (name.isEmpty() && desc.isEmpty() && reqItems.isEmpty()) {
            return null;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("• [BQ");
        if (!questId.isEmpty()) sb.append(" #").append(questId);
        sb.append("] ").append(name.isEmpty() ? "(Untitled Quest)" : stripMcColors(name));
        if (!reqItems.isEmpty()) {
            sb.append(" | Requires: ").append(String.join(", ", reqItems));
        }
        if (!desc.isEmpty()) {
            String cleanDesc = stripMcColors(desc).replaceAll("\\s+", " ").trim();
            if (cleanDesc.length() > 180) cleanDesc = cleanDesc.substring(0, 180) + "...";
            sb.append("\n  ").append(cleanDesc);
        }
        return sb.toString();
    }

    private static void readFtbQuests112(Path gameDir, String q, int cap, List<String> out) {
        Path ftbDir = gameDir.resolve("config").resolve("ftbquests");
        if (!Files.isDirectory(ftbDir)) return;
        try (Stream<Path> walk = Files.walk(ftbDir, 6)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".snbt"))
                    .collect(Collectors.<Path>toList());
            for (Path f : files) {
                if (out.size() >= cap) break;
                try {
                    String raw = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                    if (!q.isEmpty() && !raw.toLowerCase(Locale.ROOT).contains(q)) continue;
                    String title = extractSnbtField(raw, "title");
                    String rel = ftbDir.relativize(f).toString().replace('\\', '/');
                    String snippet = raw.replaceAll("\\s+", " ").trim();
                    if (snippet.length() > 160) snippet = snippet.substring(0, 160) + "...";
                    out.add("• [FTBQuests] " + (title.isEmpty() ? rel : stripMcColors(title)) + " (" + rel + ")\n  " + snippet);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void readHqmQuests(Path gameDir, String q, int cap, List<String> out) {
        Path hqmDir = gameDir.resolve("config").resolve("hqm");
        if (!Files.isDirectory(hqmDir)) return;
        try (Stream<Path> walk = Files.walk(hqmDir, 5)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .collect(Collectors.<Path>toList());
            for (Path f : files) {
                if (out.size() >= cap) break;
                try {
                    String raw = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                    if (!q.isEmpty() && !raw.toLowerCase(Locale.ROOT).contains(q)) continue;
                    String rel = hqmDir.relativize(f).toString().replace('\\', '/');
                    out.add("• [HQM] " + rel);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static JsonObject getObject(JsonObject parent, String key1, String key2) {
        if (parent == null) return null;
        if (parent.has(key1) && parent.get(key1).isJsonObject()) return parent.getAsJsonObject(key1);
        if (parent.has(key2) && parent.get(key2).isJsonObject()) return parent.getAsJsonObject(key2);
        return null;
    }

    private static String getString(JsonObject parent, String key1, String key2) {
        if (parent == null) return "";
        if (parent.has(key1) && parent.get(key1).isJsonPrimitive()) return parent.get(key1).getAsString();
        if (parent.has(key2) && parent.get(key2).isJsonPrimitive()) return parent.get(key2).getAsString();
        return "";
    }

    private static String extractSnbtField(String raw, String field) {
        int idx = raw.indexOf(field + ":");
        if (idx < 0) return "";
        int q1 = raw.indexOf('"', idx);
        if (q1 < 0) return "";
        int q2 = raw.indexOf('"', q1 + 1);
        return q2 > q1 ? raw.substring(q1 + 1, q2) : "";
    }

    private static String stripMcColors(String s) {
        return s == null ? "" : s.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
    }
}
