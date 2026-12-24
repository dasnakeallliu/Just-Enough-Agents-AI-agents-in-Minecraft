package com.justenoughagents.crafting;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Sandboxed read-only reader for:
 * 1. Modpack creator notice file: `jeapack.md` (checked in <gameDir>/jeapack.md, config/jeapack.md, kubejs/jeapack.md)
 * 2. FTB Quests chapters (`config/ftbquests/quests/chapters/**.snbt`) + lang (`config/ftbquests/quests/lang/en_us.snbt`)
 * 3. Better Questing / BQU quest databases (`config/betterquesting/DefaultQuests.json`, `QuestDatabase.json`,
 *    split `DefaultQuests/Quests/**`, `QuestLines/**`, and `.lang` localization files)
 *
 * Zero hard mod dependencies — degrades cleanly when a quest mod is not installed.
 */
public final class QuestAndPackInspector {
    private static final Pattern SNBT_ITEM = Pattern.compile("item\\s*:\\s*\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"");
    private static final Pattern SNBT_ITEM_OBJECT = Pattern.compile("item\\s*:\\s*\\{[^{}]*\\bid\\s*:\\s*\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"");
    private static final Pattern SNBT_INLINE_ID = Pattern.compile("\\bid\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_QUOTED = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_UUID_FIELD = Pattern.compile("(?m)^\\s*uuid\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_NAME_FIELD = Pattern.compile("(?m)^\\s*name\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_PLAYER_NAME_FIELD = Pattern.compile("(?m)^\\s*player_name\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_DISPLAY_NAME_FIELD = Pattern.compile("\"ftbteams:display_name\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_ENTRY_KEY = Pattern.compile("(?m)^\\s*(?:\"([^\"]+)\"|([A-Za-z0-9_-]+))\\s*:\\s*([^\\r\\n]+)");
    private static final Pattern SNBT_TEAM_ID = Pattern.compile("(?m)^\\s*(?:id|team_id)\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_TEAM_TYPE = Pattern.compile("(?m)^\\s*type\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_QUESTS_ARRAY = Pattern.compile("(?m)^\\s*quests\\s*:\\s*\\[");
    private static final Pattern SNBT_LANG_REF = Pattern.compile("\\{([A-Za-z0-9_.-]+)\\}");
    private static final Pattern NBT_LIST_ENTRY_KEY = Pattern.compile("^\\d+:\\d+$");
    private static final Pattern HEX_32 = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final Pattern BASE64_UUID = Pattern.compile("^[A-Za-z0-9+/_-]{22}(==)?$");
    private static final Pattern MC_FORMAT_CODE = Pattern.compile("[&§][0-9a-fk-orA-FK-OR]");
    private static final Pattern BQU_FOLDER_SUFFIX = Pattern.compile("-[A-Za-z0-9+/_-]{20,24}(==)?$");
    private static final Pattern BQU_ID_SUFFIX = Pattern.compile("-([A-Za-z0-9+/_-]{22}(?:==)?)$");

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
                    || qs.id().toLowerCase(Locale.ROOT).contains(q)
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

    /**
     * Inspects completed (and optionally in-progress) quests for a player from world save progress files:
     * - FTB Quests (`<world>/ftbquests/*.snbt`, `data/ftbquests/*.snbt`, `serverconfig/ftbquests/*.snbt`)
     *   with FTB Teams player->party UUID resolution (`<world>/ftbteams/**.snbt`).
     * - Better Questing / BQU (`<world>/betterquesting/QuestProgress.json` and split `QuestProgress/**.json`)
     *   with `NameCache.json` and `usercache.json` player name<->UUID lookup.
     * Enriches quest IDs with chapter/title metadata from `config/ftbquests` (including `lang/en_us.snbt`)
     * and `config/betterquesting` (including `QuestLines/`, `questIDHigh:4`+`questIDLow:4`, and `.lang` files).
     */
    public static String inspectCompletedQuests(
            Path gameDir,
            Path worldDir,
            String playerNameOrUuid,
            String query,
            String status,
            int limit
    ) {
        return inspectCompletedQuests(gameDir, worldDir, playerNameOrUuid, "", query, status, limit);
    }

    /**
     * Same as the 6-arg overload, plus an optional live player username hint (e.g. from {@code p.getName().getString()})
     * so output displays the player's actual username instead of a bare UUID even when caches are missing or stale.
     */
    public static String inspectCompletedQuests(
            Path gameDir,
            Path worldDir,
            String playerNameOrUuid,
            String livePlayerNameHint,
            String query,
            String status,
            int limit
    ) {
        if (worldDir == null) {
            return "Quest completion data unavailable: no local world save directory is accessible in this context "
                    + "(e.g. you may be on a remote multiplayer server). Ask the server via `/jea ask` or install JEA server-side to read live quest progress.";
        }
        Path normWorld = worldDir.toAbsolutePath().normalize();
        if (!Files.isDirectory(normWorld)) {
            return "Quest completion data unavailable: world directory not found.";
        }

        String requestedPlayer = playerNameOrUuid == null ? "" : playerNameOrUuid.trim();
        if (requestedPlayer.contains("..") || requestedPlayer.contains("/") || requestedPlayer.contains("\\")) {
            return "Error: invalid player name or UUID.";
        }
        String mode = status == null || status.isBlank() ? "completed" : status.trim().toLowerCase(Locale.ROOT);
        if (!mode.equals("completed") && !mode.equals("in_progress") && !mode.equals("all")) {
            mode = "completed";
        }
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int maxResults = Math.max(1, Math.min(limit <= 0 ? 25 : limit, 60));

        // Load quest definitions for human-readable titles/chapters, aliases & taskId -> questId mapping
        List<QuestSummary> allDefs = new ArrayList<>();
        Set<String> chapters = new LinkedHashSet<>();
        Map<String, String> taskToQuestId = new LinkedHashMap<>();
        Map<String, QuestSummary> defById = new LinkedHashMap<>();
        if (gameDir != null) {
            parseFtbQuests(gameDir, allDefs, chapters, taskToQuestId, defById);
            parseBetterQuesting(gameDir, normWorld, allDefs, chapters, defById);
        } else {
            parseBetterQuesting(null, normWorld, allDefs, chapters, defById);
        }
        for (QuestSummary qs : allDefs) {
            registerQuestAliases(defById, qs, qs.id());
        }

        // Load player name <-> UUID caches (NameCache.json, usercache.json, FTB Teams, live hint)
        Map<String, String> nameToUuid = new LinkedHashMap<>();
        Map<String, String> uuidToName = new LinkedHashMap<>();
        loadBqNameCache(normWorld.resolve("betterquesting").resolve("NameCache.json"), normWorld, nameToUuid, uuidToName);
        if (gameDir != null) {
            loadBqNameCache(gameDir.resolve("config").resolve("betterquesting").resolve("NameCache.json"),
                    gameDir.toAbsolutePath().normalize(), nameToUuid, uuidToName);
            loadUserCache(gameDir.resolve("usercache.json"), nameToUuid, uuidToName);
        }
        if (normWorld.getParent() != null) loadUserCache(normWorld.getParent().resolve("usercache.json"), nameToUuid, uuidToName);
        if (normWorld.getParent() != null && normWorld.getParent().getParent() != null) {
            loadUserCache(normWorld.getParent().getParent().resolve("usercache.json"), nameToUuid, uuidToName);
        }
        Map<String, Set<String>> playerToTeamUuids = loadFtbTeamsData(normWorld, nameToUuid, uuidToName);

        // Apply live player name hint when it safely corresponds to a requested UUID
        String cleanLiveName = livePlayerNameHint == null ? "" : livePlayerNameHint.trim();
        if (!cleanLiveName.isEmpty()
                && !cleanLiveName.contains("..") && !cleanLiveName.contains("/") && !cleanLiveName.contains("\\")
                && !looksLikeUuid(cleanLiveName)
                && looksLikeUuid(requestedPlayer)) {
            String reqUuid = normalizeUuidKey(requestedPlayer);
            nameToUuid.putIfAbsent(cleanLiveName.toLowerCase(Locale.ROOT), reqUuid);
            uuidToName.put(reqUuid, cleanLiveName);
        }

        // Collect completed / in-progress progress records from both FTB Quests and Better Questing
        List<PlayerQuestProgress> progressRecords = new ArrayList<>();
        collectFtbQuestProgress(normWorld, requestedPlayer, playerToTeamUuids, nameToUuid, uuidToName, taskToQuestId, defById, progressRecords);
        collectBetterQuestingProgress(normWorld, requestedPlayer, nameToUuid, uuidToName, defById, progressRecords);

        if (progressRecords.isEmpty()) {
            boolean hasAnyProgressDir = Files.isDirectory(normWorld.resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("data").resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("serverconfig").resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("betterquesting"));
            if (!hasAnyProgressDir) {
                return "No quest progress files found in this world (checked ftbquests/, data/ftbquests/, serverconfig/ftbquests/, betterquesting/).";
            }
            if (!requestedPlayer.isEmpty()) {
                String playerLabel = formatRequestedPlayerLabel(requestedPlayer, uuidToName);
                return "No quest progress matched player '" + playerLabel + "' in this world.";
            }
            return "Quest progress folders exist, but no player completion entries were found yet.";
        }

        StringBuilder sb = new StringBuilder();
        int totalDefs = allDefs.size();
        for (PlayerQuestProgress rec : progressRecords) {
            sb.append("=== ").append(rec.source()).append(" Progress: ").append(rec.label()).append(" ===\n");
            sb.append("Completed: ").append(rec.completedIds().size());
            if (totalDefs > 0) {
                double pct = (rec.completedIds().size() * 100.0) / totalDefs;
                sb.append(" / ").append(totalDefs).append(String.format(Locale.ROOT, " (%.1f%%)", pct));
            }
            sb.append(" | In Progress: ").append(rec.inProgressIds().size()).append("\n");

            if (mode.equals("completed") || mode.equals("all")) {
                appendProgressSection(sb, "Completed Quests", rec.completedIds(), defById, q, maxResults);
            }
            if (mode.equals("in_progress") || mode.equals("all")) {
                appendProgressSection(sb, "In-Progress Quests", rec.inProgressIds(), defById, q, maxResults);
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    private record PlayerQuestProgress(
            String source,
            String label,
            Set<String> completedIds,
            Set<String> inProgressIds
    ) {
    }

    private static void appendProgressSection(
            StringBuilder sb,
            String heading,
            Set<String> ids,
            Map<String, QuestSummary> defById,
            String q,
            int maxResults
    ) {
        if (ids.isEmpty()) {
            sb.append(heading).append(": (none)\n");
            return;
        }
        List<String> lines = new ArrayList<>();
        int matchedTotal = 0;
        for (String id : ids) {
            QuestSummary def = lookupQuestDef(defById, id);
            boolean rawNbtKey = isNbtListEntryKey(id);
            String chapter = def != null ? def.chapter() : "Unknown";
            String title;
            if (def != null && !def.title().isBlank()) {
                title = def.title();
            } else if (def != null && !isNbtListEntryKey(def.id())) {
                title = def.id();
            } else if (rawNbtKey) {
                title = "Unresolved entry (missing questID; internal NBT list key '" + id + "' is not a chapter/quest ID)";
            } else {
                title = id;
            }
            String displayId = def != null && !isNbtListEntryKey(def.id()) ? def.id() : id;
            String itemsStr = (def != null && !def.items().isEmpty())
                    ? String.join(", ", def.items().subList(0, Math.min(3, def.items().size())))
                    : "";
            if (!q.isEmpty()) {
                boolean hit = id.toLowerCase(Locale.ROOT).contains(q)
                        || displayId.toLowerCase(Locale.ROOT).contains(q)
                        || chapter.toLowerCase(Locale.ROOT).contains(q)
                        || title.toLowerCase(Locale.ROOT).contains(q)
                        || (def != null && def.items().stream().anyMatch(it -> it.toLowerCase(Locale.ROOT).contains(q)));
                if (!hit) continue;
            }
            matchedTotal++;
            if (lines.size() < maxResults) {
                StringBuilder row = new StringBuilder();
                if (rawNbtKey && def == null) {
                    row.append(" - [").append(chapter).append("] ").append(title);
                } else {
                    row.append(" - [").append(chapter).append("] ").append(title).append(" (id: ").append(displayId).append(")");
                }
                if (!itemsStr.isEmpty()) row.append(" [").append(itemsStr).append("]");
                lines.add(row.toString());
            }
        }
        sb.append(heading).append(q.isEmpty() ? "" : " matching '" + q + "'")
                .append(" (showing ").append(lines.size()).append(" of ").append(matchedTotal).append("):\n");
        for (String line : lines) {
            sb.append(line).append("\n");
        }
        if (matchedTotal > lines.size()) {
            sb.append(" ... (+").append(matchedTotal - lines.size()).append(" more; pass query or raise limit up to 60)\n");
        }
    }

    private static void collectFtbQuestProgress(
            Path worldDir,
            String requestedPlayer,
            Map<String, Set<String>> playerToTeamUuids,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName,
            Map<String, String> taskToQuestId,
            Map<String, QuestSummary> defById,
            List<PlayerQuestProgress> out
    ) {
        List<Path> dirs = List.of(
                worldDir.resolve("ftbquests"),
                worldDir.resolve("data").resolve("ftbquests"),
                worldDir.resolve("serverconfig").resolve("ftbquests")
        );
        Set<String> targetUuids = resolveTargetUuidKeys(requestedPlayer, nameToUuid);
        // Expand with FTB Teams party/team UUIDs if present
        if (!targetUuids.isEmpty()) {
            Set<String> expanded = new LinkedHashSet<>(targetUuids);
            for (String u : targetUuids) {
                Set<String> teams = playerToTeamUuids.get(u);
                if (teams != null) expanded.addAll(teams);
            }
            targetUuids = expanded;
        }
        String reqLower = requestedPlayer.toLowerCase(Locale.ROOT);
        Set<Path> seenFiles = new LinkedHashSet<>();

        for (Path dir : dirs) {
            if (!Files.isDirectory(dir) || Files.isSymbolicLink(dir)) continue;
            List<Path> files = new ArrayList<>();
            try (Stream<Path> walk = Files.walk(dir, 3)) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> p.toAbsolutePath().normalize().startsWith(worldDir))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
                        .forEach(files::add);
            } catch (IOException ignored) {
                continue;
            }
            files.sort(Comparator.comparing(p -> p.getFileName().toString()));
            for (Path file : files) {
                Path normFile = file.toAbsolutePath().normalize();
                if (!seenFiles.add(normFile)) continue;
                try {
                    String text = Files.readString(normFile, StandardCharsets.UTF_8);
                    String fileStem = normFile.getFileName().toString().replaceFirst("(?i)\\.snbt$", "");
                    String fileUuid = matchFirst(SNBT_UUID_FIELD, text).orElse(fileStem);
                    String fileName = matchFirst(SNBT_NAME_FIELD, text).orElse("");
                    String normFileUuid = normalizeUuidKey(fileUuid);
                    if (!fileName.isEmpty() && !looksLikeUuid(fileName) && looksLikeUuid(fileUuid)) {
                        uuidToName.putIfAbsent(normFileUuid, fileName);
                        nameToUuid.putIfAbsent(fileName.toLowerCase(Locale.ROOT), normFileUuid);
                    }
                    if (fileName.isEmpty() || looksLikeUuid(fileName)) {
                        String cached = uuidToName.get(normFileUuid);
                        if (cached != null && !cached.isEmpty()) fileName = cached;
                    }
                    Set<String> embeddedPlayerUuids = extractSectionKeys(text, "player_data");

                    if (!requestedPlayer.isEmpty()) {
                        boolean matches = targetUuids.contains(normFileUuid)
                                || (!fileName.isEmpty() && fileName.equalsIgnoreCase(requestedPlayer))
                                || fileStem.equalsIgnoreCase(requestedPlayer)
                                || embeddedPlayerUuids.stream().map(QuestAndPackInspector::normalizeUuidKey).anyMatch(targetUuids::contains);
                        if (!matches && !reqLower.isEmpty() && !fileName.toLowerCase(Locale.ROOT).contains(reqLower)) {
                            continue;
                        }
                    }

                    Set<String> completed = new LinkedHashSet<>();
                    for (String rawId : extractSectionKeys(text, "completed")) {
                        // Filter out task-only IDs if we know quest IDs exist; otherwise keep all
                        String mappedQuest = taskToQuestId.get(rawId.toLowerCase(Locale.ROOT));
                        if (mappedQuest != null && lookupQuestDef(defById, rawId) == null) {
                            continue;
                        }
                        if (defById.isEmpty() || lookupQuestDef(defById, rawId) != null || mappedQuest == null) {
                            completed.add(canonicalQuestId(defById, rawId));
                        }
                    }

                    Set<String> inProgress = new LinkedHashSet<>();
                    for (String startedId : extractSectionKeys(text, "started")) {
                        String canon = canonicalQuestId(defById, startedId);
                        if (!completed.contains(canon)) inProgress.add(canon);
                    }
                    for (Map.Entry<String, String> tp : extractSectionEntries(text, "task_progress").entrySet()) {
                        String val = tp.getValue().trim();
                        if (val.isEmpty() || val.equals("0") || val.equals("0L") || val.equalsIgnoreCase("false")) continue;
                        String qId = taskToQuestId.getOrDefault(tp.getKey().toLowerCase(Locale.ROOT), tp.getKey());
                        String canon = canonicalQuestId(defById, qId);
                        if (!completed.contains(canon)) inProgress.add(canon);
                    }

                    // Keep only matching player progress or non-empty files
                    if (!requestedPlayer.isEmpty() || !completed.isEmpty() || !inProgress.isEmpty()) {
                        String label = fileName.isEmpty() ? fileUuid : (fileName + " [" + fileUuid + "]");
                        out.add(new PlayerQuestProgress("FTB Quests", label, completed, inProgress));
                    }
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static Map<String, Set<String>> loadFtbTeamsData(
            Path worldDir,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        Map<String, Set<String>> map = new LinkedHashMap<>();
        List<Path> dirs = List.of(
                worldDir.resolve("ftbteams"),
                worldDir.resolve("data").resolve("ftbteams")
        );
        for (Path teamsDir : dirs) {
            if (!Files.isDirectory(teamsDir) || Files.isSymbolicLink(teamsDir)) continue;
            try (Stream<Path> walk = Files.walk(teamsDir, 3)) {
                List<Path> files = walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> p.toAbsolutePath().normalize().startsWith(worldDir))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
                        .toList();
                for (Path f : files) {
                    try {
                        String text = Files.readString(f, StandardCharsets.UTF_8);
                        String fileStem = f.getFileName().toString().replaceFirst("(?i)\\.snbt$", "");
                        String rawTeamId = matchFirst(SNBT_TEAM_ID, text).orElse(fileStem);
                        String teamId = normalizeUuidKey(rawTeamId);
                        String stemKey = normalizeUuidKey(fileStem);
                        String teamType = matchFirst(SNBT_TEAM_TYPE, text).orElse("").toLowerCase(Locale.ROOT);
                        if (!teamId.isEmpty() && !stemKey.isEmpty()) {
                            map.computeIfAbsent(stemKey, k -> new LinkedHashSet<>()).add(teamId);
                        }
                        // Capture player / team display name from FTB Teams
                        String playerName = matchFirst(SNBT_PLAYER_NAME_FIELD, text).orElse("");
                        String displayName = matchFirst(SNBT_DISPLAY_NAME_FIELD, text)
                                .map(QuestAndPackInspector::unescapeSnbt)
                                .orElse("");
                        String genericName = matchFirst(SNBT_NAME_FIELD, text).orElse("");
                        String chosenName = !displayName.isEmpty() ? displayName
                                : (!playerName.isEmpty() ? playerName : genericName);
                        if (!teamId.isEmpty() && !chosenName.isEmpty() && !looksLikeUuid(chosenName)) {
                            // Prefer player_name for player UUID mapping so party display names don't overwrite personal names
                            if ("player".equals(teamType) || !playerName.isEmpty()) {
                                String best = !playerName.isEmpty() ? playerName : chosenName;
                                uuidToName.putIfAbsent(teamId, best);
                                nameToUuid.putIfAbsent(best.toLowerCase(Locale.ROOT), teamId);
                            } else {
                                uuidToName.putIfAbsent(teamId, chosenName);
                                nameToUuid.putIfAbsent(chosenName.toLowerCase(Locale.ROOT), teamId);
                            }
                        }
                        // Party ranks map player UUID -> rank inside party SNBT
                        for (String memberUuid : extractSectionKeys(text, "ranks")) {
                            String mKey = normalizeUuidKey(memberUuid);
                            if (!mKey.isEmpty() && !teamId.isEmpty()) {
                                map.computeIfAbsent(mKey, k -> new LinkedHashSet<>()).add(teamId);
                            }
                        }
                    } catch (IOException ignored) {
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return map;
    }

    private static void collectBetterQuestingProgress(
            Path worldDir,
            String requestedPlayer,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName,
            Map<String, QuestSummary> defById,
            List<PlayerQuestProgress> out
    ) {
        Path bqDir = worldDir.resolve("betterquesting");
        if (!Files.isDirectory(bqDir) || Files.isSymbolicLink(bqDir)) return;
        List<Path> files = new ArrayList<>();
        Path mainProgress = bqDir.resolve("QuestProgress.json");
        if (Files.isRegularFile(mainProgress) && !Files.isSymbolicLink(mainProgress)) {
            files.add(mainProgress);
        }
        Path splitProgress = bqDir.resolve("QuestProgress");
        if (Files.isDirectory(splitProgress) && !Files.isSymbolicLink(splitProgress)) {
            try (Stream<Path> walk = Files.walk(splitProgress, 4)) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> p.toAbsolutePath().normalize().startsWith(worldDir))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                        .forEach(files::add);
            } catch (IOException ignored) {
            }
        }

        Set<String> targetUuids = resolveTargetUuidKeys(requestedPlayer, nameToUuid);
        Map<String, Set<String>> completedByUuid = new LinkedHashMap<>();
        Map<String, Set<String>> inProgressByUuid = new LinkedHashMap<>();

        for (Path file : files) {
            try {
                JsonElement el = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
                if (!el.isJsonObject()) continue;
                JsonObject root = el.getAsJsonObject();
                JsonElement qpEl = getElementByPrefix(root, "questProgress");
                if (qpEl != null && qpEl.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> entry : qpEl.getAsJsonObject().entrySet()) {
                        if (!entry.getValue().isJsonObject()) continue;
                        parseBqQuestProgressEntry(entry.getKey(), entry.getValue().getAsJsonObject(), defById, completedByUuid, inProgressByUuid);
                    }
                } else if (qpEl != null && qpEl.isJsonArray()) {
                    for (JsonElement entry : qpEl.getAsJsonArray()) {
                        if (!entry.isJsonObject()) continue;
                        parseBqQuestProgressEntry("", entry.getAsJsonObject(), defById, completedByUuid, inProgressByUuid);
                    }
                } else {
                    String stem = file.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                    parseBqQuestProgressEntry(stem, root, defById, completedByUuid, inProgressByUuid);
                }
            } catch (Exception ignored) {
            }
        }

        Set<String> allUuids = new LinkedHashSet<>(completedByUuid.keySet());
        allUuids.addAll(inProgressByUuid.keySet());
        for (String normUuid : allUuids) {
            String displayName = uuidToName.getOrDefault(normUuid, "");
            if (!requestedPlayer.isEmpty()) {
                boolean match = targetUuids.contains(normUuid)
                        || (!displayName.isEmpty() && displayName.equalsIgnoreCase(requestedPlayer))
                        || (!displayName.isEmpty() && displayName.toLowerCase(Locale.ROOT).contains(requestedPlayer.toLowerCase(Locale.ROOT)));
                if (!match) continue;
            }
            Set<String> comp = completedByUuid.getOrDefault(normUuid, Set.of());
            Set<String> prog = new LinkedHashSet<>(inProgressByUuid.getOrDefault(normUuid, Set.of()));
            prog.removeAll(comp);
            String label = displayName.isEmpty() ? normUuid : (displayName + " [" + normUuid + "]");
            out.add(new PlayerQuestProgress("Better Questing", label, comp, prog));
        }
    }

    private static void parseBqQuestProgressEntry(
            String fallbackId,
            JsonObject obj,
            Map<String, QuestSummary> defById,
            Map<String, Set<String>> completedByUuid,
            Map<String, Set<String>> inProgressByUuid
    ) {
        List<String> idAliases = extractBqQuestIdAliases(obj, fallbackId);
        String questId = "";
        for (String alias : idAliases) {
            QuestSummary matched = lookupQuestDef(defById, alias);
            if (matched != null) {
                questId = matched.id();
                break;
            }
        }
        if (questId.isEmpty()) {
            for (String alias : idAliases) {
                if (!isNbtListEntryKey(alias)) {
                    questId = alias;
                    break;
                }
            }
        }
        if (questId.isEmpty()) {
            questId = fallbackId == null ? "" : fallbackId.trim();
        }
        if (questId.isEmpty()) return;

        // Format A: completed:9 -> { "0:10": { "uuid:8": "...", "timestamp:4": ... } } (or string UUIDs / array)
        JsonElement completedEl = getElementByPrefix(obj, "completed");
        if (completedEl != null && completedEl.isJsonObject()) {
            for (Map.Entry<String, JsonElement> ce : completedEl.getAsJsonObject().entrySet()) {
                JsonElement val = ce.getValue();
                if (val.isJsonObject()) {
                    String uuid = getStringByPrefix(val.getAsJsonObject(), "uuid");
                    String key = normalizeUuidKey(uuid);
                    if (!key.isEmpty()) {
                        completedByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
                } else if (val.isJsonPrimitive()) {
                    String key = normalizeUuidKey(val.getAsString());
                    if (looksLikeUuid(key)) {
                        completedByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
                }
            }
        } else if (completedEl != null && completedEl.isJsonArray()) {
            for (JsonElement val : completedEl.getAsJsonArray()) {
                if (val.isJsonObject()) {
                    String key = normalizeUuidKey(getStringByPrefix(val.getAsJsonObject(), "uuid"));
                    if (!key.isEmpty()) {
                        completedByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
                } else if (val.isJsonPrimitive()) {
                    String key = normalizeUuidKey(val.getAsString());
                    if (looksLikeUuid(key)) {
                        completedByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
                }
            }
        }
        // Format B: progress:9 -> { "<uuid>": { "completed:1": 1 } }
        JsonObject progressObj = getObjectByPrefix(obj, "progress");
        if (progressObj != null) {
            for (Map.Entry<String, JsonElement> pe : progressObj.entrySet()) {
                if (!pe.getValue().isJsonObject()) continue;
                String key = normalizeUuidKey(pe.getKey());
                if (key.isEmpty()) continue;
                String flag = getStringByPrefix(pe.getValue().getAsJsonObject(), "completed");
                if ("1".equals(flag) || "true".equalsIgnoreCase(flag)) {
                    completedByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                } else {
                    inProgressByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                }
            }
        }
        // Task-level progress (completeUsers / userProgress) — supports tasks:9 as JsonObject or JsonArray
        JsonElement tasksEl = getElementByPrefix(obj, "tasks");
        if (tasksEl != null && tasksEl.isJsonObject()) {
            for (Map.Entry<String, JsonElement> te : tasksEl.getAsJsonObject().entrySet()) {
                if (te.getValue().isJsonObject()) {
                    parseBqTaskProgress(questId, te.getValue().getAsJsonObject(), inProgressByUuid);
                }
            }
        } else if (tasksEl != null && tasksEl.isJsonArray()) {
            for (JsonElement te : tasksEl.getAsJsonArray()) {
                if (te.isJsonObject()) {
                    parseBqTaskProgress(questId, te.getAsJsonObject(), inProgressByUuid);
                }
            }
        }
    }

    private static void parseBqTaskProgress(String questId, JsonObject task, Map<String, Set<String>> inProgressByUuid) {
        JsonElement completeUsersEl = getElementByPrefix(task, "completeUsers");
        if (completeUsersEl != null && completeUsersEl.isJsonObject()) {
            for (Map.Entry<String, JsonElement> ue : completeUsersEl.getAsJsonObject().entrySet()) {
                if (ue.getValue().isJsonPrimitive()) {
                    String key = normalizeUuidKey(ue.getValue().getAsString());
                    if (!key.isEmpty()) {
                        inProgressByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
                }
            }
        } else if (completeUsersEl != null && completeUsersEl.isJsonArray()) {
            for (JsonElement ue : completeUsersEl.getAsJsonArray()) {
                if (ue.isJsonPrimitive()) {
                    String key = normalizeUuidKey(ue.getAsString());
                    if (!key.isEmpty()) {
                        inProgressByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
                }
            }
        }
        JsonObject userProg = getObjectByPrefix(task, "userProgress");
        if (userProg != null) {
            for (Map.Entry<String, JsonElement> up : userProg.entrySet()) {
                if (!up.getValue().isJsonObject()) continue;
                String uuid = getStringByPrefix(up.getValue().getAsJsonObject(), "uuid");
                if (uuid.isEmpty() && looksLikeUuid(up.getKey())) {
                    uuid = up.getKey();
                }
                String key = normalizeUuidKey(uuid);
                if (!key.isEmpty()) {
                    inProgressByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                }
            }
        }
    }

    private static void loadBqNameCache(
            Path file,
            Path allowedRoot,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        if (file == null || !Files.isRegularFile(file) || Files.isSymbolicLink(file)) return;
        Path norm = file.toAbsolutePath().normalize();
        if (allowedRoot != null && !norm.startsWith(allowedRoot)) return;
        try {
            JsonElement el = JsonParser.parseString(Files.readString(norm, StandardCharsets.UTF_8));
            if (!el.isJsonObject()) return;
            JsonObject root = el.getAsJsonObject();
            JsonElement cacheEl = getElementByPrefix(root, "nameCache");
            if (cacheEl != null && cacheEl.isJsonObject()) {
                parseBqNameCacheEntries(cacheEl.getAsJsonObject(), nameToUuid, uuidToName);
            } else if (cacheEl != null && cacheEl.isJsonArray()) {
                for (JsonElement item : cacheEl.getAsJsonArray()) {
                    if (item.isJsonObject()) {
                        parseBqNameCacheSingle(item.getAsJsonObject(), "", nameToUuid, uuidToName);
                    }
                }
            } else {
                parseBqNameCacheEntries(root, nameToUuid, uuidToName);
            }
        } catch (Exception ignored) {
        }
    }

    private static void parseBqNameCacheEntries(
            JsonObject entries,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        for (Map.Entry<String, JsonElement> e : entries.entrySet()) {
            String key = e.getKey();
            JsonElement val = e.getValue();
            if (val.isJsonObject()) {
                parseBqNameCacheSingle(val.getAsJsonObject(), key, nameToUuid, uuidToName);
            } else if (val.isJsonPrimitive() && looksLikeUuid(key)) {
                String name = val.getAsString().trim();
                String uuid = normalizeUuidKey(key);
                if (!name.isEmpty() && !looksLikeUuid(name)) {
                    nameToUuid.putIfAbsent(name.toLowerCase(Locale.ROOT), uuid);
                    uuidToName.putIfAbsent(uuid, name);
                }
            }
        }
    }

    private static void parseBqNameCacheSingle(
            JsonObject o,
            String fallbackKey,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        String name = getStringByPrefix(o, "name").trim();
        String rawUuid = getStringByPrefix(o, "uuid").trim();
        if (rawUuid.isEmpty() && looksLikeUuid(fallbackKey)) {
            rawUuid = fallbackKey;
        }
        String uuid = normalizeUuidKey(rawUuid);
        if (!name.isEmpty() && !uuid.isEmpty() && !looksLikeUuid(name)) {
            nameToUuid.putIfAbsent(name.toLowerCase(Locale.ROOT), uuid);
            uuidToName.putIfAbsent(uuid, name);
        }
    }

    private static void loadUserCache(Path file, Map<String, String> nameToUuid, Map<String, String> uuidToName) {
        if (file == null || !Files.isRegularFile(file) || Files.isSymbolicLink(file)) return;
        try {
            JsonElement el = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (!el.isJsonArray()) return;
            for (JsonElement entry : el.getAsJsonArray()) {
                if (!entry.isJsonObject()) continue;
                JsonObject o = entry.getAsJsonObject();
                String name = o.has("name") && o.get("name").isJsonPrimitive() ? o.get("name").getAsString().trim() : "";
                String uuid = o.has("uuid") && o.get("uuid").isJsonPrimitive() ? normalizeUuidKey(o.get("uuid").getAsString()) : "";
                if (!name.isEmpty() && !uuid.isEmpty()) {
                    nameToUuid.putIfAbsent(name.toLowerCase(Locale.ROOT), uuid);
                    uuidToName.putIfAbsent(uuid, name);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static Set<String> resolveTargetUuidKeys(String requestedPlayer, Map<String, String> nameToUuid) {
        Set<String> out = new LinkedHashSet<>();
        if (requestedPlayer == null || requestedPlayer.isBlank()) return out;
        String norm = normalizeUuidKey(requestedPlayer);
        if (!norm.isEmpty()) out.add(norm);
        String mapped = nameToUuid.get(requestedPlayer.trim().toLowerCase(Locale.ROOT));
        if (mapped != null && !mapped.isEmpty()) out.add(mapped);
        return out;
    }

    private static String formatRequestedPlayerLabel(String requestedPlayer, Map<String, String> uuidToName) {
        if (looksLikeUuid(requestedPlayer)) {
            String key = normalizeUuidKey(requestedPlayer);
            String name = uuidToName.get(key);
            if (name != null && !name.isBlank()) {
                return name + " [" + key + "]";
            }
        }
        return requestedPlayer;
    }

    private static String normalizeUuidKey(String raw) {
        if (raw == null) return "";
        return raw.trim().toLowerCase(Locale.ROOT).replace("-", "");
    }

    private static boolean looksLikeUuid(String raw) {
        if (raw == null) return false;
        return HEX_32.matcher(raw.trim().replace("-", "")).matches();
    }

    private static boolean isNbtListEntryKey(String raw) {
        return raw != null && NBT_LIST_ENTRY_KEY.matcher(raw.trim()).matches();
    }

    private static String stripMcFormatting(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return MC_FORMAT_CODE.matcher(raw).replaceAll("").trim();
    }

    private static String unescapeSnbt(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char next = raw.charAt(++i);
                switch (next) {
                    case 'n' -> out.append(' ');
                    case 'r' -> { }
                    case 't' -> out.append(' ');
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    default -> out.append(next);
                }
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static Set<String> extractSectionKeys(String text, String sectionName) {
        return new LinkedHashSet<>(extractSectionEntries(text, sectionName).keySet());
    }

    private static Map<String, String> extractSectionEntries(String text, String sectionName) {
        Map<String, String> result = new LinkedHashMap<>();
        Pattern p = Pattern.compile("(?m)^\\s*" + Pattern.quote(sectionName) + "\\s*:\\s*\\{");
        Matcher m = p.matcher(text);
        if (!m.find()) return result;
        int braceStart = text.indexOf('{', m.start());
        if (braceStart < 0) return result;
        int braceEnd = findMatchingBrace(text, braceStart);
        if (braceEnd <= braceStart) return result;
        String body = text.substring(braceStart + 1, braceEnd);

        // Scan only depth-0 entries inside the section body
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        StringBuilder lineBuf = new StringBuilder();
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (esc) {
                if (depth == 0) lineBuf.append(c);
                esc = false;
                continue;
            }
            if (c == '\\' && inStr) {
                if (depth == 0) lineBuf.append(c);
                esc = true;
                continue;
            }
            if (c == '"') {
                inStr = !inStr;
                if (depth == 0) lineBuf.append(c);
                continue;
            }
            if (!inStr) {
                if (c == '{') {
                    if (depth == 0) {
                        parseSnbtLineEntry(lineBuf.toString(), result);
                        lineBuf.setLength(0);
                    }
                    depth++;
                    continue;
                } else if (c == '}') {
                    depth = Math.max(0, depth - 1);
                    continue;
                } else if (c == '\n' || c == '\r' || c == ',') {
                    if (depth == 0) {
                        parseSnbtLineEntry(lineBuf.toString(), result);
                        lineBuf.setLength(0);
                    }
                    continue;
                }
            }
            if (depth == 0) lineBuf.append(c);
        }
        if (depth == 0) parseSnbtLineEntry(lineBuf.toString(), result);
        return result;
    }

    private static void parseSnbtLineEntry(String rawLine, Map<String, String> out) {
        String trimmed = rawLine.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("#")) return;
        Matcher m = SNBT_ENTRY_KEY.matcher(trimmed);
        if (m.find()) {
            String key = m.group(1) != null ? m.group(1) : m.group(2);
            String val = m.group(3) != null ? m.group(3).trim() : "";
            if (key != null && !key.isEmpty()) {
                out.put(key, val);
            }
        }
    }

    private static int findMatchingBrace(String text, int openIdx) {
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        for (int i = openIdx; i < text.length(); i++) {
            char c = text.charAt(i);
            if (esc) { esc = false; continue; }
            if (c == '\\' && inStr) { esc = true; continue; }
            if (c == '"') { inStr = !inStr; continue; }
            if (inStr) continue;
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    // ---- FTB Quests SNBT Parser (supports inline text AND 1.21.1 FTB Quests 2100+ lang/en_us.snbt) ----
    private static void parseFtbQuests(Path gameDir, List<QuestSummary> out, Set<String> chapters) {
        parseFtbQuests(gameDir, out, chapters, null, null);
    }

    private static void parseFtbQuests(
            Path gameDir,
            List<QuestSummary> out,
            Set<String> chapters,
            Map<String, String> taskToQuestId,
            Map<String, QuestSummary> defById
    ) {
        Path normGameDir = gameDir.toAbsolutePath().normalize();
        Path questsRoot = normGameDir.resolve("config").resolve("ftbquests").resolve("quests");
        Path chaptersDir = questsRoot.resolve("chapters");
        if (!Files.isDirectory(chaptersDir) || Files.isSymbolicLink(chaptersDir)) return;

        Map<String, String> langMap = loadFtbQuestsLangMap(questsRoot, normGameDir);

        List<Path> snbtFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(chaptersDir, 4)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(normGameDir))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
                    .forEach(snbtFiles::add);
        } catch (IOException ignored) {
            return;
        }
        snbtFiles.sort(Comparator.comparing(p -> p.getFileName().toString()));

        for (Path file : snbtFiles) {
            try {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                String fallbackChapter = file.getFileName().toString().replaceFirst("(?i)\\.snbt$", "");
                Matcher questsMatcher = SNBT_QUESTS_ARRAY.matcher(text);
                int questsIdx = questsMatcher.find() ? questsMatcher.start() : -1;
                String header = questsIdx > 0 ? text.substring(0, questsIdx) : text;

                String chapterId = extractSnbtTopLevelString(header, "id");
                String rawChapterTitle = extractSnbtTopLevelString(header, "title");
                String chapterTitle = resolveFtbLangText(rawChapterTitle, langMap);
                if (chapterTitle.isBlank() && !chapterId.isEmpty()) {
                    chapterTitle = langMap.getOrDefault("chapter." + chapterId.toLowerCase(Locale.ROOT) + ".title", "");
                }
                if (chapterTitle.isBlank()) {
                    chapterTitle = fallbackChapter;
                }
                chapters.add(chapterTitle);

                if (questsIdx < 0) continue;
                int arrStart = text.indexOf('[', questsIdx);
                if (arrStart < 0) continue;

                List<String> questBlocks = extractTopLevelBraceBlocks(text, arrStart + 1);
                for (String qb : questBlocks) {
                    String qId = extractSnbtTopLevelString(qb, "id");
                    if (qId.isBlank()) qId = matchFirst(SNBT_INLINE_ID, qb).orElse("quest");
                    String qIdLower = qId.toLowerCase(Locale.ROOT);

                    String rawTitle = extractSnbtTopLevelString(qb, "title");
                    String qTitle = resolveFtbLangText(rawTitle, langMap);
                    if (qTitle.isBlank()) {
                        qTitle = langMap.getOrDefault("quest." + qIdLower + ".title", "");
                    }

                    String rawSub = extractSnbtTopLevelString(qb, "subtitle");
                    String qSub = resolveFtbLangText(rawSub, langMap);
                    if (qSub.isBlank()) {
                        qSub = langMap.getOrDefault("quest." + qIdLower + ".quest_subtitle", "");
                    }
                    if (qSub.isBlank()) {
                        qSub = langMap.getOrDefault("quest." + qIdLower + ".subtitle", "");
                    }

                    String rawDesc = extractSnbtTopLevelStringArray(qb, "description");
                    String qDesc = resolveFtbLangText(rawDesc, langMap);
                    if (qDesc.isBlank()) {
                        qDesc = langMap.getOrDefault("quest." + qIdLower + ".quest_desc", "");
                    }
                    if (qDesc.isBlank()) {
                        qDesc = langMap.getOrDefault("quest." + qIdLower + ".description", "");
                    }
                    if (qDesc.isBlank()) {
                        qDesc = langMap.getOrDefault("quest." + qIdLower + ".desc", "");
                    }
                    if (!qSub.isBlank()) {
                        qDesc = qDesc.isBlank() ? qSub : qSub + " — " + qDesc;
                    }

                    Set<String> items = new LinkedHashSet<>();
                    Matcher im = SNBT_ITEM.matcher(qb);
                    while (im.find()) {
                        items.add(im.group(1));
                    }
                    Matcher iom = SNBT_ITEM_OBJECT.matcher(qb);
                    while (iom.find()) {
                        items.add(iom.group(1));
                    }
                    if (qTitle.isBlank() && !items.isEmpty()) {
                        qTitle = items.iterator().next();
                    }
                    if (taskToQuestId != null) {
                        int tasksIdx = qb.indexOf("tasks:");
                        if (tasksIdx >= 0) {
                            int tArr = qb.indexOf('[', tasksIdx);
                            if (tArr >= 0) {
                                for (String tb : extractTopLevelBraceBlocks(qb, tArr + 1)) {
                                    String tid = extractSnbtTopLevelString(tb, "id");
                                    if (!tid.isBlank()) {
                                        taskToQuestId.put(tid.toLowerCase(Locale.ROOT), qId);
                                    }
                                }
                            }
                        }
                    }
                    QuestSummary summary = new QuestSummary("FTB Quests", chapterTitle, qId, qTitle, qDesc, new ArrayList<>(items));
                    out.add(summary);
                    if (defById != null) {
                        registerQuestAliases(defById, summary, qId);
                    }
                }
            } catch (IOException ignored) {
            }
        }
    }

    private static Map<String, String> loadFtbQuestsLangMap(Path questsRoot, Path allowedRoot) {
        Map<String, String> lang = new LinkedHashMap<>();
        Path langDir = questsRoot.resolve("lang");
        if (!Files.isDirectory(langDir) || Files.isSymbolicLink(langDir)) return lang;
        List<Path> langFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(langDir, 2)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(allowedRoot))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
                    .forEach(langFiles::add);
        } catch (IOException ignored) {
            return lang;
        }
        // Prefer en_us.snbt first, then en_gb.snbt, then alphabetical
        langFiles.sort(Comparator.comparingInt((Path p) -> {
            String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
            if (n.equals("en_us.snbt")) return 0;
            if (n.equals("en_gb.snbt")) return 1;
            return 2;
        }).thenComparing(p -> p.getFileName().toString()));
        for (Path lf : langFiles) {
            try {
                String text = Files.readString(lf, StandardCharsets.UTF_8);
                parseSnbtLangMap(text, lang);
            } catch (IOException ignored) {
            }
        }
        return lang;
    }

    private static void parseSnbtLangMap(String text, Map<String, String> out) {
        int n = text.length();
        int i = 0;
        // Advance past opening '{'
        while (i < n && text.charAt(i) != '{') i++;
        if (i >= n) return;
        i++;

        while (i < n) {
            i = skipSnbtWsAndComments(text, i);
            if (i >= n || text.charAt(i) == '}') break;

            // Read key (quoted or bare)
            String key;
            if (text.charAt(i) == '"') {
                int[] end = new int[1];
                key = readSnbtQuotedString(text, i, end);
                i = end[0];
            } else {
                int start = i;
                while (i < n) {
                    char c = text.charAt(i);
                    if (c == ':' || Character.isWhitespace(c) || c == '}') break;
                    i++;
                }
                key = text.substring(start, i).trim();
            }
            i = skipSnbtWsAndComments(text, i);
            if (i >= n || text.charAt(i) != ':') {
                // Skip unexpected token until newline/comma/brace
                while (i < n && text.charAt(i) != '\n' && text.charAt(i) != ',' && text.charAt(i) != '}') i++;
                continue;
            }
            i++; // skip ':'
            i = skipSnbtWsAndComments(text, i);
            if (i >= n) break;

            String val = "";
            char ch = text.charAt(i);
            if (ch == '"') {
                int[] end = new int[1];
                val = stripMcFormatting(readSnbtQuotedString(text, i, end));
                i = end[0];
            } else if (ch == '[') {
                int close = findMatchingBracket(text, i);
                if (close > i) {
                    val = joinQuotedSnbtArray(text.substring(i + 1, close));
                    i = close + 1;
                } else {
                    break;
                }
            } else if (ch == '{') {
                int close = findMatchingBrace(text, i);
                if (close > i) {
                    i = close + 1;
                } else {
                    break;
                }
            } else {
                int start = i;
                while (i < n && text.charAt(i) != '\n' && text.charAt(i) != ',' && text.charAt(i) != '}') i++;
                val = stripMcFormatting(text.substring(start, i).trim());
            }

            if (!key.isEmpty() && !val.isEmpty()) {
                out.putIfAbsent(key.toLowerCase(Locale.ROOT), val);
            }
        }
    }

    private static int skipSnbtWsAndComments(String text, int idx) {
        int n = text.length();
        int i = idx;
        while (i < n) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == ',' || c == ';') {
                i++;
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                while (i < n && text.charAt(i) != '\n') i++;
            } else if (c == '#') {
                while (i < n && text.charAt(i) != '\n') i++;
            } else {
                break;
            }
        }
        return i;
    }

    private static String readSnbtQuotedString(String text, int openQuoteIdx, int[] outNextIdx) {
        StringBuilder sb = new StringBuilder();
        int n = text.length();
        int i = openQuoteIdx + 1;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < n) {
                char next = text.charAt(++i);
                switch (next) {
                    case 'n' -> sb.append(' ');
                    case 'r' -> { }
                    case 't' -> sb.append(' ');
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    default -> sb.append(next);
                }
                i++;
                continue;
            }
            if (c == '"') {
                outNextIdx[0] = i + 1;
                return sb.toString();
            }
            sb.append(c);
            i++;
        }
        outNextIdx[0] = n;
        return sb.toString();
    }

    private static int findMatchingBracket(String text, int openIdx) {
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        for (int i = openIdx; i < text.length(); i++) {
            char c = text.charAt(i);
            if (esc) { esc = false; continue; }
            if (c == '\\' && inStr) { esc = true; continue; }
            if (c == '"') { inStr = !inStr; continue; }
            if (inStr) continue;
            if (c == '[') depth++;
            else if (c == ']') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static String joinQuotedSnbtArray(String slice) {
        List<String> parts = new ArrayList<>();
        Matcher m = SNBT_QUOTED.matcher(slice);
        while (m.find()) {
            String s = stripMcFormatting(unescapeSnbt(m.group(1)));
            if (!s.isEmpty()) parts.add(s);
        }
        return String.join(" ", parts);
    }

    private static String resolveFtbLangText(String raw, Map<String, String> langMap) {
        if (raw == null || raw.isBlank()) return "";
        String cleaned = stripMcFormatting(raw);
        if (langMap == null || langMap.isEmpty() || !cleaned.contains("{")) {
            return cleaned;
        }
        Matcher m = SNBT_LANG_REF.matcher(cleaned);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String key = m.group(1).toLowerCase(Locale.ROOT);
            String resolved = langMap.get(key);
            if (resolved != null) {
                m.appendReplacement(sb, Matcher.quoteReplacement(resolved));
            } else {
                // Keep unresolved placeholder out if there's nothing else so callers can fall back to quest.<id>.*
                m.appendReplacement(sb, "");
            }
        }
        m.appendTail(sb);
        return sb.toString().trim();
    }

    private static String extractSnbtTopLevelString(String block, String key) {
        return extractSnbtTopLevelValue(block, key, false);
    }

    private static String extractSnbtTopLevelStringArray(String block, String key) {
        return extractSnbtTopLevelValue(block, key, true);
    }

    private static String extractSnbtTopLevelValue(String block, String key, boolean wantArray) {
        if (block == null || block.isEmpty()) return "";
        int start = 0;
        int end = block.length();
        String trimmedLead = block.trim();
        if (trimmedLead.startsWith("{")) {
            int open = block.indexOf('{');
            int close = findMatchingBrace(block, open);
            start = open + 1;
            if (close > open) {
                end = close;
            }
        }
        int braceDepth = 0;
        int bracketDepth = 0;
        int i = start;
        while (i < end) {
            char c = block.charAt(i);
            if (c == '/' && i + 1 < end && block.charAt(i + 1) == '/') {
                while (i < end && block.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '#') {
                while (i < end && block.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '"') {
                int[] next = new int[1];
                readSnbtQuotedString(block, i, next);
                i = next[0];
                continue;
            }
            if (c == '{') { braceDepth++; i++; continue; }
            if (c == '}') { braceDepth = Math.max(0, braceDepth - 1); i++; continue; }
            if (c == '[') { bracketDepth++; i++; continue; }
            if (c == ']') { bracketDepth = Math.max(0, bracketDepth - 1); i++; continue; }

            if (braceDepth == 0 && bracketDepth == 0 && block.regionMatches(i, key, 0, key.length())) {
                boolean prevOk = i == start || !isIdentChar(block.charAt(i - 1));
                int after = i + key.length();
                boolean nextOk = after >= end || !isIdentChar(block.charAt(after));
                if (prevOk && nextOk) {
                    int colon = skipSnbtWsAndComments(block, after);
                    if (colon < end && block.charAt(colon) == ':') {
                        int valIdx = skipSnbtWsAndComments(block, colon + 1);
                        if (valIdx < end) {
                            char vc = block.charAt(valIdx);
                            if (wantArray && vc == '[') {
                                int close = findMatchingBracket(block, valIdx);
                                if (close > valIdx) {
                                    return joinQuotedSnbtArray(block.substring(valIdx + 1, close));
                                }
                            } else if (vc == '"') {
                                int[] next = new int[1];
                                String s = stripMcFormatting(readSnbtQuotedString(block, valIdx, next));
                                return s;
                            }
                        }
                    }
                }
            }
            i++;
        }
        return "";
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-';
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

    private static Optional<String> matchFirst(Pattern p, String text) {
        Matcher m = p.matcher(text);
        if (m.find()) {
            return Optional.of(stripMcFormatting(m.group(1)));
        }
        return Optional.empty();
    }

    // ---- Better Questing / BQU JSON Parser (supports QuestLines, questIDHigh/Low, questID:3/:8, split dirs, .lang) ----
    private static void parseBetterQuesting(Path gameDir, List<QuestSummary> out, Set<String> chapters) {
        parseBetterQuesting(gameDir, null, out, chapters, null);
    }

    private static void parseBetterQuesting(
            Path gameDir,
            Path worldDir,
            List<QuestSummary> out,
            Set<String> chapters,
            Map<String, QuestSummary> defById
    ) {
        List<Path> jsonFiles = new ArrayList<>();
        Map<String, String> langMap = new LinkedHashMap<>();

        if (gameDir != null) {
            Path normGameDir = gameDir.toAbsolutePath().normalize();
            Path bqDir = normGameDir.resolve("config").resolve("betterquesting");
            loadBqLangFiles(bqDir, normGameDir, langMap);
            loadBqLangFiles(normGameDir.resolve("resources"), normGameDir, langMap);
            if (Files.isDirectory(bqDir) && !Files.isSymbolicLink(bqDir)) {
                for (String dbName : List.of("DefaultQuests.json", "QuestDatabase.json")) {
                    Path mainDb = bqDir.resolve(dbName);
                    if (Files.isRegularFile(mainDb) && !Files.isSymbolicLink(mainDb)
                            && mainDb.toAbsolutePath().normalize().startsWith(normGameDir)) {
                        jsonFiles.add(mainDb);
                    }
                }
                Path splitDir = bqDir.resolve("DefaultQuests");
                if (Files.isDirectory(splitDir) && !Files.isSymbolicLink(splitDir)) {
                    try (Stream<Path> walk = Files.walk(splitDir, 6)) {
                        walk.filter(Files::isRegularFile)
                                .filter(p -> !Files.isSymbolicLink(p))
                                .filter(p -> p.toAbsolutePath().normalize().startsWith(normGameDir))
                                .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                                .sorted(Comparator.comparing(Path::toString))
                                .forEach(jsonFiles::add);
                    } catch (IOException ignored) {
                    }
                }
            }
        }
        if (worldDir != null) {
            Path normWorld = worldDir.toAbsolutePath().normalize();
            Path worldBqDir = normWorld.resolve("betterquesting");
            loadBqLangFiles(worldBqDir, normWorld, langMap);
            if (Files.isDirectory(worldBqDir) && !Files.isSymbolicLink(worldBqDir)) {
                for (String dbName : List.of("DefaultQuests.json", "QuestDatabase.json", "QuestLines.json")) {
                    Path worldDb = worldBqDir.resolve(dbName);
                    if (Files.isRegularFile(worldDb) && !Files.isSymbolicLink(worldDb)
                            && worldDb.toAbsolutePath().normalize().startsWith(normWorld)) {
                        jsonFiles.add(worldDb);
                    }
                }
                Path worldSplitDir = worldBqDir.resolve("DefaultQuests");
                if (Files.isDirectory(worldSplitDir) && !Files.isSymbolicLink(worldSplitDir)) {
                    try (Stream<Path> walk = Files.walk(worldSplitDir, 6)) {
                        walk.filter(Files::isRegularFile)
                                .filter(p -> !Files.isSymbolicLink(p))
                                .filter(p -> p.toAbsolutePath().normalize().startsWith(normWorld))
                                .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                                .sorted(Comparator.comparing(Path::toString))
                                .forEach(jsonFiles::add);
                    } catch (IOException ignored) {
                    }
                }
            }
        }
        if (jsonFiles.isEmpty()) return;

        // First pass: parse all JSON files and extract QuestLine -> questId mappings (incl. split QuestLine.json + sibling entry files)
        List<Map.Entry<Path, JsonObject>> parsedRoots = new ArrayList<>();
        Map<String, String> questIdToChapter = new LinkedHashMap<>();
        Map<Path, String> lineDirToName = new LinkedHashMap<>();
        List<Map.Entry<Path, JsonObject>> pendingLineSiblings = new ArrayList<>();
        for (Path file : jsonFiles) {
            try {
                JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) continue;
                JsonObject root = parsed.getAsJsonObject();
                parsedRoots.add(Map.entry(file, root));

                JsonElement linesEl = getElementByPrefix(root, "questLines");
                if (linesEl != null && linesEl.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> entry : linesEl.getAsJsonObject().entrySet()) {
                        if (entry.getValue().isJsonObject()) {
                            parseBqQuestLine(entry.getValue().getAsJsonObject(), langMap, questIdToChapter, chapters);
                        }
                    }
                } else if (linesEl != null && linesEl.isJsonArray()) {
                    for (JsonElement entry : linesEl.getAsJsonArray()) {
                        if (entry.isJsonObject()) {
                            parseBqQuestLine(entry.getAsJsonObject(), langMap, questIdToChapter, chapters);
                        }
                    }
                } else if (isQuestLinePath(file)) {
                    if (getObjectByPrefix(root, "properties") != null || getElementByPrefix(root, "quests") != null) {
                        String lineName = parseBqQuestLine(root, langMap, questIdToChapter, chapters);
                        if (!lineName.isBlank() && file.getParent() != null) {
                            lineDirToName.putIfAbsent(file.getParent().toAbsolutePath().normalize(), lineName);
                        }
                    } else {
                        pendingLineSiblings.add(Map.entry(file, root));
                    }
                } else if (getObjectByPrefix(root, "quests") != null && getObjectByPrefix(root, "tasks") == null) {
                    parseBqQuestLine(root, langMap, questIdToChapter, chapters);
                }
            } catch (Exception ignored) {
            }
        }
        // Resolve BQU split QuestLines/<LineFolder>/<QuestEntry>.json sibling files against their parent QuestLine.json
        for (Map.Entry<Path, JsonObject> sibling : pendingLineSiblings) {
            Path parent = sibling.getKey().getParent();
            if (parent == null) continue;
            String lineName = lineDirToName.get(parent.toAbsolutePath().normalize());
            if (lineName == null || lineName.isBlank()) continue;
            String stem = sibling.getKey().getFileName().toString().replaceFirst("(?i)\\.json$", "");
            for (String alias : extractBqLineQuestAliases(sibling.getValue(), stem)) {
                questIdToChapter.putIfAbsent(alias.toLowerCase(Locale.ROOT), lineName);
            }
        }

        // Second pass: parse quest definitions from questDatabase or split quest JSONs (never mis-parsing QuestLines as quests)
        Set<String> seenCanonicalIds = new LinkedHashSet<>();
        for (Map.Entry<Path, JsonObject> pair : parsedRoots) {
            Path file = pair.getKey();
            JsonObject root = pair.getValue();
            JsonElement dbEl = getElementByPrefix(root, "questDatabase");
            if (dbEl != null && dbEl.isJsonObject()) {
                for (Map.Entry<String, JsonElement> entry : dbEl.getAsJsonObject().entrySet()) {
                    if (!entry.getValue().isJsonObject()) continue;
                    parseBqQuestObject(entry.getKey(), "Better Questing", entry.getValue().getAsJsonObject(),
                            langMap, questIdToChapter, seenCanonicalIds, out, chapters, defById);
                }
            } else if (dbEl != null && dbEl.isJsonArray()) {
                for (JsonElement entry : dbEl.getAsJsonArray()) {
                    if (!entry.isJsonObject()) continue;
                    parseBqQuestObject("", "Better Questing", entry.getAsJsonObject(),
                            langMap, questIdToChapter, seenCanonicalIds, out, chapters, defById);
                }
            } else if (!isQuestLinePath(file)
                    && getObjectByPrefix(root, "properties") != null
                    && getObjectByPrefix(root, "quests") == null) {
                String parentName = file.getParent() != null ? cleanBquFolderName(file.getParent().getFileName().toString()) : "Better Questing";
                if (parentName.isEmpty() || parentName.equalsIgnoreCase("Quests") || parentName.equalsIgnoreCase("DefaultQuests")) {
                    parentName = "Better Questing";
                }
                String stem = file.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                parseBqQuestObject(stem, parentName, root, langMap, questIdToChapter, seenCanonicalIds, out, chapters, defById);
            }
        }
    }

    private static boolean isQuestLinePath(Path file) {
        if (file == null) return false;
        String normalized = file.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        return normalized.contains("/questlines/");
    }

    private static String cleanBquFolderName(String name) {
        if (name == null) return "";
        return BQU_FOLDER_SUFFIX.matcher(name.trim()).replaceAll("").trim();
    }

    private static String parseBqQuestLine(
            JsonObject lineObj,
            Map<String, String> langMap,
            Map<String, String> questIdToChapter,
            Set<String> chapters
    ) {
        String rawName = "";
        JsonObject props = getObjectByPrefix(lineObj, "properties");
        if (props != null) {
            JsonObject bq = getObjectByPrefix(props, "betterquesting");
            if (bq != null) {
                rawName = getStringByPrefix(bq, "name");
            }
        }
        String lineName = resolveBqLangText(rawName, langMap);
        if (lineName.isBlank()) {
            for (String alias : extractBqLineIdAliases(lineObj)) {
                String k = "betterquesting.questline." + alias.toLowerCase(Locale.ROOT) + ".name";
                String hit = langMap.get(k);
                if (hit != null && !hit.isBlank()) {
                    lineName = hit;
                    break;
                }
            }
        }
        if (lineName.isBlank()) return "";
        chapters.add(lineName);

        JsonElement questsEl = getElementByPrefix(lineObj, "quests");
        if (questsEl != null && questsEl.isJsonObject()) {
            for (Map.Entry<String, JsonElement> qe : questsEl.getAsJsonObject().entrySet()) {
                if (!qe.getValue().isJsonObject()) continue;
                JsonObject qRef = qe.getValue().getAsJsonObject();
                for (String alias : extractBqLineQuestAliases(qRef, qe.getKey())) {
                    questIdToChapter.putIfAbsent(alias.toLowerCase(Locale.ROOT), lineName);
                }
            }
        } else if (questsEl != null && questsEl.isJsonArray()) {
            for (JsonElement qe : questsEl.getAsJsonArray()) {
                if (!qe.isJsonObject()) continue;
                for (String alias : extractBqLineQuestAliases(qe.getAsJsonObject(), "")) {
                    questIdToChapter.putIfAbsent(alias.toLowerCase(Locale.ROOT), lineName);
                }
            }
        }
        return lineName;
    }

    private static List<String> extractBqLineIdAliases(JsonObject lineObj) {
        List<String> aliases = new ArrayList<>();
        Long high = getLongByPrefix(lineObj, "lineIDHigh");
        Long low = getLongByPrefix(lineObj, "lineIDLow");
        if (high != null && low != null) {
            addUuidAliases(new UUID(high, low), aliases);
        }
        String lineId = getStringByPrefix(lineObj, "lineID");
        if (!lineId.isEmpty() && !isNbtListEntryKey(lineId)) {
            addDecodedUuidAliases(lineId, aliases);
        }
        return aliases;
    }

    private static List<String> extractBqLineQuestAliases(JsonObject qRef, String fallbackKey) {
        List<String> aliases = new ArrayList<>(extractBqQuestIdAliases(qRef, fallbackKey));
        Long idHigh = getLongByPrefix(qRef, "idHigh");
        Long idLow = getLongByPrefix(qRef, "idLow");
        if (idHigh != null && idLow != null) {
            addUuidAliases(new UUID(idHigh, idLow), aliases);
        }
        String refId = getStringByPrefix(qRef, "id");
        if (!refId.isEmpty() && !isNbtListEntryKey(refId)) {
            addDecodedUuidAliases(refId, aliases);
        }
        return aliases;
    }

    private static void parseBqQuestObject(
            String fallbackKey,
            String defaultChapter,
            JsonObject qObj,
            Map<String, String> langMap,
            Map<String, String> questIdToChapter,
            Set<String> seenCanonicalIds,
            List<QuestSummary> out,
            Set<String> chapters,
            Map<String, QuestSummary> defById
    ) {
        String rawTitle = "";
        String rawDesc = "";
        JsonObject props = getObjectByPrefix(qObj, "properties");
        if (props != null) {
            JsonObject bq = getObjectByPrefix(props, "betterquesting");
            if (bq != null) {
                rawTitle = getStringByPrefix(bq, "name");
                rawDesc = getStringByPrefix(bq, "desc");
            }
        }
        String title = resolveBqLangText(rawTitle, langMap);
        String desc = resolveBqLangText(rawDesc, langMap);

        Set<String> items = new LinkedHashSet<>();
        collectBqItemIds(getElementByPrefix(qObj, "tasks"), items);
        collectBqItemIds(getElementByPrefix(qObj, "rewards"), items);

        List<String> idAliases = extractBqQuestIdAliases(qObj, fallbackKey);
        if (title.isBlank() || (langMap != null && langMap.containsKey(title.toLowerCase(Locale.ROOT)))) {
            for (String alias : idAliases) {
                String hit = langMap.get("betterquesting.quest." + alias.toLowerCase(Locale.ROOT) + ".name");
                if (hit != null && !hit.isBlank()) {
                    title = hit;
                    break;
                }
            }
        }
        if (desc.isBlank()) {
            for (String alias : idAliases) {
                String hit = langMap.get("betterquesting.quest." + alias.toLowerCase(Locale.ROOT) + ".desc");
                if (hit != null && !hit.isBlank()) {
                    desc = hit;
                    break;
                }
            }
        }
        String canonicalId = "";
        for (String alias : idAliases) {
            if (!isNbtListEntryKey(alias)) {
                canonicalId = alias;
                break;
            }
        }
        if (canonicalId.isEmpty() && title.isBlank() && desc.isBlank() && items.isEmpty()) {
            return;
        }
        if (title.isBlank() && desc.isBlank() && items.isEmpty()) {
            return;
        }

        String chapter = defaultChapter;
        for (String alias : idAliases) {
            String mapped = questIdToChapter.get(alias.toLowerCase(Locale.ROOT));
            if (mapped != null && !mapped.isBlank()) {
                chapter = mapped;
                break;
            }
        }
        chapters.add(chapter);

        String dedupKey = canonicalId.isEmpty() ? (chapter + "::" + title).toLowerCase(Locale.ROOT) : canonicalId.toLowerCase(Locale.ROOT);
        if (!seenCanonicalIds.add(dedupKey)) {
            if (defById != null) {
                QuestSummary existing = lookupQuestDef(defById, canonicalId);
                if (existing != null) {
                    for (String alias : idAliases) {
                        registerQuestAliases(defById, existing, alias);
                    }
                }
            }
            return;
        }

        String storedId = canonicalId.isEmpty() ? "" : canonicalId;
        QuestSummary summary = new QuestSummary("Better Questing", chapter, storedId, title, desc, new ArrayList<>(items));
        out.add(summary);
        if (defById != null) {
            for (String alias : idAliases) {
                registerQuestAliases(defById, summary, alias);
            }
        }
    }

    private static List<String> extractBqQuestIdAliases(JsonObject obj, String fallbackKey) {
        List<String> aliases = new ArrayList<>();
        // 1. 128-bit UUID split across questIDHigh:4 + questIDLow:4 (Better Questing Unofficial / GTNH)
        Long high = getLongByPrefix(obj, "questIDHigh");
        Long low = getLongByPrefix(obj, "questIDLow");
        if (high != null && low != null) {
            UUID u = new UUID(high, low);
            addUuidAliases(u, aliases);
        }
        // 2. Explicit questID (questID:3 integer, questID:4 long, questID:8 string/UUID/base64)
        String qId = getStringByPrefix(obj, "questID");
        if (!qId.isEmpty() && !isNbtListEntryKey(qId)) {
            addDecodedUuidAliases(qId, aliases);
        }
        // 3. integerID:3
        String intId = getStringByPrefix(obj, "integerID");
        if (!intId.isEmpty() && !isNbtListEntryKey(intId)) {
            addUnique(aliases, intId);
        }
        // 4. Fallback filename stem / map key — NEVER accept an NBT list entry key like "2:10"
        if (fallbackKey != null && !fallbackKey.isBlank()) {
            String cleanFallback = fallbackKey.trim();
            if (!isNbtListEntryKey(cleanFallback)) {
                addDecodedUuidAliases(cleanFallback, aliases);
                // BQU split filenames like "Steam_Age-AAAAAAAAAAAAAAAAAAAABQ==" or Base64URL payloads containing '-'
                Matcher suffixMatcher = BQU_ID_SUFFIX.matcher(cleanFallback);
                if (suffixMatcher.find()) {
                    decodeBqUuidString(suffixMatcher.group(1)).ifPresent(u -> addUuidAliases(u, aliases));
                }
            }
        }
        return aliases;
    }

    private static void addDecodedUuidAliases(String raw, List<String> aliases) {
        if (raw == null || raw.isBlank() || isNbtListEntryKey(raw)) return;
        String trimmed = raw.trim();
        Optional<UUID> decoded = decodeBqUuidString(trimmed);
        decoded.ifPresent(u -> addUuidAliases(u, aliases));
        addUnique(aliases, trimmed);
    }

    private static void addUuidAliases(UUID u, List<String> aliases) {
        String dashed = u.toString().toLowerCase(Locale.ROOT);
        String compact = dashed.replace("-", "");
        ByteBuffer buf = ByteBuffer.allocate(16);
        buf.putLong(u.getMostSignificantBits());
        buf.putLong(u.getLeastSignificantBits());
        byte[] bytes = buf.array();
        String b64 = Base64.getEncoder().encodeToString(bytes);
        String b64Url = Base64.getUrlEncoder().encodeToString(bytes);
        String b64UrlNoPad = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        addUnique(aliases, dashed);
        addUnique(aliases, compact);
        addUnique(aliases, b64);
        addUnique(aliases, b64Url);
        addUnique(aliases, b64UrlNoPad);
    }

    private static Optional<UUID> decodeBqUuidString(String raw) {
        if (raw == null) return Optional.empty();
        String s = raw.trim();
        if (s.isEmpty() || isNbtListEntryKey(s)) return Optional.empty();
        if (s.length() == 36 && s.indexOf('-') == 8) {
            try {
                return Optional.of(UUID.fromString(s));
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (HEX_32.matcher(s).matches()) {
            String dashed = s.substring(0, 8) + "-" + s.substring(8, 12) + "-"
                    + s.substring(12, 16) + "-" + s.substring(16, 20) + "-" + s.substring(20, 32);
            try {
                return Optional.of(UUID.fromString(dashed));
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (BASE64_UUID.matcher(s).matches()) {
            try {
                String urlSafe = s.replace('+', '-').replace('/', '_');
                byte[] bytes = Base64.getUrlDecoder().decode(urlSafe);
                if (bytes.length == 16) {
                    ByteBuffer buf = ByteBuffer.wrap(bytes);
                    return Optional.of(new UUID(buf.getLong(), buf.getLong()));
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        return Optional.empty();
    }

    private static void addUnique(List<String> list, String value) {
        if (value == null || value.isEmpty()) return;
        for (String existing : list) {
            if (existing.equalsIgnoreCase(value)) return;
        }
        list.add(value);
    }

    private static void registerQuestAliases(Map<String, QuestSummary> defById, QuestSummary qs, String id) {
        if (defById == null || qs == null || id == null || id.isBlank() || isNbtListEntryKey(id)) return;
        List<String> aliases = new ArrayList<>();
        addDecodedUuidAliases(id, aliases);
        for (String alias : aliases) {
            defById.putIfAbsent(alias.toLowerCase(Locale.ROOT), qs);
        }
    }

    private static QuestSummary lookupQuestDef(Map<String, QuestSummary> defById, String rawId) {
        if (defById == null || rawId == null || rawId.isBlank() || isNbtListEntryKey(rawId)) return null;
        String direct = rawId.trim().toLowerCase(Locale.ROOT);
        QuestSummary hit = defById.get(direct);
        if (hit != null) return hit;
        Optional<UUID> decoded = decodeBqUuidString(rawId);
        if (decoded.isPresent()) {
            String dashed = decoded.get().toString().toLowerCase(Locale.ROOT);
            hit = defById.get(dashed);
            if (hit != null) return hit;
            return defById.get(dashed.replace("-", ""));
        }
        return null;
    }

    private static String canonicalQuestId(Map<String, QuestSummary> defById, String rawId) {
        QuestSummary def = lookupQuestDef(defById, rawId);
        if (def != null && !def.id().isBlank()) return def.id();
        return rawId;
    }

    private static void loadBqLangFiles(Path rootDir, Path allowedRoot, Map<String, String> langMap) {
        if (rootDir == null || !Files.isDirectory(rootDir) || Files.isSymbolicLink(rootDir)) return;
        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(rootDir, 5)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(allowedRoot))
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return n.endsWith(".lang");
                    })
                    .forEach(files::add);
        } catch (IOException ignored) {
            return;
        }
        files.sort(Comparator.comparingInt((Path p) -> {
            String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
            if (n.equals("en_us.lang")) return 0;
            if (n.equals("en_gb.lang")) return 1;
            return 2;
        }).thenComparing(Path::toString));

        for (Path f : files) {
            try {
                for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) continue;
                    int eq = trimmed.indexOf('=');
                    if (eq <= 0 || eq + 1 >= trimmed.length()) continue;
                    String k = trimmed.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                    String v = stripMcFormatting(trimmed.substring(eq + 1).replace("\\n", " ").replace("%n", " "));
                    if (!k.isEmpty() && !v.isEmpty()) {
                        langMap.putIfAbsent(k, v);
                    }
                }
            } catch (IOException ignored) {
            }
        }
    }

    private static String resolveBqLangText(String raw, Map<String, String> langMap) {
        if (raw == null || raw.isBlank()) return "";
        String cleaned = stripMcFormatting(raw.replace("\\n", " ").replace("%n", " "));
        if (langMap == null || langMap.isEmpty()) return cleaned;
        String exact = langMap.get(cleaned.toLowerCase(Locale.ROOT));
        if (exact != null && !exact.isBlank()) return exact;
        return cleaned;
    }

    private static Long getLongByPrefix(JsonObject obj, String prefix) {
        if (obj == null) return null;
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            if ((e.getKey().equals(prefix) || e.getKey().startsWith(prefix + ":")) && e.getValue().isJsonPrimitive()) {
                try {
                    String raw = e.getValue().getAsString().trim();
                    if (raw.endsWith("L") || raw.endsWith("l")) {
                        raw = raw.substring(0, raw.length() - 1);
                    }
                    return Long.parseLong(raw);
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    private static JsonElement getElementByPrefix(JsonObject obj, String prefix) {
        if (obj == null) return null;
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            if (e.getKey().equals(prefix) || e.getKey().startsWith(prefix + ":")) {
                return e.getValue();
            }
        }
        return null;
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
