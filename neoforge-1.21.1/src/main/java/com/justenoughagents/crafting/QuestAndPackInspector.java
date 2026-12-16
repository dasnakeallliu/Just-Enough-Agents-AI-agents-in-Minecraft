package com.justenoughagents.crafting;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Sandboxed read-only reader for:
 * 1. Modpack creator notice file: `jeapack.md` (checked in <gameDir>/jeapack.md, config/jeapack.md, kubejs/jeapack.md)
 * 2. FTB Quests chapters (`config/ftbquests/quests/chapters/**.snbt`)
 * 3. Better Questing quest databases (`config/betterquesting/DefaultQuests.json` and `DefaultQuests/**.json`)
 *
 * Zero hard mod dependencies — degrades cleanly when a quest mod is not installed.
 */
public final class QuestAndPackInspector {
    private static final Pattern SNBT_TITLE = Pattern.compile("(?m)^\\s*title\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_SUBTITLE = Pattern.compile("(?m)^\\s*subtitle\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_ITEM = Pattern.compile("item\\s*:\\s*\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"");
    private static final Pattern SNBT_ID = Pattern.compile("(?m)^\\s*id\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_QUOTED = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");

    public record QuestSummary(
            String source,
            String chapter,
            String id,
            String title,
            String description,
            List<String> items
    ) {
    }

    private QuestAndPackInspector() {
    }

    /**
     * Locates the modpack creator's `jeapack.md` file if present.
     */
    public static Optional<Path> findJeapackFile(Path gameDir) {
        if (gameDir == null) return Optional.empty();
        Path normRoot = gameDir.toAbsolutePath().normalize();
        List<Path> candidates = new ArrayList<>();
        String configured = com.justenoughagents.config.JeaModpackConfig.getJeapackGuidePath();
        if (configured != null && !configured.isBlank()) {
            Path custom = normRoot.resolve(configured).normalize();
            if (custom.startsWith(normRoot)) {
                candidates.add(custom);
            }
        }
        candidates.add(normRoot.resolve("jeapack.md"));
        candidates.add(normRoot.resolve("JEAPACK.md"));
        candidates.add(normRoot.resolve("config").resolve("jeapack.md"));
        candidates.add(normRoot.resolve("kubejs").resolve("jeapack.md"));
        for (Path p : candidates) {
            if (Files.isRegularFile(p) && !Files.isSymbolicLink(p)) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }

    public static String readJeapackGuide(Path gameDir, int maxChars) {
        Optional<Path> opt = findJeapackFile(gameDir);
        if (opt.isEmpty()) {
            return "";
        }
        try {
            String raw = Files.readString(opt.get(), StandardCharsets.UTF_8).trim();
            if (raw.isEmpty()) return "";
            if (raw.length() > maxChars) {
                return raw.substring(0, maxChars) + "\n...(jeapack.md truncated)";
            }
            return raw;
        } catch (IOException e) {
            return "";
        }
    }

    public static String buildJeapackPromptSection(Path gameDir, int maxChars) {
        String content = readJeapackGuide(gameDir, maxChars);
        if (content.isBlank()) return "";
        return "\n\n## Modpack Creator Guide (jeapack.md)\n"
                + "The modpack author provided the following pack-specific instructions and notes. Follow them closely:\n"
                + content + "\n";
    }

    /**
     * Lists quest chapters (when query is blank) or searches FTB Quests & Better Questing quests by keyword/item/chapter.
     */
    public static String inspectQuests(Path gameDir, String query, int limit) {
        if (gameDir == null) {
            return "Error: game directory unavailable.";
        }
        List<QuestSummary> all = new ArrayList<>();
        Set<String> chapters = new LinkedHashSet<>();

        parseFtbQuests(gameDir, all, chapters);
        parseBetterQuesting(gameDir, all, chapters);

        if (all.isEmpty()) {
            return "No FTB Quests (config/ftbquests/quests/chapters/*.snbt) or Better Questing (config/betterquesting/DefaultQuests.json) files found in this instance.";
        }

        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int maxResults = Math.max(1, Math.min(limit, 20));

        if (q.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            sb.append("Detected ").append(all.size()).append(" quest(s) across ").append(chapters.size()).append(" chapter(s)/line(s):\n");
            int shown = 0;
            for (String ch : chapters) {
                long count = all.stream().filter(qs -> qs.chapter().equals(ch)).count();
                sb.append(" - ").append(ch).append(" (").append(count).append(" quests)\n");
                if (++shown >= 30) {
                    sb.append("... (").append(chapters.size() - shown).append(" more chapters)\n");
                    break;
                }
            }
            sb.append("Tip: Call inspect_quests(query=\"<keyword or item_id>\") to read specific quest details.");
            return sb.toString();
        }

        List<QuestSummary> matches = new ArrayList<>();
        for (QuestSummary qs : all) {
            boolean hit = qs.title().toLowerCase(Locale.ROOT).contains(q)
                    || qs.chapter().toLowerCase(Locale.ROOT).contains(q)
                    || qs.description().toLowerCase(Locale.ROOT).contains(q)
                    || qs.items().stream().anyMatch(it -> it.toLowerCase(Locale.ROOT).contains(q));
            if (hit) {
                matches.add(qs);
                if (matches.size() >= maxResults) break;
            }
        }

        if (matches.isEmpty()) {
            return "Searched " + all.size() + " quest(s): no matches for '" + query + "'.";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Found ").append(matches.size()).append(" matching quest(s) for '").append(query).append("':\n");
        for (QuestSummary qs : matches) {
            sb.append(" - [").append(qs.source()).append(" | ").append(qs.chapter()).append("] ")
                    .append(qs.title().isBlank() ? qs.id() : qs.title()).append("\n");
            if (!qs.description().isBlank()) {
                String d = qs.description().replaceAll("\\s+", " ");
                if (d.length() > 220) d = d.substring(0, 220) + "...";
                sb.append("   Desc: ").append(d).append("\n");
            }
            if (!qs.items().isEmpty()) {
                int cap = Math.min(qs.items().size(), 8);
                sb.append("   Items/Tasks: ").append(String.join(", ", qs.items().subList(0, cap)));
                if (qs.items().size() > cap) sb.append(" (+").append(qs.items().size() - cap).append(" more)");
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    // ---- FTB Quests SNBT Parser ----
    private static void parseFtbQuests(Path gameDir, List<QuestSummary> out, Set<String> chapters) {
        Path chaptersDir = gameDir.resolve("config").resolve("ftbquests").resolve("quests").resolve("chapters");
        if (!Files.isDirectory(chaptersDir)) return;

        List<Path> snbtFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(chaptersDir, 4)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
                    .forEach(snbtFiles::add);
        } catch (IOException ignored) {
            return;
        }
        snbtFiles.sort(Comparator.comparing(p -> p.getFileName().toString()));

        for (Path file : snbtFiles) {
            try {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                String fallbackChapter = file.getFileName().toString().replace(".snbt", "");
                int questsIdx = text.indexOf("quests:");
                String header = questsIdx > 0 ? text.substring(0, questsIdx) : text;
                String chapterTitle = matchFirst(SNBT_TITLE, header).orElse(fallbackChapter);
                chapters.add(chapterTitle);

                if (questsIdx < 0) continue;
                int arrStart = text.indexOf('[', questsIdx);
                if (arrStart < 0) continue;

                List<String> questBlocks = extractTopLevelBraceBlocks(text, arrStart + 1);
                for (String qb : questBlocks) {
                    String qId = matchFirst(SNBT_ID, qb).orElse("quest");
                    String qTitle = matchFirst(SNBT_TITLE, qb).orElse("");
                    String qSub = matchFirst(SNBT_SUBTITLE, qb).orElse("");
                    String qDesc = extractSnbtStringArray(qb, "description");
                    if (!qSub.isBlank()) {
                        qDesc = qDesc.isBlank() ? qSub : qSub + " — " + qDesc;
                    }

                    Set<String> items = new LinkedHashSet<>();
                    Matcher im = SNBT_ITEM.matcher(qb);
                    while (im.find()) {
                        items.add(im.group(1));
                    }
                    if (qTitle.isBlank() && !items.isEmpty()) {
                        qTitle = items.iterator().next();
                    }
                    out.add(new QuestSummary("FTB Quests", chapterTitle, qId, qTitle, qDesc, new ArrayList<>(items)));
                }
            } catch (IOException ignored) {
            }
        }
    }

    private static List<String> extractTopLevelBraceBlocks(String text, int startIdx) {
        List<String> blocks = new ArrayList<>();
        int depth = 0;
        int blockStart = -1;
        boolean inStr = false;
        boolean escape = false;

        for (int i = startIdx; i < text.length(); i++) {
            char c = text.charAt(i);
            if (escape) {
                escape = false;
                continue;
            }
            if (c == '\\' && inStr) {
                escape = true;
                continue;
            }
            if (c == '"') {
                inStr = !inStr;
                continue;
            }
            if (inStr) continue;

            if (c == ']' && depth == 0) {
                break; // end of quests: [ ... ] array
            }
            if (c == '{') {
                if (depth == 0) blockStart = i;
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0 && blockStart >= 0) {
                    blocks.add(text.substring(blockStart, i + 1));
                    blockStart = -1;
                }
            }
        }
        return blocks;
    }

    private static String extractSnbtStringArray(String block, String key) {
        int idx = block.indexOf(key + ":");
        if (idx < 0) return "";
        int open = block.indexOf('[', idx);
        if (open < 0) return "";
        int close = block.indexOf(']', open);
        if (close < 0) return "";
        String slice = block.substring(open + 1, close);
        List<String> parts = new ArrayList<>();
        Matcher m = SNBT_QUOTED.matcher(slice);
        while (m.find()) {
            String s = m.group(1).replace("\\\"", "\"").replaceAll("&[0-9a-fk-or]", "").trim();
            if (!s.isEmpty()) parts.add(s);
        }
        return String.join(" ", parts);
    }

    private static Optional<String> matchFirst(Pattern p, String text) {
        Matcher m = p.matcher(text);
        if (m.find()) {
            return Optional.of(m.group(1).replaceAll("&[0-9a-fk-or]", "").trim());
        }
        return Optional.empty();
    }

    // ---- Better Questing JSON Parser ----
    private static void parseBetterQuesting(Path gameDir, List<QuestSummary> out, Set<String> chapters) {
        Path bqDir = gameDir.resolve("config").resolve("betterquesting");
        if (!Files.isDirectory(bqDir)) return;

        List<Path> jsonFiles = new ArrayList<>();
        Path mainDb = bqDir.resolve("DefaultQuests.json");
        if (Files.isRegularFile(mainDb)) {
            jsonFiles.add(mainDb);
        }
        Path splitDir = bqDir.resolve("DefaultQuests");
        if (Files.isDirectory(splitDir)) {
            try (Stream<Path> walk = Files.walk(splitDir, 4)) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                        .forEach(jsonFiles::add);
            } catch (IOException ignored) {
            }
        }

        for (Path file : jsonFiles) {
            try {
                JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) continue;
                JsonObject root = parsed.getAsJsonObject();

                // Standard Better Questing DefaultQuests.json has questDatabase:9
                JsonObject db = getObjectByPrefix(root, "questDatabase");
                if (db != null) {
                    chapters.add("Better Questing");
                    for (Map.Entry<String, JsonElement> entry : db.entrySet()) {
                        if (!entry.getValue().isJsonObject()) continue;
                        parseBqQuestObject(entry.getKey(), "Better Questing", entry.getValue().getAsJsonObject(), out);
                    }
                } else if (getObjectByPrefix(root, "properties") != null) {
                    // Split Better Questing quest file
                    String chapter = file.getParent() != null ? file.getParent().getFileName().toString() : "Better Questing";
                    chapters.add(chapter);
                    parseBqQuestObject(file.getFileName().toString(), chapter, root, out);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static void parseBqQuestObject(String id, String chapter, JsonObject qObj, List<QuestSummary> out) {
        String title = "";
        String desc = "";
        JsonObject props = getObjectByPrefix(qObj, "properties");
        if (props != null) {
            JsonObject bq = getObjectByPrefix(props, "betterquesting");
            if (bq != null) {
                title = getStringByPrefix(bq, "name");
                desc = getStringByPrefix(bq, "desc");
            }
        }

        Set<String> items = new LinkedHashSet<>();
        collectBqItemIds(getObjectByPrefix(qObj, "tasks"), items);
        collectBqItemIds(getObjectByPrefix(qObj, "rewards"), items);

        if (!title.isBlank() || !desc.isBlank() || !items.isEmpty()) {
            out.add(new QuestSummary("Better Questing", chapter, id, title, desc, new ArrayList<>(items)));
        }
    }

    private static void collectBqItemIds(JsonElement el, Set<String> items) {
        if (el == null || el.isJsonNull()) return;
        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            String itemId = getStringByPrefix(o, "id");
            if (itemId.contains(":")) {
                items.add(itemId);
            }
            for (Map.Entry<String, JsonElement> e : o.entrySet()) {
                collectBqItemIds(e.getValue(), items);
            }
        } else if (el.isJsonArray()) {
            for (JsonElement child : el.getAsJsonArray()) {
                collectBqItemIds(child, items);
            }
        }
    }

    private static JsonObject getObjectByPrefix(JsonObject obj, String prefix) {
        if (obj == null) return null;
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            if ((e.getKey().equals(prefix) || e.getKey().startsWith(prefix + ":")) && e.getValue().isJsonObject()) {
                return e.getValue().getAsJsonObject();
            }
        }
        return null;
    }

    private static String getStringByPrefix(JsonObject obj, String prefix) {
        if (obj == null) return "";
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            if ((e.getKey().equals(prefix) || e.getKey().startsWith(prefix + ":")) && e.getValue().isJsonPrimitive()) {
                return e.getValue().getAsString().trim();
            }
        }
        return "";
    }
}
