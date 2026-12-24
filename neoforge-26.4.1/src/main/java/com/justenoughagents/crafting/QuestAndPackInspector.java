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
 * 2. FTB Quests chapters (`config/ftbquests/quests/chapters/**.snbt`) and lang files (`config/ftbquests/quests/lang/en_us.snbt`)
 * 3. Better Questing / BQU quest databases (`DefaultQuests.json`, `QuestDatabase.json`, split `DefaultQuests/Quests/**`, `QuestLines/**`, and `.lang`/`.json` localizations)
 *
 * Zero hard mod dependencies — degrades cleanly when a quest mod is not installed.
 */
public final class QuestAndPackInspector {
    private static final Pattern SNBT_TITLE = Pattern.compile("(?m)^\\s*title\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_SUBTITLE = Pattern.compile("(?m)^\\s*subtitle\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_ITEM = Pattern.compile("item\\s*:\\s*\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"");
    private static final Pattern SNBT_ITEM_OBJ = Pattern.compile("item\\s*:\\s*\\{[^}]*?\\bid\\s*:\\s*\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"");
    private static final Pattern SNBT_ID = Pattern.compile("(?m)^\\s*id\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_INLINE_ID = Pattern.compile("\\bid\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_QUOTED = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_UUID_FIELD = Pattern.compile("(?m)^\\s*uuid\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_NAME_FIELD = Pattern.compile("(?m)^\\s*name\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_PLAYER_NAME_FIELD = Pattern.compile("(?m)^\\s*player_name\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_FTBTEAMS_DISPLAY_NAME = Pattern.compile("\"ftbteams:display_name\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_ENTRY_KEY = Pattern.compile("(?m)^\\s*(?:\"([^\"]+)\"|([A-Za-z0-9_.-]+))\\s*:\\s*([^\\r\\n]+)");
    private static final Pattern SNBT_TEAM_ID = Pattern.compile("(?m)^\\s*(?:id|team_id)\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_QUESTS_KEY = Pattern.compile("(?m)^\\s*quests\\s*:\\s*\\[");
    private static final Pattern FORMATTING_CODES = Pattern.compile("[&§][0-9a-fk-orA-FK-OR]");
    private static final Pattern NBT_ENTRY_KEY = Pattern.compile("^(\\d+):(?:[0-9]|1[0-2])$");
    private static final Pattern HEX_UUID_32 = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final Pattern HEX_UUID_DASHED = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern BASE64_UUID_CHARS = Pattern.compile("^[A-Za-z0-9+/=_-]{22,24}$");
    private static final Pattern UNRESOLVED_NBT_ID = Pattern.compile("^unresolved-bq-entry-(\\d+)$");
    private static final String UNRESOLVED_NBT_PREFIX = "unresolved-bq-entry-";
    private static final String SYNTHETIC_DEF_PREFIX = "bq-entry-";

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

    /**
     * Inspects completed (and optionally in-progress) quests for a player from world save progress files:
     * - FTB Quests (`<world>/ftbquests/*.snbt`, `data/ftbquests/*.snbt`, `serverconfig/ftbquests/*.snbt`)
     *   with FTB Teams player->party UUID resolution (`<world>/ftbteams/**.snbt`).
     * - Better Questing (`<world>/betterquesting/QuestProgress.json` and split `QuestProgress/**.json`)
     *   with `usercache.json` player name<->UUID lookup.
     * Enriches quest IDs with chapter/title metadata from `config/ftbquests` and `config/betterquesting`.
     */
    public static String inspectCompletedQuests(
            Path gameDir,
            Path worldDir,
            String playerNameOrUuid,
            String query,
            String status,
            int limit
    ) {
        return inspectCompletedQuests(gameDir, worldDir, playerNameOrUuid, query, status, limit, "");
    }

    /**
     * Inspects completed (and optionally in-progress) quests for a player from world save progress files:
     * - FTB Quests (`<world>/ftbquests/*.snbt`, `data/ftbquests/*.snbt`, `serverconfig/ftbquests/*.snbt`)
     *   with FTB Teams player->party UUID resolution (`<world>/ftbteams/**.snbt`, `data/ftbteams/**.snbt`).
     * - Better Questing / BQU (`<world>/betterquesting/QuestProgress.json` and split `QuestProgress/**.json`)
     *   with live player name hint, `NameCache.json`, and `usercache.json` player name<->UUID lookup.
     * Enriches quest IDs with chapter/title metadata from `config/ftbquests` (including `lang/en_us.snbt`)
     * and `config/betterquesting` / `<world>/betterquesting` (including `QuestDatabase.json`, `DefaultQuests/`,
     * `QuestLines/`, and `.lang`/`.json` localizations).
     */
    public static String inspectCompletedQuests(
            Path gameDir,
            Path worldDir,
            String playerNameOrUuid,
            String query,
            String status,
            int limit,
            String playerNameHint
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
        String sanitizedHint = sanitizePlayerName(playerNameHint);
        String mode = status == null || status.isBlank() ? "completed" : status.trim().toLowerCase(Locale.ROOT);
        if (!mode.equals("completed") && !mode.equals("in_progress") && !mode.equals("all")) {
            mode = "completed";
        }
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int maxResults = Math.max(1, Math.min(limit <= 0 ? 25 : limit, 60));

        // Load quest definitions for human-readable titles/chapters & taskId -> questId mapping
        List<QuestSummary> allDefs = new ArrayList<>();
        Set<String> chapters = new LinkedHashSet<>();
        Map<String, String> taskToQuestId = new LinkedHashMap<>();
        Map<String, QuestSummary> defById = new LinkedHashMap<>();
        Map<String, QuestSummary> defByNbtKey = new LinkedHashMap<>();
        if (gameDir != null) {
            parseFtbQuests(gameDir, allDefs, chapters, taskToQuestId);
            for (QuestSummary qs : allDefs) {
                defById.putIfAbsent(qs.id().toLowerCase(Locale.ROOT), qs);
            }
        }
        parseBetterQuesting(gameDir, normWorld, allDefs, chapters, defById, defByNbtKey);

        // Load player name <-> uuid lookup (live hint > NameCache.json > usercache.json > FTB Teams)
        Map<String, String> nameToUuid = new LinkedHashMap<>();
        Map<String, String> uuidToName = new LinkedHashMap<>();
        if (!sanitizedHint.isEmpty() && isUuidLike(requestedPlayer)) {
            String reqUuid = normalizeUuidKey(requestedPlayer);
            uuidToName.put(reqUuid, sanitizedHint);
            nameToUuid.putIfAbsent(sanitizedHint.toLowerCase(Locale.ROOT), reqUuid);
        }
        loadBetterQuestingNameCache(normWorld.resolve("betterquesting").resolve("NameCache.json"), normWorld, nameToUuid, uuidToName);
        loadBetterQuestingNameCache(normWorld.resolve("NameCache.json"), normWorld, nameToUuid, uuidToName);
        if (gameDir != null) {
            Path normGame = gameDir.toAbsolutePath().normalize();
            loadBetterQuestingNameCache(normGame.resolve("config").resolve("betterquesting").resolve("NameCache.json"), normGame, nameToUuid, uuidToName);
            loadBetterQuestingNameCache(normGame.resolve("betterquesting").resolve("NameCache.json"), normGame, nameToUuid, uuidToName);
            loadUserCache(normGame.resolve("usercache.json"), normGame, nameToUuid, uuidToName);
        }
        loadUserCache(normWorld.resolve("usercache.json"), normWorld, nameToUuid, uuidToName);
        if (normWorld.getParent() != null) {
            Path parent = normWorld.getParent();
            loadUserCache(parent.resolve("usercache.json"), parent, nameToUuid, uuidToName);
            if (parent.getParent() != null) {
                Path gp = parent.getParent();
                loadUserCache(gp.resolve("usercache.json"), gp, nameToUuid, uuidToName);
            }
        }

        // Collect completed / in-progress progress records from both FTB Quests and Better Questing
        List<PlayerQuestProgress> progressRecords = new ArrayList<>();
        collectFtbQuestProgress(normWorld, requestedPlayer, nameToUuid, uuidToName, taskToQuestId, defById, progressRecords);
        collectBetterQuestingProgress(normWorld, requestedPlayer, nameToUuid, uuidToName, defById, defByNbtKey, progressRecords);

        if (progressRecords.isEmpty()) {
            boolean hasAnyProgressDir = Files.isDirectory(normWorld.resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("data").resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("serverconfig").resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("betterquesting"));
            if (!hasAnyProgressDir) {
                return "No quest progress files found in this world (checked ftbquests/, data/ftbquests/, serverconfig/ftbquests/, betterquesting/).";
            }
            if (!requestedPlayer.isEmpty()) {
                String resolvedName = !sanitizedHint.isEmpty()
                        ? sanitizedHint
                        : uuidToName.getOrDefault(normalizeUuidKey(requestedPlayer), "");
                String playerLabel = !resolvedName.isEmpty()
                        ? (isUuidLike(requestedPlayer) ? resolvedName + " [" + normalizeUuidKey(requestedPlayer) + "]" : resolvedName)
                        : requestedPlayer;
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
            QuestSummary def = defById.get(id.toLowerCase(Locale.ROOT));
            Matcher unresolvedMatcher = UNRESOLVED_NBT_ID.matcher(id);
            boolean isUnresolvedNbt = def == null && unresolvedMatcher.matches();
            String chapter = def != null ? def.chapter() : "Unknown";
            String title;
            if (def != null && !def.title().isBlank()) {
                title = def.title();
            } else if (isUnresolvedNbt) {
                title = "Unresolved Better Questing entry (missing questID; NBT list index " + unresolvedMatcher.group(1) + ")";
            } else {
                title = id;
            }
            String itemsStr = (def != null && !def.items().isEmpty())
                    ? String.join(", ", def.items().subList(0, Math.min(3, def.items().size())))
                    : "";
            if (!q.isEmpty()) {
                boolean hit = (!isUnresolvedNbt && id.toLowerCase(Locale.ROOT).contains(q))
                        || chapter.toLowerCase(Locale.ROOT).contains(q)
                        || title.toLowerCase(Locale.ROOT).contains(q)
                        || (def != null && def.items().stream().anyMatch(it -> it.toLowerCase(Locale.ROOT).contains(q)));
                if (!hit) continue;
            }
            matchedTotal++;
            if (lines.size() < maxResults) {
                StringBuilder row = new StringBuilder();
                row.append(" - [").append(chapter).append("] ").append(title);
                if (!isUnresolvedNbt && !id.startsWith(SYNTHETIC_DEF_PREFIX)) {
                    String displayId = (def != null && !def.id().startsWith(SYNTHETIC_DEF_PREFIX)) ? def.id() : id;
                    row.append(" (id: ").append(displayId).append(")");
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
        // Expand with FTB Teams party/team UUIDs (and populate FTB Teams player/display names)
        Map<String, Set<String>> playerToTeamUuids = loadFtbTeamsMapping(worldDir, nameToUuid, uuidToName);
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
                    String fileName = sanitizePlayerName(matchFirst(SNBT_NAME_FIELD, text).orElse(""));
                    String normFileUuid = normalizeUuidKey(fileUuid);
                    if (isUuidLike(fileName)) {
                        fileName = "";
                    }
                    if (!fileName.isEmpty() && !normFileUuid.isEmpty()) {
                        uuidToName.putIfAbsent(normFileUuid, fileName);
                        nameToUuid.putIfAbsent(fileName.toLowerCase(Locale.ROOT), normFileUuid);
                    }
                    if (fileName.isEmpty()) {
                        String cached = uuidToName.get(normFileUuid);
                        if (cached != null) fileName = cached;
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
                        if (mappedQuest != null && !defById.containsKey(rawId.toLowerCase(Locale.ROOT))) {
                            continue;
                        }
                        if (defById.isEmpty() || defById.containsKey(rawId.toLowerCase(Locale.ROOT)) || mappedQuest == null) {
                            completed.add(rawId);
                        }
                    }

                    Set<String> inProgress = new LinkedHashSet<>();
                    for (String startedId : extractSectionKeys(text, "started")) {
                        if (!completed.contains(startedId)) inProgress.add(startedId);
                    }
                    for (Map.Entry<String, String> tp : extractSectionEntries(text, "task_progress").entrySet()) {
                        String val = tp.getValue().trim();
                        if (val.isEmpty() || val.equals("0") || val.equals("0L") || val.equalsIgnoreCase("false")) continue;
                        String qId = taskToQuestId.getOrDefault(tp.getKey().toLowerCase(Locale.ROOT), tp.getKey());
                        if (!completed.contains(qId)) inProgress.add(qId);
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

    private static Map<String, Set<String>> loadFtbTeamsMapping(
            Path worldDir,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        Map<String, Set<String>> map = new LinkedHashMap<>();
        List<Path> teamDirs = List.of(
                worldDir.resolve("ftbteams"),
                worldDir.resolve("data").resolve("ftbteams")
        );
        for (Path teamsDir : teamDirs) {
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
                        String teamId = normalizeUuidKey(matchFirst(SNBT_TEAM_ID, text).orElse(fileStem));
                        String stemKey = normalizeUuidKey(fileStem);
                        if (!teamId.isEmpty() && !stemKey.isEmpty()) {
                            map.computeIfAbsent(stemKey, k -> new LinkedHashSet<>()).add(teamId);
                        }
                        String displayName = sanitizePlayerName(
                                matchFirst(SNBT_PLAYER_NAME_FIELD, text)
                                        .or(() -> matchFirst(SNBT_FTBTEAMS_DISPLAY_NAME, text))
                                        .or(() -> matchFirst(SNBT_NAME_FIELD, text))
                                        .orElse("")
                        );
                        if (!displayName.isEmpty() && !isUuidLike(displayName) && !teamId.isEmpty()) {
                            uuidToName.putIfAbsent(teamId, displayName);
                            nameToUuid.putIfAbsent(displayName.toLowerCase(Locale.ROOT), teamId);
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
            Map<String, QuestSummary> defByNbtKey,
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
            try (Stream<Path> walk = Files.walk(splitProgress, 6)) {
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
                JsonObject qpMap = getObjectByPrefix(root, "questProgress");
                if (qpMap != null) {
                    for (Map.Entry<String, JsonElement> entry : qpMap.entrySet()) {
                        if (!entry.getValue().isJsonObject()) continue;
                        parseBqQuestProgressEntry(entry.getKey(), entry.getValue().getAsJsonObject(), defById, defByNbtKey, completedByUuid, inProgressByUuid);
                    }
                } else {
                    String stem = file.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                    parseBqQuestProgressEntry(stem, root, defById, defByNbtKey, completedByUuid, inProgressByUuid);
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
            String fallbackKey,
            JsonObject obj,
            Map<String, QuestSummary> defById,
            Map<String, QuestSummary> defByNbtKey,
            Map<String, Set<String>> completedByUuid,
            Map<String, Set<String>> inProgressByUuid
    ) {
        String questId = resolveProgressQuestId(obj, fallbackKey, defById, defByNbtKey);

        // Format A: completed:9 -> { "0:10": { "uuid:8": "...", "timestamp:4": ... } } or [ { "uuid:8": "..." } ]
        JsonElement completedEl = getElementByPrefix(obj, "completed");
        if (completedEl != null) {
            Iterable<JsonElement> compEntries = completedEl.isJsonObject()
                    ? completedEl.getAsJsonObject().entrySet().stream().map(Map.Entry::getValue).toList()
                    : (completedEl.isJsonArray() ? completedEl.getAsJsonArray() : List.of());
            for (JsonElement ce : compEntries) {
                if (!ce.isJsonObject()) continue;
                String uuid = getStringByPrefix(ce.getAsJsonObject(), "uuid");
                String key = normalizeUuidKey(uuid);
                if (!key.isEmpty()) {
                    completedByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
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
        // Task-level progress (completeUsers / userProgress)
        JsonElement tasksEl = getElementByPrefix(obj, "tasks");
        if (tasksEl != null) {
            Iterable<JsonElement> taskEntries = tasksEl.isJsonObject()
                    ? tasksEl.getAsJsonObject().entrySet().stream().map(Map.Entry::getValue).toList()
                    : (tasksEl.isJsonArray() ? tasksEl.getAsJsonArray() : List.of());
            for (JsonElement taskEl : taskEntries) {
                if (!taskEl.isJsonObject()) continue;
                JsonObject task = taskEl.getAsJsonObject();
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
                        String key = normalizeUuidKey(uuid);
                        if (!key.isEmpty()) {
                            inProgressByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                        }
                    }
                }
            }
        }
    }

    private static String resolveProgressQuestId(
            JsonObject obj,
            String fallbackKey,
            Map<String, QuestSummary> defById,
            Map<String, QuestSummary> defByNbtKey
    ) {
        List<String> aliases = extractBqIdAliases(obj, "questID");
        if (aliases.isEmpty()) {
            aliases = extractBqIdAliases(obj, "integerID");
        } else {
            aliases.addAll(extractBqIdAliases(obj, "integerID"));
        }

        // First prefer an alias that matches a known quest definition
        for (String alias : aliases) {
            QuestSummary hit = defById.get(alias.toLowerCase(Locale.ROOT));
            if (hit != null) {
                return hit.id();
            }
        }
        if (!aliases.isEmpty()) {
            return aliases.get(0);
        }

        // No explicit questID/integerID inside the entry; inspect fallbackKey (map key or split filename)
        String trimmedKey = fallbackKey == null ? "" : fallbackKey.trim();
        Matcher nbtMatcher = NBT_ENTRY_KEY.matcher(trimmedKey);
        if (nbtMatcher.matches()) {
            // Only match definitions that also lacked an explicit questID and share this exact NBT map key
            QuestSummary fallbackDef = defByNbtKey.get(trimmedKey);
            if (fallbackDef != null) {
                return fallbackDef.id();
            }
            // Never expose raw "2:10" as a quest ID or mislabel it as Chapter 2 Quest 10
            return UNRESOLVED_NBT_PREFIX + nbtMatcher.group(1);
        }

        List<String> fileAliases = extractIdAliasesFromFilename(trimmedKey);
        for (String alias : fileAliases) {
            QuestSummary hit = defById.get(alias.toLowerCase(Locale.ROOT));
            if (hit != null) {
                return hit.id();
            }
        }
        if (!fileAliases.isEmpty()) {
            return fileAliases.get(0);
        }
        return trimmedKey.isEmpty() ? UNRESOLVED_NBT_PREFIX + "0" : trimmedKey;
    }

    private static void loadBetterQuestingNameCache(
            Path file,
            Path allowedRoot,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        if (file == null || allowedRoot == null) return;
        Path normFile = file.toAbsolutePath().normalize();
        if (!normFile.startsWith(allowedRoot.toAbsolutePath().normalize())
                || !Files.isRegularFile(normFile)
                || Files.isSymbolicLink(normFile)) {
            return;
        }
        try {
            JsonElement el = JsonParser.parseString(Files.readString(normFile, StandardCharsets.UTF_8));
            if (el.isJsonArray()) {
                readNameCacheArray(el.getAsJsonArray(), nameToUuid, uuidToName);
                return;
            }
            if (!el.isJsonObject()) return;
            JsonObject root = el.getAsJsonObject();
            JsonElement cacheEl = getElementByPrefix(root, "nameCache");
            if (cacheEl != null && cacheEl.isJsonObject()) {
                readNameCacheObject(cacheEl.getAsJsonObject(), nameToUuid, uuidToName);
            } else if (cacheEl != null && cacheEl.isJsonArray()) {
                readNameCacheArray(cacheEl.getAsJsonArray(), nameToUuid, uuidToName);
            } else {
                readNameCacheObject(root, nameToUuid, uuidToName);
            }
        } catch (Exception ignored) {
        }
    }

    private static void readNameCacheObject(JsonObject obj, Map<String, String> nameToUuid, Map<String, String> uuidToName) {
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            JsonElement val = entry.getValue();
            if (val.isJsonObject()) {
                JsonObject rec = val.getAsJsonObject();
                String uuid = getStringByPrefix(rec, "uuid");
                if (uuid.isEmpty() && isUuidLike(entry.getKey())) {
                    uuid = entry.getKey();
                }
                String name = getStringByPrefix(rec, "name");
                if (name.isEmpty()) name = getStringByPrefix(rec, "player");
                registerPlayerMapping(uuid, name, nameToUuid, uuidToName);
            } else if (val.isJsonPrimitive() && isUuidLike(entry.getKey())) {
                registerPlayerMapping(entry.getKey(), val.getAsString(), nameToUuid, uuidToName);
            }
        }
    }

    private static void readNameCacheArray(JsonArray arr, Map<String, String> nameToUuid, Map<String, String> uuidToName) {
        for (JsonElement entry : arr) {
            if (!entry.isJsonObject()) continue;
            JsonObject rec = entry.getAsJsonObject();
            String uuid = getStringByPrefix(rec, "uuid");
            String name = getStringByPrefix(rec, "name");
            if (name.isEmpty()) name = getStringByPrefix(rec, "player");
            registerPlayerMapping(uuid, name, nameToUuid, uuidToName);
        }
    }

    private static void registerPlayerMapping(String rawUuid, String rawName, Map<String, String> nameToUuid, Map<String, String> uuidToName) {
        String uuid = normalizeUuidKey(rawUuid);
        String name = sanitizePlayerName(rawName);
        if (!uuid.isEmpty() && !name.isEmpty() && !isUuidLike(name)) {
            uuidToName.putIfAbsent(uuid, name);
            nameToUuid.putIfAbsent(name.toLowerCase(Locale.ROOT), uuid);
        }
    }

    private static void loadUserCache(Path file, Path allowedRoot, Map<String, String> nameToUuid, Map<String, String> uuidToName) {
        if (file == null || allowedRoot == null) return;
        Path normFile = file.toAbsolutePath().normalize();
        if (!normFile.startsWith(allowedRoot.toAbsolutePath().normalize())
                || !Files.isRegularFile(normFile)
                || Files.isSymbolicLink(normFile)) {
            return;
        }
        try {
            JsonElement el = JsonParser.parseString(Files.readString(normFile, StandardCharsets.UTF_8));
            if (!el.isJsonArray()) return;
            for (JsonElement entry : el.getAsJsonArray()) {
                if (!entry.isJsonObject()) continue;
                JsonObject o = entry.getAsJsonObject();
                String name = o.has("name") && o.get("name").isJsonPrimitive() ? o.get("name").getAsString().trim() : "";
                String uuid = o.has("uuid") && o.get("uuid").isJsonPrimitive() ? o.get("uuid").getAsString() : "";
                registerPlayerMapping(uuid, name, nameToUuid, uuidToName);
            }
        } catch (Exception ignored) {
        }
    }

    private static String sanitizePlayerName(String raw) {
        if (raw == null) return "";
        String cleaned = FORMATTING_CODES.matcher(raw.replace("\r", "").replace("\n", "")).replaceAll("").trim();
        return cleaned;
    }

    private static boolean isUuidLike(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        return HEX_UUID_32.matcher(s).matches() || HEX_UUID_DASHED.matcher(s).matches();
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

    private static String normalizeUuidKey(String raw) {
        if (raw == null) return "";
        return raw.trim().toLowerCase(Locale.ROOT).replace("-", "");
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
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                while (i < text.length() && text.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    // ---- FTB Quests SNBT Parser ----
    private static void parseFtbQuests(Path gameDir, List<QuestSummary> out, Set<String> chapters) {
        parseFtbQuests(gameDir, out, chapters, null);
    }

    private static void parseFtbQuests(Path gameDir, List<QuestSummary> out, Set<String> chapters, Map<String, String> taskToQuestId) {
        Path normGame = gameDir.toAbsolutePath().normalize();
        Path questsRoot = normGame.resolve("config").resolve("ftbquests").resolve("quests");
        Path chaptersDir = questsRoot.resolve("chapters");
        if (!Files.isDirectory(chaptersDir) || Files.isSymbolicLink(chaptersDir)) return;

        Map<String, String> langMap = loadFtbQuestsLang(questsRoot, normGame);

        List<Path> snbtFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(chaptersDir, 4)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(normGame))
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
                Matcher qm = SNBT_QUESTS_KEY.matcher(text);
                int questsIdx = qm.find() ? qm.start() : text.indexOf("quests:");
                String header = questsIdx > 0 ? text.substring(0, questsIdx) : text;
                String chapterId = extractTopLevelSnbtString(header, "id").orElse("");
                String chapterTitle = extractTopLevelSnbtString(header, "title").orElse("");
                chapterTitle = resolveFtbLangText(chapterTitle, langMap);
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
                    String qId = extractTopLevelSnbtString(qb, "id").orElse("quest");
                    String qIdLower = qId.toLowerCase(Locale.ROOT);
                    String qTitle = resolveFtbLangText(extractTopLevelSnbtString(qb, "title").orElse(""), langMap);
                    if (qTitle.isBlank()) {
                        qTitle = langMap.getOrDefault("quest." + qIdLower + ".title", "");
                    }
                    String qSub = resolveFtbLangText(extractTopLevelSnbtString(qb, "subtitle").orElse(""), langMap);
                    if (qSub.isBlank()) {
                        qSub = langMap.getOrDefault("quest." + qIdLower + ".quest_subtitle", "");
                    }
                    if (qSub.isBlank()) {
                        qSub = langMap.getOrDefault("quest." + qIdLower + ".subtitle", "");
                    }
                    String qDesc = extractSnbtStringArray(qb, "description");
                    if (qDesc.isBlank()) {
                        qDesc = langMap.getOrDefault("quest." + qIdLower + ".quest_desc", "");
                    }
                    if (qDesc.isBlank()) {
                        qDesc = langMap.getOrDefault("quest." + qIdLower + ".description", "");
                    }
                    if (!qSub.isBlank()) {
                        qDesc = qDesc.isBlank() ? qSub : qSub + " — " + qDesc;
                    }

                    Set<String> items = new LinkedHashSet<>();
                    Matcher im = SNBT_ITEM.matcher(qb);
                    while (im.find()) {
                        items.add(im.group(1));
                    }
                    Matcher iom = SNBT_ITEM_OBJ.matcher(qb);
                    while (iom.find()) {
                        items.add(iom.group(1));
                    }

                    String firstTaskTitle = "";
                    int tasksIdx = qb.indexOf("tasks:");
                    if (tasksIdx >= 0) {
                        int tArr = qb.indexOf('[', tasksIdx);
                        if (tArr >= 0) {
                            for (String tb : extractTopLevelBraceBlocks(qb, tArr + 1)) {
                                Optional<String> tidOpt = extractTopLevelSnbtString(tb, "id");
                                if (tidOpt.isPresent()) {
                                    String tid = tidOpt.get();
                                    if (taskToQuestId != null) {
                                        taskToQuestId.put(tid.toLowerCase(Locale.ROOT), qId);
                                    }
                                    if (firstTaskTitle.isBlank()) {
                                        String tt = resolveFtbLangText(extractTopLevelSnbtString(tb, "title").orElse(""), langMap);
                                        if (tt.isBlank()) {
                                            tt = langMap.getOrDefault("task." + tid.toLowerCase(Locale.ROOT) + ".title", "");
                                        }
                                        if (!tt.isBlank()) firstTaskTitle = tt;
                                    }
                                }
                            }
                        }
                    }
                    if (qTitle.isBlank() && !firstTaskTitle.isBlank()) {
                        qTitle = firstTaskTitle;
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

    private static Map<String, String> loadFtbQuestsLang(Path questsRoot, Path allowedRoot) {
        Map<String, String> lang = new LinkedHashMap<>();
        Path langDir = questsRoot.resolve("lang");
        if (!Files.isDirectory(langDir) || Files.isSymbolicLink(langDir)) return lang;

        List<Path> langFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(langDir, 2)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(allowedRoot))
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return n.equals("en_us.snbt") || (n.startsWith("en_") && n.endsWith(".snbt"));
                    })
                    .forEach(langFiles::add);
        } catch (IOException ignored) {
            return lang;
        }
        // Prefer en_us.snbt before other en_*.snbt files
        langFiles.sort(Comparator.comparingInt((Path p) ->
                p.getFileName().toString().equalsIgnoreCase("en_us.snbt") ? 0 : 1)
                .thenComparing(p -> p.getFileName().toString()));

        for (Path f : langFiles) {
            try {
                String text = Files.readString(f, StandardCharsets.UTF_8);
                parseFtbLangSnbt(text, lang);
            } catch (IOException ignored) {
            }
        }
        return lang;
    }

    private static void parseFtbLangSnbt(String text, Map<String, String> out) {
        int openBrace = text.indexOf('{');
        if (openBrace < 0) return;
        int closeBrace = findMatchingBrace(text, openBrace);
        if (closeBrace <= openBrace) return;
        String body = text.substring(openBrace + 1, closeBrace);

        int i = 0;
        int n = body.length();
        while (i < n) {
            // Skip whitespace, commas, comments
            char c = body.charAt(i);
            if (Character.isWhitespace(c) || c == ',') {
                i++;
                continue;
            }
            if (c == '/' && i + 1 < n && body.charAt(i + 1) == '/') {
                while (i < n && body.charAt(i) != '\n') i++;
                continue;
            }
            // Read key (quoted or unquoted)
            String key;
            if (c == '"') {
                int[] end = new int[1];
                key = readSnbtQuotedString(body, i, end);
                i = end[0];
            } else {
                int start = i;
                while (i < n && body.charAt(i) != ':' && !Character.isWhitespace(body.charAt(i))) {
                    i++;
                }
                key = body.substring(start, i);
            }
            while (i < n && Character.isWhitespace(body.charAt(i))) i++;
            if (i >= n || body.charAt(i) != ':') {
                while (i < n && body.charAt(i) != '\n') i++;
                continue;
            }
            i++; // skip ':'
            while (i < n && Character.isWhitespace(body.charAt(i))) i++;
            if (i >= n) break;

            String value = "";
            char v = body.charAt(i);
            if (v == '"') {
                int[] end = new int[1];
                value = cleanQuestText(readSnbtQuotedString(body, i, end));
                i = end[0];
            } else if (v == '[') {
                int arrEnd = findMatchingBracket(body, i);
                if (arrEnd > i) {
                    String slice = body.substring(i + 1, arrEnd);
                    List<String> parts = new ArrayList<>();
                    int j = 0;
                    while (j < slice.length()) {
                        if (slice.charAt(j) == '"') {
                            int[] end = new int[1];
                            String part = cleanQuestText(readSnbtQuotedString(slice, j, end));
                            if (!part.isEmpty()) parts.add(part);
                            j = end[0];
                        } else if (slice.charAt(j) == '/' && j + 1 < slice.length() && slice.charAt(j + 1) == '/') {
                            while (j < slice.length() && slice.charAt(j) != '\n') j++;
                        } else {
                            j++;
                        }
                    }
                    value = String.join(" ", parts);
                    i = arrEnd + 1;
                } else {
                    break;
                }
            } else if (v == '{') {
                int nestedEnd = findMatchingBrace(body, i);
                if (nestedEnd > i) {
                    i = nestedEnd + 1;
                } else {
                    break;
                }
            } else {
                while (i < n && body.charAt(i) != '\n' && body.charAt(i) != ',') i++;
            }

            if (!key.isBlank() && !value.isBlank()) {
                out.putIfAbsent(key.trim().toLowerCase(Locale.ROOT), value);
            }
        }
    }

    private static String resolveFtbLangText(String raw, Map<String, String> langMap) {
        if (raw == null || raw.isBlank()) return "";
        String trimmed = raw.trim();
        if (trimmed.length() >= 3 && trimmed.startsWith("{") && trimmed.endsWith("}")) {
            String key = trimmed.substring(1, trimmed.length() - 1).trim().toLowerCase(Locale.ROOT);
            String hit = langMap.get(key);
            if (hit != null && !hit.isBlank()) return hit;
        }
        String direct = langMap.get(trimmed.toLowerCase(Locale.ROOT));
        return (direct != null && !direct.isBlank()) ? direct : cleanQuestText(trimmed);
    }

    private static Optional<String> extractTopLevelSnbtString(String block, String fieldName) {
        int n = block.length();
        int i = 0;
        // Skip outer '{' if this block is wrapped in braces
        while (i < n && Character.isWhitespace(block.charAt(i))) i++;
        if (i < n && block.charAt(i) == '{') i++;

        int depth = 0;
        while (i < n) {
            char c = block.charAt(i);
            if (c == '/' && i + 1 < n && block.charAt(i + 1) == '/') {
                while (i < n && block.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '"') {
                int[] end = new int[1];
                String s = readSnbtQuotedString(block, i, end);
                if (depth == 0 && s.equals(fieldName)) {
                    int j = end[0];
                    while (j < n && Character.isWhitespace(block.charAt(j))) j++;
                    if (j < n && block.charAt(j) == ':') {
                        j++;
                        while (j < n && Character.isWhitespace(block.charAt(j))) j++;
                        if (j < n && block.charAt(j) == '"') {
                            int[] valEnd = new int[1];
                            return Optional.of(cleanQuestText(readSnbtQuotedString(block, j, valEnd)));
                        }
                    }
                }
                i = end[0];
                continue;
            }
            if (c == '{' || c == '[') {
                depth++;
                i++;
                continue;
            }
            if (c == '}' || c == ']') {
                if (depth == 0) break;
                depth--;
                i++;
                continue;
            }
            if (depth == 0 && (Character.isJavaIdentifierStart(c) || c == '_')) {
                int start = i;
                while (i < n && (Character.isJavaIdentifierPart(block.charAt(i)) || block.charAt(i) == '-')) {
                    i++;
                }
                String key = block.substring(start, i);
                if (key.equals(fieldName)) {
                    int j = i;
                    while (j < n && Character.isWhitespace(block.charAt(j))) j++;
                    if (j < n && block.charAt(j) == ':') {
                        j++;
                        while (j < n && Character.isWhitespace(block.charAt(j))) j++;
                        if (j < n && block.charAt(j) == '"') {
                            int[] valEnd = new int[1];
                            return Optional.of(cleanQuestText(readSnbtQuotedString(block, j, valEnd)));
                        }
                    }
                }
                continue;
            }
            i++;
        }
        return Optional.empty();
    }

    private static String readSnbtQuotedString(String text, int quoteStart, int[] outEnd) {
        StringBuilder sb = new StringBuilder();
        int i = quoteStart + 1;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < n) {
                char next = text.charAt(i + 1);
                if (next == 'n') sb.append(' ');
                else if (next == 'r') { /* skip */ }
                else if (next == 't') sb.append(' ');
                else sb.append(next);
                i += 2;
                continue;
            }
            if (c == '"') {
                outEnd[0] = i + 1;
                return sb.toString();
            }
            sb.append(c);
            i++;
        }
        outEnd[0] = n;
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

    private static String cleanQuestText(String raw) {
        if (raw == null) return "";
        return FORMATTING_CODES.matcher(raw).replaceAll("")
                .replace("\\\"", "\"")
                .replace("\\n", " ")
                .trim();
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
        Pattern keyPat = Pattern.compile("(?m)(?:^|[,\\s{])" + Pattern.quote(key) + "\\s*:\\s*\\[");
        Matcher km = keyPat.matcher(block);
        if (!km.find()) return "";
        int open = block.indexOf('[', km.start());
        if (open < 0) return "";
        int close = findMatchingBracket(block, open);
        if (close <= open) return "";
        String slice = block.substring(open + 1, close);
        List<String> parts = new ArrayList<>();
        int i = 0;
        while (i < slice.length()) {
            if (slice.charAt(i) == '"') {
                int[] end = new int[1];
                String s = cleanQuestText(readSnbtQuotedString(slice, i, end));
                if (!s.isEmpty()) parts.add(s);
                i = end[0];
            } else {
                i++;
            }
        }
        return String.join(" ", parts);
    }

    private static Optional<String> matchFirst(Pattern p, String text) {
        Matcher m = p.matcher(text);
        if (m.find()) {
            return Optional.of(cleanQuestText(m.group(1)));
        }
        return Optional.empty();
    }

    // ---- Better Questing / BQU JSON Parser ----
    private static void parseBetterQuesting(Path gameDir, List<QuestSummary> out, Set<String> chapters) {
        parseBetterQuesting(gameDir, null, out, chapters, new LinkedHashMap<>(), new LinkedHashMap<>());
    }

    private static void parseBetterQuesting(
            Path gameDir,
            Path worldDir,
            List<QuestSummary> out,
            Set<String> chapters,
            Map<String, QuestSummary> defById,
            Map<String, QuestSummary> defByNbtKey
    ) {
        List<Path> bqRoots = new ArrayList<>();
        Map<Path, Path> rootToSandbox = new LinkedHashMap<>();
        if (gameDir != null) {
            Path normGame = gameDir.toAbsolutePath().normalize();
            Path cfgBq = normGame.resolve("config").resolve("betterquesting");
            if (Files.isDirectory(cfgBq) && !Files.isSymbolicLink(cfgBq)) {
                bqRoots.add(cfgBq);
                rootToSandbox.put(cfgBq, normGame);
            }
        }
        if (worldDir != null) {
            Path normWorld = worldDir.toAbsolutePath().normalize();
            Path worldBq = normWorld.resolve("betterquesting");
            if (Files.isDirectory(worldBq) && !Files.isSymbolicLink(worldBq)) {
                bqRoots.add(worldBq);
                rootToSandbox.put(worldBq, normWorld);
            }
        }
        if (bqRoots.isEmpty()) return;

        // Load localization (.lang & .json) files across config/betterquesting and resources/**/lang/
        Map<String, String> bqLang = loadBetterQuestingLang(gameDir, bqRoots, rootToSandbox);

        // Pass 1: collect quest line (chapter) -> quest alias mappings
        Map<String, String> questAliasToChapter = new LinkedHashMap<>();
        List<Path> questFiles = new ArrayList<>();
        List<Path> lineFiles = new ArrayList<>();
        Set<Path> seenPaths = new LinkedHashSet<>();

        for (Path bqDir : bqRoots) {
            Path sandbox = rootToSandbox.get(bqDir);
            for (String monoName : List.of("DefaultQuests.json", "QuestDatabase.json", "QuestLines.json")) {
                Path mono = bqDir.resolve(monoName).toAbsolutePath().normalize();
                if (mono.startsWith(sandbox) && Files.isRegularFile(mono) && !Files.isSymbolicLink(mono) && seenPaths.add(mono)) {
                    if (monoName.equalsIgnoreCase("QuestLines.json")) {
                        lineFiles.add(mono);
                    } else {
                        questFiles.add(mono);
                    }
                }
            }
            Path splitDir = bqDir.resolve("DefaultQuests");
            if (Files.isDirectory(splitDir) && !Files.isSymbolicLink(splitDir)) {
                try (Stream<Path> walk = Files.walk(splitDir, 6)) {
                    walk.filter(Files::isRegularFile)
                            .filter(p -> !Files.isSymbolicLink(p))
                            .filter(p -> p.toAbsolutePath().normalize().startsWith(sandbox))
                            .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                            .sorted(Comparator.comparing(Path::toString))
                            .forEach(p -> {
                                Path norm = p.toAbsolutePath().normalize();
                                if (!seenPaths.add(norm)) return;
                                String lowerPath = norm.toString().toLowerCase(Locale.ROOT).replace('\\', '/');
                                String fileName = norm.getFileName().toString().toLowerCase(Locale.ROOT);
                                if (fileName.equals("questsettings.json") || fileName.equals("namecache.json") || fileName.equals("questprogress.json")) {
                                    return;
                                }
                                if (lowerPath.contains("/questprogress/") || lowerPath.contains("/lang/")) {
                                    return;
                                }
                                if (lowerPath.contains("/questlines/")) {
                                    lineFiles.add(norm);
                                } else {
                                    questFiles.add(norm);
                                }
                            });
                } catch (IOException ignored) {
                }
            }
        }

        // Parse dedicated quest line files first (support both embedded quests:9 and GTNH BQU QuestLine.json + sibling entry files)
        Map<Path, String> lineDirToChapter = new LinkedHashMap<>();
        List<Path> lineSiblingFiles = new ArrayList<>();
        for (Path lf : lineFiles) {
            try {
                JsonElement parsed = JsonParser.parseString(Files.readString(lf, StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) continue;
                JsonObject root = parsed.getAsJsonObject();
                JsonObject qlObj = getObjectByPrefix(root, "questLines");
                if (qlObj != null) {
                    parseBqQuestLinesMap(qlObj, bqLang, questAliasToChapter, chapters);
                } else if (getObjectByPrefix(root, "properties") != null || lf.getFileName().toString().equalsIgnoreCase("QuestLine.json")) {
                    String stem = lf.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                    String lineChapter = parseBqSingleQuestLine(stem, root, bqLang, questAliasToChapter, chapters);
                    if (!lineChapter.isBlank() && lf.getParent() != null) {
                        lineDirToChapter.put(lf.getParent(), lineChapter);
                    }
                } else {
                    lineSiblingFiles.add(lf);
                }
            } catch (Exception ignored) {
            }
        }
        // Map GTNH BQU QuestLines/<LineFolder>/<QuestEntry>.json sibling files (no properties:10) to their line folder's chapter name
        for (Path sf : lineSiblingFiles) {
            try {
                JsonElement parsed = JsonParser.parseString(Files.readString(sf, StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) continue;
                JsonObject qRef = parsed.getAsJsonObject();
                String chapterName = sf.getParent() != null ? lineDirToChapter.getOrDefault(sf.getParent(), "") : "";
                if (chapterName.isBlank()) {
                    chapterName = cleanBqFolderChapter(sf);
                }
                if (chapterName.isBlank() || chapterName.equals("Better Questing")) continue;
                List<String> refAliases = collectBqRefAliases(qRef);
                String stem = sf.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                for (String fa : extractIdAliasesFromFilename(stem)) {
                    if (!refAliases.contains(fa)) refAliases.add(fa);
                }
                for (String alias : refAliases) {
                    questAliasToChapter.putIfAbsent(alias.toLowerCase(Locale.ROOT), chapterName);
                }
            } catch (Exception ignored) {
            }
        }

        // Collect raw parsed quest records (also extracting any inline questLines:9 inside monolithic DBs)
        List<RawBqQuest> rawQuests = new ArrayList<>();

        for (Path file : questFiles) {
            try {
                JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) continue;
                JsonObject root = parsed.getAsJsonObject();

                JsonObject inlineLines = getObjectByPrefix(root, "questLines");
                if (inlineLines != null) {
                    parseBqQuestLinesMap(inlineLines, bqLang, questAliasToChapter, chapters);
                }

                JsonObject db = getObjectByPrefix(root, "questDatabase");
                if (db != null) {
                    for (Map.Entry<String, JsonElement> entry : db.entrySet()) {
                        if (!entry.getValue().isJsonObject()) continue;
                        RawBqQuest rq = buildRawBqQuest(entry.getKey(), "Better Questing", entry.getValue().getAsJsonObject(), bqLang, questAliasToChapter);
                        if (rq != null) rawQuests.add(rq);
                    }
                } else if (getObjectByPrefix(root, "properties") != null && getObjectByPrefix(root, "questProgress") == null) {
                    String folderFallback = cleanBqFolderChapter(file);
                    String stem = file.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                    RawBqQuest rq = buildRawBqQuest(stem, folderFallback, root, bqLang, questAliasToChapter);
                    if (rq != null) rawQuests.add(rq);
                }
            } catch (Exception ignored) {
            }
        }

        // Pass 2: finalize chapters (since monolithic DefaultQuests.json might define questLines after questDatabase) & deduplicate
        Map<String, Integer> canonicalIndex = new LinkedHashMap<>();
        for (RawBqQuest rq : rawQuests) {
            String resolvedChapter = rq.summary().chapter();
            for (String alias : rq.aliases()) {
                String lineChapter = questAliasToChapter.get(alias.toLowerCase(Locale.ROOT));
                if (lineChapter != null && !lineChapter.isBlank()) {
                    resolvedChapter = lineChapter;
                    break;
                }
            }
            QuestSummary finalized = resolvedChapter.equals(rq.summary().chapter())
                    ? rq.summary()
                    : new QuestSummary(rq.summary().source(), resolvedChapter, rq.summary().id(), rq.summary().title(), rq.summary().description(), rq.summary().items());
            chapters.add(finalized.chapter());

            String canonKey = finalized.id().toLowerCase(Locale.ROOT);
            Integer existingIdx = canonicalIndex.get(canonKey);
            if (existingIdx != null) {
                QuestSummary existing = out.get(existingIdx);
                boolean replace = (existing.title().isBlank() && !finalized.title().isBlank())
                        || ("Better Questing".equals(existing.chapter()) && !"Better Questing".equals(finalized.chapter()));
                if (replace) {
                    out.set(existingIdx, finalized);
                    for (String alias : rq.aliases()) {
                        defById.put(alias.toLowerCase(Locale.ROOT), finalized);
                    }
                    defById.put(canonKey, finalized);
                    if (!rq.hasExplicitId() && !rq.nbtKey().isEmpty()) {
                        defByNbtKey.put(rq.nbtKey(), finalized);
                    }
                }
                continue;
            }
            canonicalIndex.put(canonKey, out.size());
            out.add(finalized);
            defById.putIfAbsent(canonKey, finalized);
            for (String alias : rq.aliases()) {
                defById.putIfAbsent(alias.toLowerCase(Locale.ROOT), finalized);
            }
            if (!rq.hasExplicitId() && !rq.nbtKey().isEmpty()) {
                defByNbtKey.putIfAbsent(rq.nbtKey(), finalized);
            }
        }
    }

    private record RawBqQuest(QuestSummary summary, List<String> aliases, String nbtKey, boolean hasExplicitId) {}

    private static RawBqQuest buildRawBqQuest(
            String keyOrStem,
            String fallbackChapter,
            JsonObject qObj,
            Map<String, String> bqLang,
            Map<String, String> questAliasToChapter
    ) {
        String title = "";
        String desc = "";
        JsonObject props = getObjectByPrefix(qObj, "properties");
        if (props != null) {
            JsonObject bq = getObjectByPrefix(props, "betterquesting");
            if (bq != null) {
                title = resolveBqLangText(getStringByPrefix(bq, "name"), bqLang);
                desc = resolveBqLangText(getStringByPrefix(bq, "desc"), bqLang);
            }
        }

        Set<String> items = new LinkedHashSet<>();
        collectBqItemIds(getElementByPrefix(qObj, "tasks"), items);
        collectBqItemIds(getElementByPrefix(qObj, "rewards"), items);

        if (title.isBlank() && desc.isBlank() && items.isEmpty()) {
            return null;
        }

        List<String> aliases = extractBqIdAliases(qObj, "questID");
        List<String> intAliases = extractBqIdAliases(qObj, "integerID");
        for (String a : intAliases) {
            if (!aliases.contains(a)) aliases.add(a);
        }
        boolean hasExplicitId = !aliases.isEmpty();

        String trimmedKey = keyOrStem == null ? "" : keyOrStem.trim();
        Matcher nbtMatcher = NBT_ENTRY_KEY.matcher(trimmedKey);
        String nbtKey = nbtMatcher.matches() ? trimmedKey : "";
        if (!nbtMatcher.matches()) {
            for (String fa : extractIdAliasesFromFilename(trimmedKey)) {
                if (!aliases.contains(fa)) aliases.add(fa);
            }
        }

        String canonicalId;
        if (!aliases.isEmpty()) {
            canonicalId = aliases.get(0);
        } else if (nbtMatcher.matches()) {
            canonicalId = SYNTHETIC_DEF_PREFIX + nbtMatcher.group(1);
        } else {
            canonicalId = trimmedKey.isEmpty() ? SYNTHETIC_DEF_PREFIX + "0" : trimmedKey;
        }

        String chapter = fallbackChapter;
        for (String alias : aliases) {
            String mapped = questAliasToChapter.get(alias.toLowerCase(Locale.ROOT));
            if (mapped != null && !mapped.isBlank()) {
                chapter = mapped;
                break;
            }
        }

        QuestSummary qs = new QuestSummary("Better Questing", chapter, canonicalId, title, desc, new ArrayList<>(items));
        return new RawBqQuest(qs, aliases, nbtKey, hasExplicitId);
    }

    private static void parseBqQuestLinesMap(
            JsonObject linesMap,
            Map<String, String> bqLang,
            Map<String, String> questAliasToChapter,
            Set<String> chapters
    ) {
        for (Map.Entry<String, JsonElement> entry : linesMap.entrySet()) {
            if (!entry.getValue().isJsonObject()) continue;
            parseBqSingleQuestLine(entry.getKey(), entry.getValue().getAsJsonObject(), bqLang, questAliasToChapter, chapters);
        }
    }

    private static String parseBqSingleQuestLine(
            String keyOrStem,
            JsonObject lineObj,
            Map<String, String> bqLang,
            Map<String, String> questAliasToChapter,
            Set<String> chapters
    ) {
        String chapterName = "";
        JsonObject props = getObjectByPrefix(lineObj, "properties");
        if (props != null) {
            JsonObject bq = getObjectByPrefix(props, "betterquesting");
            if (bq != null) {
                chapterName = resolveBqLangText(getStringByPrefix(bq, "name"), bqLang);
            }
        }
        if (chapterName.isBlank() && keyOrStem != null && !NBT_ENTRY_KEY.matcher(keyOrStem.trim()).matches()
                && !keyOrStem.equalsIgnoreCase("QuestLine")) {
            chapterName = stripBqIdSuffix(keyOrStem.trim());
        }
        if (chapterName.isBlank()) return "";
        chapters.add(chapterName);

        JsonObject questsObj = getObjectByPrefix(lineObj, "quests");
        if (questsObj == null) return chapterName;
        for (Map.Entry<String, JsonElement> qe : questsObj.entrySet()) {
            if (!qe.getValue().isJsonObject()) continue;
            JsonObject qRef = qe.getValue().getAsJsonObject();
            for (String alias : collectBqRefAliases(qRef)) {
                questAliasToChapter.putIfAbsent(alias.toLowerCase(Locale.ROOT), chapterName);
            }
        }
        return chapterName;
    }

    private static List<String> collectBqRefAliases(JsonObject qRef) {
        List<String> refAliases = new ArrayList<>();
        refAliases.addAll(extractBqIdAliases(qRef, "questID"));
        for (String a : extractBqIdAliases(qRef, "id")) {
            if (!refAliases.contains(a)) refAliases.add(a);
        }
        for (String a : extractBqIdAliases(qRef, "integerID")) {
            if (!refAliases.contains(a)) refAliases.add(a);
        }
        return refAliases;
    }

    private static String cleanBqFolderChapter(Path file) {
        Path parent = file.getParent();
        if (parent == null || parent.getFileName() == null) return "Better Questing";
        String dirName = parent.getFileName().toString();
        String lower = dirName.toLowerCase(Locale.ROOT);
        if (lower.equals("quests") || lower.equals("defaultquests") || lower.equals("betterquesting")) {
            return "Better Questing";
        }
        String cleaned = stripBqIdSuffix(dirName);
        return cleaned.isBlank() ? "Better Questing" : cleaned;
    }

    private static final Pattern TRAILING_BASE64_UUID_SUFFIX = Pattern.compile("^(.*)-([A-Za-z0-9+/_-]{22}(?:==)?)$");

    private static String stripBqIdSuffix(String name) {
        if (name == null) return "";
        String s = name.replaceFirst("(?i)\\.json$", "").trim();
        // Full dashed UUID suffix (e.g., Name-12345678-1234-1234-1234-123456789abc)
        if (s.length() > 37 && HEX_UUID_DASHED.matcher(s.substring(s.length() - 36)).matches()
                && s.charAt(s.length() - 37) == '-') {
            return s.substring(0, s.length() - 37).trim();
        }
        // Base64 / Base64URL UUID suffix (payload itself may contain '-')
        Matcher b64m = TRAILING_BASE64_UUID_SUFFIX.matcher(s);
        if (b64m.matches() && decodeBase64Uuid(b64m.group(2)).isPresent()) {
            return b64m.group(1).trim();
        }
        int dash = s.lastIndexOf('-');
        if (dash > 0) {
            String tail = s.substring(dash + 1);
            if (isUuidLike(tail) || tail.matches("^\\d+$") || decodeBase64Uuid(tail).isPresent()) {
                return s.substring(0, dash).trim();
            }
        }
        return s;
    }

    private static Map<String, String> loadBetterQuestingLang(Path gameDir, List<Path> bqRoots, Map<Path, Path> rootToSandbox) {
        Map<String, String> lang = new LinkedHashMap<>();
        List<Path> langFiles = new ArrayList<>();
        Set<Path> seen = new LinkedHashSet<>();

        for (Path bqRoot : bqRoots) {
            Path sandbox = rootToSandbox.get(bqRoot);
            collectBqLangFiles(bqRoot, sandbox, 6, langFiles, seen);
        }
        if (gameDir != null) {
            Path normGame = gameDir.toAbsolutePath().normalize();
            Path resDir = normGame.resolve("resources");
            if (Files.isDirectory(resDir) && !Files.isSymbolicLink(resDir)) {
                collectBqLangFiles(resDir, normGame, 6, langFiles, seen);
            }
        }

        langFiles.sort(Comparator.comparingInt((Path p) ->
                p.getFileName().toString().equalsIgnoreCase("en_us.lang") ? 0
                        : (p.getFileName().toString().equalsIgnoreCase("en_us.json") ? 1 : 2))
                .thenComparing(Path::toString));

        for (Path f : langFiles) {
            String name = f.getFileName().toString().toLowerCase(Locale.ROOT);
            try {
                String content = Files.readString(f, StandardCharsets.UTF_8);
                if (name.endsWith(".lang")) {
                    for (String line : content.split("\\r?\\n")) {
                        String trimmed = line.trim();
                        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) continue;
                        int eq = trimmed.indexOf('=');
                        if (eq <= 0) continue;
                        String k = trimmed.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                        String v = cleanQuestText(trimmed.substring(eq + 1));
                        if (!k.isEmpty() && !v.isEmpty()) {
                            lang.putIfAbsent(k, v);
                        }
                    }
                } else if (name.endsWith(".json")) {
                    JsonElement el = JsonParser.parseString(content);
                    if (el.isJsonObject()) {
                        for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                            if (e.getValue().isJsonPrimitive()) {
                                String k = e.getKey().trim().toLowerCase(Locale.ROOT);
                                String v = cleanQuestText(e.getValue().getAsString());
                                if (!k.isEmpty() && !v.isEmpty()) {
                                    lang.putIfAbsent(k, v);
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return lang;
    }

    private static void collectBqLangFiles(Path root, Path sandbox, int maxDepth, List<Path> out, Set<Path> seen) {
        try (Stream<Path> walk = Files.walk(root, maxDepth)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(sandbox))
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        String pathNorm = p.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT).replace('\\', '/');
                        if (n.equals("en_us.lang") || n.startsWith("en_") && n.endsWith(".lang")) {
                            return true;
                        }
                        return (n.equals("en_us.json") || (n.startsWith("en_") && n.endsWith(".json")))
                                && pathNorm.contains("/lang/");
                    })
                    .forEach(p -> {
                        Path norm = p.toAbsolutePath().normalize();
                        if (seen.add(norm)) out.add(norm);
                    });
        } catch (IOException ignored) {
        }
    }

    private static String resolveBqLangText(String raw, Map<String, String> bqLang) {
        if (raw == null || raw.isBlank()) return "";
        String trimmed = raw.trim();
        String hit = bqLang.get(trimmed.toLowerCase(Locale.ROOT));
        if (hit != null && !hit.isBlank()) return hit;
        if (trimmed.length() >= 3 && trimmed.startsWith("{") && trimmed.endsWith("}")) {
            String inner = trimmed.substring(1, trimmed.length() - 1).trim().toLowerCase(Locale.ROOT);
            hit = bqLang.get(inner);
            if (hit != null && !hit.isBlank()) return hit;
        }
        return cleanQuestText(trimmed);
    }

    private static List<String> extractBqIdAliases(JsonObject obj, String prefix) {
        List<String> aliases = new ArrayList<>();
        if (obj == null) return aliases;

        // 1. BQU / GTNH 128-bit UUID split across <prefix>High:4 and <prefix>Low:4
        Optional<Long> high = getLongByPrefix(obj, prefix + "High");
        Optional<Long> low = getLongByPrefix(obj, prefix + "Low");
        if (high.isPresent() && low.isPresent()) {
            UUID uuid = new UUID(high.get(), low.get());
            addUuidAliases(uuid, aliases);
        }

        // 2. Direct <prefix>:3 / <prefix>:8
        String direct = getStringByPrefix(obj, prefix);
        if (!direct.isEmpty() && !NBT_ENTRY_KEY.matcher(direct).matches()) {
            addStringIdAliases(direct, aliases);
        }
        return aliases;
    }

    private static List<String> extractIdAliasesFromFilename(String stem) {
        List<String> aliases = new ArrayList<>();
        if (stem == null || stem.isBlank()) return aliases;
        String s = stem.replaceFirst("(?i)\\.json$", "").trim();
        if (NBT_ENTRY_KEY.matcher(s).matches()) return aliases;

        // Full stem UUID, Base64 UUID, or numeric ID
        if (isUuidLike(s) || s.matches("^\\d+$") || decodeBase64Uuid(s).isPresent()) {
            addStringIdAliases(s, aliases);
            return aliases;
        }
        // Trailing dashed UUID: Name-12345678-1234-1234-1234-123456789abc
        if (s.length() > 37 && s.charAt(s.length() - 37) == '-') {
            String maybeUuid = s.substring(s.length() - 36);
            if (HEX_UUID_DASHED.matcher(maybeUuid).matches()) {
                addStringIdAliases(maybeUuid, aliases);
                return aliases;
            }
        }
        // Trailing Base64 / Base64URL UUID (handles '-' inside the 22-char Base64URL payload!)
        Matcher b64m = TRAILING_BASE64_UUID_SUFFIX.matcher(s);
        if (b64m.matches() && decodeBase64Uuid(b64m.group(2)).isPresent()) {
            addStringIdAliases(b64m.group(2), aliases);
            return aliases;
        }
        // Trailing -<base64 / undashed-uuid / digits>
        int dash = s.lastIndexOf('-');
        if (dash >= 0 && dash + 1 < s.length()) {
            String tail = s.substring(dash + 1);
            if (isUuidLike(tail) || tail.matches("^\\d+$") || decodeBase64Uuid(tail).isPresent()) {
                addStringIdAliases(tail, aliases);
            }
        }
        return aliases;
    }

    private static void addStringIdAliases(String raw, List<String> aliases) {
        String s = raw.trim();
        if (s.isEmpty()) return;
        Optional<UUID> parsed = parseUuidString(s);
        if (parsed.isPresent()) {
            addUuidAliases(parsed.get(), aliases);
        } else {
            addUnique(aliases, s);
            decodeBase64Uuid(s).ifPresent(u -> addUuidAliases(u, aliases));
        }
    }

    private static void addUuidAliases(UUID uuid, List<String> aliases) {
        String dashed = uuid.toString().toLowerCase(Locale.ROOT);
        addUnique(aliases, dashed);
        addUnique(aliases, dashed.replace("-", ""));
        if (uuid.getMostSignificantBits() == 0L
                && uuid.getLeastSignificantBits() >= 0L
                && uuid.getLeastSignificantBits() <= Integer.MAX_VALUE) {
            addUnique(aliases, String.valueOf(uuid.getLeastSignificantBits()));
        }

        ByteBuffer bb = ByteBuffer.allocate(16);
        bb.putLong(uuid.getMostSignificantBits());
        bb.putLong(uuid.getLeastSignificantBits());
        byte[] bytes = bb.array();
        addUnique(aliases, Base64.getUrlEncoder().encodeToString(bytes));
        addUnique(aliases, Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
        addUnique(aliases, Base64.getEncoder().encodeToString(bytes));
        addUnique(aliases, Base64.getEncoder().withoutPadding().encodeToString(bytes));
    }

    private static void addUnique(List<String> list, String value) {
        if (value == null || value.isEmpty()) return;
        for (String existing : list) {
            if (existing.equalsIgnoreCase(value)) return;
        }
        list.add(value);
    }

    private static Optional<UUID> parseUuidString(String raw) {
        String s = raw.trim();
        if (HEX_UUID_DASHED.matcher(s).matches()) {
            try {
                return Optional.of(UUID.fromString(s));
            } catch (IllegalArgumentException ignored) {
            }
        } else if (HEX_UUID_32.matcher(s).matches()) {
            String dashed = s.substring(0, 8) + "-" + s.substring(8, 12) + "-" + s.substring(12, 16)
                    + "-" + s.substring(16, 20) + "-" + s.substring(20);
            try {
                return Optional.of(UUID.fromString(dashed));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return Optional.empty();
    }

    private static Optional<UUID> decodeBase64Uuid(String raw) {
        if (raw == null) return Optional.empty();
        String s = raw.trim();
        if (!BASE64_UUID_CHARS.matcher(s).matches()) return Optional.empty();
        // Avoid misinterpreting plain 22-24-char words with no padding/digits/symbols unless exact 16 bytes
        byte[] decoded = null;
        try {
            decoded = Base64.getUrlDecoder().decode(s);
        } catch (IllegalArgumentException ignored) {
            try {
                decoded = Base64.getDecoder().decode(s);
            } catch (IllegalArgumentException ignored2) {
                return Optional.empty();
            }
        }
        if (decoded == null || decoded.length != 16) return Optional.empty();
        ByteBuffer bb = ByteBuffer.wrap(decoded);
        return Optional.of(new UUID(bb.getLong(), bb.getLong()));
    }

    private static Optional<Long> getLongByPrefix(JsonObject obj, String prefix) {
        if (obj == null) return Optional.empty();
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            if ((e.getKey().equals(prefix) || e.getKey().startsWith(prefix + ":")) && e.getValue().isJsonPrimitive()) {
                try {
                    String raw = e.getValue().getAsString().trim();
                    if (raw.endsWith("L") || raw.endsWith("l")) {
                        raw = raw.substring(0, raw.length() - 1).trim();
                    }
                    if (raw.isEmpty()) return Optional.empty();
                    return Optional.of(Long.parseLong(raw));
                } catch (NumberFormatException ignored) {
                    return Optional.empty();
                }
            }
        }
        return Optional.empty();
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
