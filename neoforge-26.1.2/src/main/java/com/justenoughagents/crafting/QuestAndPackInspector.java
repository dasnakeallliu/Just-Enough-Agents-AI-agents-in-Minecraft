package com.justenoughagents.crafting;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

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
 * 2. FTB Quests chapters (`config/ftbquests/quests/chapters/**.snbt`) and lang files (`config/ftbquests/quests/lang/**.snbt`)
 * 3. Better Questing / BQU quest databases (`DefaultQuests.json`, `QuestDatabase.json`, split `DefaultQuests/**`,
 *    `QuestLines/**`, and `.lang`/`.json` localization files)
 *
 * Zero hard mod dependencies — degrades cleanly when a quest mod is not installed.
 */
public final class QuestAndPackInspector {
    private static final Pattern SNBT_QUOTED = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_UUID_FIELD = Pattern.compile("(?m)^\\s*uuid\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_NAME_FIELD = Pattern.compile("(?m)^\\s*name\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_PLAYER_NAME_FIELD = Pattern.compile("(?m)^\\s*player_name\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_ENTRY_KEY = Pattern.compile("(?m)^\\s*(?:\"([^\"]+)\"|([A-Za-z0-9_.-]+))\\s*:\\s*([^\\r\\n]+)");
    private static final Pattern SNBT_TEAM_ID = Pattern.compile("(?m)^\\s*(?:id|team_id)\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern FORMAT_CODES = Pattern.compile("[§&][0-9a-fk-orA-FK-OR]");
    private static final Pattern NBT_LIST_ENTRY_KEY = Pattern.compile("^\\d+:10$");
    private static final Pattern UUID_HEX_32 = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final Pattern UUID_DASHED = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern BASE64_16 = Pattern.compile("^[A-Za-z0-9+/_-]{22}={0,2}$");
    private static final Pattern BQU_TRAILING_UUID_SUFFIX = Pattern.compile(
            "^(.+)-([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}|[0-9a-fA-F]{32}|[A-Za-z0-9+/_-]{22}={0,2})$");
    private static final Pattern LANG_REF_BRACED = Pattern.compile("^\\{([^{}]+)}$");
    private static final Pattern SNBT_ITEM = Pattern.compile("item\\s*:\\s*\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"");
    private static final Pattern SNBT_ITEM_OBJ = Pattern.compile("item\\s*:\\s*\\{[^}]*\\bid\\s*:\\s*\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"");
    private static final String UNRESOLVED_NBT_PREFIX = "unresolved-nbt:";

    public record QuestSummary(
            String source,
            String chapter,
            String id,
            String title,
            String description,
            List<String> items
    ) {
    }

    private static final class QuestIndex {
        final List<QuestSummary> allDefs = new ArrayList<>();
        final Set<String> chapters = new LinkedHashSet<>();
        final Map<String, QuestSummary> defById = new LinkedHashMap<>();
        final Map<String, String> taskToQuestId = new LinkedHashMap<>();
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
        QuestIndex index = loadQuestIndex(gameDir);

        if (index.allDefs.isEmpty()) {
            return "No FTB Quests (config/ftbquests/quests/chapters/*.snbt) or Better Questing (config/betterquesting/DefaultQuests.json) files found in this instance.";
        }

        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int maxResults = Math.max(1, Math.min(limit, 20));

        if (q.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            sb.append("Detected ").append(index.allDefs.size()).append(" quest(s) across ").append(index.chapters.size()).append(" chapter(s)/line(s):\n");
            int shown = 0;
            for (String ch : index.chapters) {
                long count = index.allDefs.stream().filter(qs -> qs.chapter().equals(ch)).count();
                sb.append(" - ").append(ch).append(" (").append(count).append(" quests)\n");
                if (++shown >= 30) {
                    sb.append("... (").append(index.chapters.size() - shown).append(" more chapters)\n");
                    break;
                }
            }
            sb.append("Tip: Call inspect_quests(query=\"<keyword or item_id>\") to read specific quest details.");
            return sb.toString();
        }

        List<QuestSummary> matches = new ArrayList<>();
        for (QuestSummary qs : index.allDefs) {
            boolean hit = qs.title().toLowerCase(Locale.ROOT).contains(q)
                    || qs.chapter().toLowerCase(Locale.ROOT).contains(q)
                    || qs.description().toLowerCase(Locale.ROOT).contains(q)
                    || qs.id().toLowerCase(Locale.ROOT).contains(q)
                    || qs.items().stream().anyMatch(it -> it.toLowerCase(Locale.ROOT).contains(q));
            if (hit) {
                matches.add(qs);
                if (matches.size() >= maxResults) break;
            }
        }

        if (matches.isEmpty()) {
            return "Searched " + index.allDefs.size() + " quest(s): no matches for '" + query + "'.";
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
     * Backward-compatible 6-arg overload without a live player name hint.
     */
    public static String inspectCompletedQuests(
            Path gameDir,
            Path worldDir,
            String playerNameOrUuid,
            String query,
            String status,
            int limit
    ) {
        return inspectCompletedQuests(gameDir, worldDir, playerNameOrUuid, query, status, limit, null);
    }

    /**
     * Inspects completed (and optionally in-progress) quests for a player from world save progress files:
     * - FTB Quests (`<world>/ftbquests/*.snbt`, `data/ftbquests/*.snbt`, `serverconfig/ftbquests/*.snbt`)
     *   with FTB Teams player->party UUID resolution (`<world>/ftbteams/**.snbt`).
     * - Better Questing / BQU (`<world>/betterquesting/QuestProgress.json` and split `QuestProgress/**.json`)
     *   with `NameCache.json`, `usercache.json`, FTB Teams player names, and live player name hint lookup.
     * Enriches quest IDs with chapter/title metadata from FTB Quests (including `lang/en_us.snbt`)
     * and Better Questing/BQU (`DefaultQuests.json`, `QuestDatabase.json`, split `DefaultQuests/**`, `QuestLines/**`, `.lang`).
     */
    public static String inspectCompletedQuests(
            Path gameDir,
            Path worldDir,
            String playerNameOrUuid,
            String query,
            String status,
            int limit,
            String livePlayerNameHint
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
        String cleanHint = sanitizePlayerNameHint(livePlayerNameHint);
        String mode = status == null || status.isBlank() ? "completed" : status.trim().toLowerCase(Locale.ROOT);
        if (!mode.equals("completed") && !mode.equals("in_progress") && !mode.equals("all")) {
            mode = "completed";
        }
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int maxResults = Math.max(1, Math.min(limit <= 0 ? 25 : limit, 60));

        // Load quest definitions for human-readable titles/chapters & taskId -> questId mapping
        QuestIndex index = loadQuestIndex(gameDir, normWorld);

        // Build player name <-> UUID lookup in strict priority order:
        // 1. Live player name hint (when requestedPlayer is a matching UUID)
        // 2. Better Questing NameCache.json (world save first, then config fallback)
        // 3. FTB Teams player/party names
        // 4. usercache.json
        Map<String, String> nameToUuid = new LinkedHashMap<>();
        Map<String, String> uuidToName = new LinkedHashMap<>();
        if (!cleanHint.isEmpty() && isUuidLike(requestedPlayer)) {
            String normReqUuid = normalizeUuidKey(requestedPlayer);
            registerPlayerMapping(normReqUuid, cleanHint, nameToUuid, uuidToName, true);
        }
        loadBqNameCache(normWorld.resolve("betterquesting").resolve("NameCache.json"), normWorld, nameToUuid, uuidToName);
        if (gameDir != null) {
            Path normGame = gameDir.toAbsolutePath().normalize();
            loadBqNameCache(normGame.resolve("config").resolve("betterquesting").resolve("NameCache.json"), normGame, nameToUuid, uuidToName);
        }
        Map<String, Set<String>> playerToTeamUuids = loadFtbTeamsMapping(normWorld, nameToUuid, uuidToName);
        if (gameDir != null) {
            Path normGame = gameDir.toAbsolutePath().normalize();
            loadUserCache(normGame.resolve("usercache.json"), normGame, nameToUuid, uuidToName);
        }
        if (normWorld.getParent() != null) {
            Path parent = normWorld.getParent().toAbsolutePath().normalize();
            loadUserCache(parent.resolve("usercache.json"), parent, nameToUuid, uuidToName);
            if (parent.getParent() != null) {
                Path grandParent = parent.getParent().toAbsolutePath().normalize();
                loadUserCache(grandParent.resolve("usercache.json"), grandParent, nameToUuid, uuidToName);
            }
        }

        // Collect completed / in-progress progress records from both FTB Quests and Better Questing
        List<PlayerQuestProgress> progressRecords = new ArrayList<>();
        collectFtbQuestProgress(normWorld, requestedPlayer, nameToUuid, uuidToName, playerToTeamUuids, index, progressRecords);
        collectBetterQuestingProgress(normWorld, requestedPlayer, nameToUuid, uuidToName, index, progressRecords);

        if (progressRecords.isEmpty()) {
            boolean hasAnyProgressDir = Files.isDirectory(normWorld.resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("data").resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("serverconfig").resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("betterquesting"));
            if (!hasAnyProgressDir) {
                return "No quest progress files found in this world (checked ftbquests/, data/ftbquests/, serverconfig/ftbquests/, betterquesting/).";
            }
            if (!requestedPlayer.isEmpty()) {
                String displayReq = resolveDisplayName(requestedPlayer, uuidToName, cleanHint);
                return "No quest progress matched player '" + displayReq + "' in this world.";
            }
            return "Quest progress folders exist, but no player completion entries were found yet.";
        }

        StringBuilder sb = new StringBuilder();
        int totalDefs = index.allDefs.size();
        for (PlayerQuestProgress rec : progressRecords) {
            sb.append("=== ").append(rec.source()).append(" Progress: ").append(rec.label()).append(" ===\n");
            sb.append("Completed: ").append(rec.completedIds().size());
            if (totalDefs > 0) {
                double pct = (rec.completedIds().size() * 100.0) / totalDefs;
                sb.append(" / ").append(totalDefs).append(String.format(Locale.ROOT, " (%.1f%%)", pct));
            }
            sb.append(" | In Progress: ").append(rec.inProgressIds().size()).append("\n");

            if (mode.equals("completed") || mode.equals("all")) {
                appendProgressSection(sb, "Completed Quests", rec.completedIds(), index.defById, q, maxResults);
            }
            if (mode.equals("in_progress") || mode.equals("all")) {
                appendProgressSection(sb, "In-Progress Quests", rec.inProgressIds(), index.defById, q, maxResults);
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    private static QuestIndex loadQuestIndex(Path gameDir) {
        return loadQuestIndex(gameDir, null);
    }

    private static QuestIndex loadQuestIndex(Path gameDir, Path worldDir) {
        QuestIndex index = new QuestIndex();
        Path normGame = gameDir != null ? gameDir.toAbsolutePath().normalize() : null;
        Path normWorld = worldDir != null ? worldDir.toAbsolutePath().normalize() : null;
        if (normGame != null) {
            parseFtbQuests(normGame, index);
        }
        parseBetterQuesting(normGame, normWorld, index);
        return index;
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
            boolean unresolvedNbt = id.startsWith(UNRESOLVED_NBT_PREFIX);
            String rawNbtKey = unresolvedNbt ? id.substring(UNRESOLVED_NBT_PREFIX.length()) : "";
            QuestSummary def = unresolvedNbt ? null : lookupQuestDef(defById, id);
            String chapter = def != null ? def.chapter() : (unresolvedNbt ? "Unresolved" : "Unknown");
            String title;
            String displayId;
            if (unresolvedNbt) {
                title = "Unresolved quest entry (NBT list key " + rawNbtKey + "; missing quest ID in progress file)";
                displayId = rawNbtKey;
            } else if (def != null && !def.title().isBlank()) {
                title = def.title();
                displayId = def.id();
            } else if (isNbtListEntryKey(id)) {
                title = "Unresolved quest entry (NBT list key " + id + "; missing quest ID in progress file)";
                displayId = id;
                chapter = "Unresolved";
            } else {
                title = id;
                displayId = id;
            }
            String itemsStr = (def != null && !def.items().isEmpty())
                    ? String.join(", ", def.items().subList(0, Math.min(3, def.items().size())))
                    : "";
            if (!q.isEmpty()) {
                boolean hit = displayId.toLowerCase(Locale.ROOT).contains(q)
                        || id.toLowerCase(Locale.ROOT).contains(q)
                        || chapter.toLowerCase(Locale.ROOT).contains(q)
                        || title.toLowerCase(Locale.ROOT).contains(q)
                        || (def != null && def.items().stream().anyMatch(it -> it.toLowerCase(Locale.ROOT).contains(q)));
                if (!hit) continue;
            }
            matchedTotal++;
            if (lines.size() < maxResults) {
                StringBuilder row = new StringBuilder();
                if (unresolvedNbt || isNbtListEntryKey(id)) {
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
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName,
            Map<String, Set<String>> playerToTeamUuids,
            QuestIndex index,
            List<PlayerQuestProgress> out
    ) {
        List<Path> dirs = List.of(
                worldDir.resolve("ftbquests"),
                worldDir.resolve("data").resolve("ftbquests"),
                worldDir.resolve("serverconfig").resolve("ftbquests")
        );
        Set<String> targetUuids = resolveTargetUuidKeys(requestedPlayer, nameToUuid);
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
                    String cachedName = uuidToName.get(normFileUuid);
                    if (fileName.isEmpty() || isUuidLike(fileName)) {
                        if (cachedName != null && !cachedName.isEmpty()) {
                            fileName = cachedName;
                        }
                    } else if (!normFileUuid.isEmpty() && isUuidLike(fileUuid)) {
                        // Prefer live hint / NameCache / FTB Teams when cachedName exists only if fileName is blank/UUID;
                        // otherwise keep the party/team name from the SNBT file itself.
                        registerPlayerMapping(normFileUuid, fileName, nameToUuid, uuidToName, false);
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
                        String rawLower = rawId.toLowerCase(Locale.ROOT);
                        String mappedQuest = index.taskToQuestId.get(rawLower);
                        if (mappedQuest != null && !index.defById.containsKey(rawLower)) {
                            continue;
                        }
                        if (index.defById.isEmpty() || index.defById.containsKey(rawLower) || mappedQuest == null) {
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
                        String qId = index.taskToQuestId.getOrDefault(tp.getKey().toLowerCase(Locale.ROOT), tp.getKey());
                        if (!completed.contains(qId)) inProgress.add(qId);
                    }

                    if (!requestedPlayer.isEmpty() || !completed.isEmpty() || !inProgress.isEmpty()) {
                        String label = formatPlayerLabel(fileName, fileUuid);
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
                        String teamName = extractFtbTeamDisplayName(text);
                        if (!teamName.isEmpty() && !teamId.isEmpty()) {
                            registerPlayerMapping(teamId, teamName, nameToUuid, uuidToName, false);
                        }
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

    private static String extractFtbTeamDisplayName(String text) {
        String name = matchFirst(SNBT_PLAYER_NAME_FIELD, text).orElse("");
        if (!name.isEmpty() && !isUuidLike(name)) return name;
        name = matchFirst(SNBT_NAME_FIELD, text).orElse("");
        if (!name.isEmpty() && !isUuidLike(name)) return name;
        for (String section : List.of("properties", "extra")) {
            Map<String, String> entries = extractSectionEntries(text, section);
            for (String key : List.of("ftbteams:display_name", "display_name", "name")) {
                String raw = entries.get(key);
                if (raw != null) {
                    String cleaned = stripQuotesAndFormatting(raw);
                    if (!cleaned.isEmpty() && !isUuidLike(cleaned)) {
                        return cleaned;
                    }
                }
            }
        }
        return "";
    }

    private static void collectBetterQuestingProgress(
            Path worldDir,
            String requestedPlayer,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName,
            QuestIndex index,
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
            try (Stream<Path> walk = Files.walk(splitProgress, 5)) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> p.toAbsolutePath().normalize().startsWith(worldDir))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                        .forEach(files::add);
            } catch (IOException ignored) {
            }
        }
        files.sort(Comparator.comparing(Path::toString));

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
                        parseBqQuestProgressEntry(entry.getKey(), entry.getValue().getAsJsonObject(), index.defById, completedByUuid, inProgressByUuid);
                    }
                } else if (qpEl != null && qpEl.isJsonArray()) {
                    int idx = 0;
                    for (JsonElement entry : qpEl.getAsJsonArray()) {
                        if (!entry.isJsonObject()) continue;
                        parseBqQuestProgressEntry(idx + ":10", entry.getAsJsonObject(), index.defById, completedByUuid, inProgressByUuid);
                        idx++;
                    }
                } else {
                    String stem = file.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                    if (stem.equalsIgnoreCase("QuestProgress") || stem.equalsIgnoreCase("NameCache")) {
                        continue;
                    }
                    parseBqQuestProgressEntry(stem, root, index.defById, completedByUuid, inProgressByUuid);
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
            String label = formatPlayerLabel(displayName, normUuid);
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
        String questId = resolveBqProgressQuestId(fallbackId, obj, defById);

        // Format A: completed:9 -> { "0:10": { "uuid:8": "...", "timestamp:4": ... } } or array or string UUIDs
        JsonElement completedEl = getElementByPrefix(obj, "completed");
        if (completedEl != null) {
            collectCompletedUsersFromElement(completedEl, questId, completedByUuid);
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
            for (JsonObject task : iterateChildObjects(tasksEl)) {
                JsonElement completeUsersEl = getElementByPrefix(task, "completeUsers");
                if (completeUsersEl != null) {
                    collectUserStringsFromElement(completeUsersEl, questId, inProgressByUuid);
                }
                JsonElement userProgEl = getElementByPrefix(task, "userProgress");
                if (userProgEl != null) {
                    collectCompletedUsersFromElement(userProgEl, questId, inProgressByUuid);
                }
            }
        }
    }

    private static String resolveBqProgressQuestId(String fallbackId, JsonObject obj, Map<String, QuestSummary> defById) {
        BqQuestIds ids = extractBqQuestIds(obj, fallbackId, false);
        // First, prefer any alias that actually resolves to a quest definition
        for (String alias : ids.aliases) {
            QuestSummary match = lookupQuestDef(defById, alias);
            if (match != null) {
                return match.id();
            }
        }
        if (!ids.canonicalId.isEmpty()) {
            return ids.canonicalId;
        }
        if (fallbackId != null && !fallbackId.isBlank()) {
            String trimmed = fallbackId.trim();
            if (isNbtListEntryKey(trimmed)) {
                // Never treat NBT list entry key (e.g. "2:10") as a quest ID or Chapter/Quest number
                return UNRESOLVED_NBT_PREFIX + trimmed;
            }
            return trimmed;
        }
        return UNRESOLVED_NBT_PREFIX + "unknown";
    }

    private static void collectCompletedUsersFromElement(
            JsonElement el,
            String questId,
            Map<String, Set<String>> targetByUuid
    ) {
        if (el == null || el.isJsonNull()) return;
        if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : el.getAsJsonObject().entrySet()) {
                JsonElement v = entry.getValue();
                if (v.isJsonObject()) {
                    String uuid = getStringByPrefix(v.getAsJsonObject(), "uuid");
                    String key = normalizeUuidKey(uuid);
                    if (!key.isEmpty()) {
                        targetByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
                } else if (v.isJsonPrimitive()) {
                    String key = normalizeUuidKey(v.getAsString());
                    if (isUuidLike(key)) {
                        targetByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
                }
            }
        } else if (el.isJsonArray()) {
            for (JsonElement v : el.getAsJsonArray()) {
                if (v.isJsonObject()) {
                    String uuid = getStringByPrefix(v.getAsJsonObject(), "uuid");
                    String key = normalizeUuidKey(uuid);
                    if (!key.isEmpty()) {
                        targetByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
                } else if (v.isJsonPrimitive()) {
                    String key = normalizeUuidKey(v.getAsString());
                    if (isUuidLike(key)) {
                        targetByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
                }
            }
        }
    }

    private static void collectUserStringsFromElement(
            JsonElement el,
            String questId,
            Map<String, Set<String>> targetByUuid
    ) {
        if (el == null || el.isJsonNull()) return;
        if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : el.getAsJsonObject().entrySet()) {
                if (entry.getValue().isJsonPrimitive()) {
                    String key = normalizeUuidKey(entry.getValue().getAsString());
                    if (!key.isEmpty()) {
                        targetByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
                }
            }
        } else if (el.isJsonArray()) {
            for (JsonElement child : el.getAsJsonArray()) {
                if (child.isJsonPrimitive()) {
                    String key = normalizeUuidKey(child.getAsString());
                    if (!key.isEmpty()) {
                        targetByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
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
        if (file == null || allowedRoot == null) return;
        Path normFile = file.toAbsolutePath().normalize();
        if (!normFile.startsWith(allowedRoot) || !Files.isRegularFile(normFile) || Files.isSymbolicLink(normFile)) return;
        try {
            JsonElement el = JsonParser.parseString(Files.readString(normFile, StandardCharsets.UTF_8));
            if (el.isJsonObject()) {
                JsonObject root = el.getAsJsonObject();
                JsonElement cacheEl = getElementByPrefix(root, "nameCache");
                if (cacheEl != null) {
                    parseNameCacheEntries(cacheEl, nameToUuid, uuidToName);
                } else {
                    parseNameCacheEntries(root, nameToUuid, uuidToName);
                }
            } else if (el.isJsonArray()) {
                parseNameCacheEntries(el, nameToUuid, uuidToName);
            }
        } catch (Exception ignored) {
        }
    }

    private static void parseNameCacheEntries(
            JsonElement el,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        if (el == null || el.isJsonNull()) return;
        if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : el.getAsJsonObject().entrySet()) {
                JsonElement v = entry.getValue();
                if (v.isJsonObject()) {
                    JsonObject o = v.getAsJsonObject();
                    String uuid = getStringByPrefix(o, "uuid");
                    if (uuid.isEmpty() && isUuidLike(entry.getKey())) {
                        uuid = entry.getKey();
                    }
                    String name = getStringByPrefix(o, "name");
                    registerPlayerMapping(normalizeUuidKey(uuid), name, nameToUuid, uuidToName, false);
                } else if (v.isJsonPrimitive() && isUuidLike(entry.getKey())) {
                    registerPlayerMapping(normalizeUuidKey(entry.getKey()), v.getAsString(), nameToUuid, uuidToName, false);
                }
            }
        } else if (el.isJsonArray()) {
            for (JsonElement v : el.getAsJsonArray()) {
                if (!v.isJsonObject()) continue;
                JsonObject o = v.getAsJsonObject();
                String uuid = getStringByPrefix(o, "uuid");
                String name = getStringByPrefix(o, "name");
                registerPlayerMapping(normalizeUuidKey(uuid), name, nameToUuid, uuidToName, false);
            }
        }
    }

    private static void loadUserCache(
            Path file,
            Path allowedRoot,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        if (file == null || allowedRoot == null) return;
        Path normFile = file.toAbsolutePath().normalize();
        if (!normFile.startsWith(allowedRoot) || !Files.isRegularFile(normFile) || Files.isSymbolicLink(normFile)) return;
        try {
            JsonElement el = JsonParser.parseString(Files.readString(normFile, StandardCharsets.UTF_8));
            if (!el.isJsonArray()) return;
            for (JsonElement entry : el.getAsJsonArray()) {
                if (!entry.isJsonObject()) continue;
                JsonObject o = entry.getAsJsonObject();
                String name = o.has("name") && o.get("name").isJsonPrimitive() ? o.get("name").getAsString().trim() : "";
                String uuid = o.has("uuid") && o.get("uuid").isJsonPrimitive() ? normalizeUuidKey(o.get("uuid").getAsString()) : "";
                registerPlayerMapping(uuid, name, nameToUuid, uuidToName, false);
            }
        } catch (Exception ignored) {
        }
    }

    private static void registerPlayerMapping(
            String normUuid,
            String rawName,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName,
            boolean overwrite
    ) {
        if (normUuid == null || normUuid.isEmpty()) return;
        String name = rawName == null ? "" : rawName.trim();
        if (name.isEmpty() || isUuidLike(name)) return;
        if (overwrite) {
            uuidToName.put(normUuid, name);
            nameToUuid.put(name.toLowerCase(Locale.ROOT), normUuid);
        } else {
            uuidToName.putIfAbsent(normUuid, name);
            nameToUuid.putIfAbsent(name.toLowerCase(Locale.ROOT), normUuid);
        }
    }

    private static String sanitizePlayerNameHint(String hint) {
        if (hint == null) return "";
        String trimmed = hint.trim();
        if (trimmed.isEmpty() || isUuidLike(trimmed)) return "";
        if (trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\")) return "";
        return trimmed;
    }

    private static String resolveDisplayName(String requestedPlayer, Map<String, String> uuidToName, String hint) {
        if (isUuidLike(requestedPlayer)) {
            String norm = normalizeUuidKey(requestedPlayer);
            String cached = uuidToName.get(norm);
            if (cached != null && !cached.isEmpty()) return cached;
            if (hint != null && !hint.isEmpty()) return hint;
        }
        return requestedPlayer;
    }

    private static String formatPlayerLabel(String displayName, String uuidOrId) {
        String cleanName = displayName == null ? "" : displayName.trim();
        String cleanId = uuidOrId == null ? "" : uuidOrId.trim();
        if (!cleanName.isEmpty() && !isUuidLike(cleanName)) {
            return cleanId.isEmpty() ? cleanName : (cleanName + " [" + cleanId + "]");
        }
        return cleanId;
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

    private static boolean isUuidLike(String raw) {
        if (raw == null) return false;
        String t = raw.trim();
        return UUID_DASHED.matcher(t).matches() || UUID_HEX_32.matcher(t).matches();
    }

    private static boolean isNbtListEntryKey(String raw) {
        return raw != null && NBT_LIST_ENTRY_KEY.matcher(raw.trim()).matches();
    }

    private static QuestSummary lookupQuestDef(Map<String, QuestSummary> defById, String rawId) {
        if (rawId == null || rawId.isBlank() || defById == null || defById.isEmpty()) return null;
        for (String alias : expandIdAliases(rawId)) {
            QuestSummary hit = defById.get(alias);
            if (hit != null) return hit;
        }
        return null;
    }

    private static Set<String> expandIdAliases(String raw) {
        Set<String> aliases = new LinkedHashSet<>();
        if (raw == null) return aliases;
        String t = raw.trim();
        if (t.isEmpty() || isNbtListEntryKey(t)) return aliases;
        String lower = t.toLowerCase(Locale.ROOT);
        aliases.add(lower);

        UUID decoded = tryDecodeUuid(t);
        if (decoded != null) {
            addUuidAliases(decoded, aliases);
        }
        return aliases;
    }

    private static UUID tryDecodeUuid(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        if (UUID_DASHED.matcher(t).matches()) {
            try {
                return UUID.fromString(t);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        if (UUID_HEX_32.matcher(t).matches()) {
            try {
                String dashed = t.substring(0, 8) + "-" + t.substring(8, 12) + "-"
                        + t.substring(12, 16) + "-" + t.substring(16, 20) + "-" + t.substring(20, 32);
                return UUID.fromString(dashed);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        if (BASE64_16.matcher(t).matches()) {
            try {
                String padded = t.length() == 22 ? t + "==" : t;
                byte[] bytes = (padded.indexOf('-') >= 0 || padded.indexOf('_') >= 0)
                        ? Base64.getUrlDecoder().decode(padded)
                        : Base64.getDecoder().decode(padded);
                if (bytes.length == 16) {
                    ByteBuffer buf = ByteBuffer.wrap(bytes);
                    return new UUID(buf.getLong(), buf.getLong());
                }
            } catch (IllegalArgumentException ignored) {
                // Not valid base64 UUID
            }
        }
        return null;
    }

    private static void addUuidAliases(UUID uuid, Set<String> aliases) {
        String dashed = uuid.toString().toLowerCase(Locale.ROOT);
        String undashed = dashed.replace("-", "");
        aliases.add(dashed);
        aliases.add(undashed);
        byte[] bytes = ByteBuffer.allocate(16)
                .putLong(uuid.getMostSignificantBits())
                .putLong(uuid.getLeastSignificantBits())
                .array();
        aliases.add(Base64.getUrlEncoder().encodeToString(bytes).toLowerCase(Locale.ROOT));
        aliases.add(Base64.getEncoder().encodeToString(bytes).toLowerCase(Locale.ROOT));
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
        int braceEnd = findMatchingDelimiter(text, braceStart, '{', '}');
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
                if (c == '{' || c == '[') {
                    if (depth == 0) {
                        parseSnbtLineEntry(lineBuf.toString(), result);
                        lineBuf.setLength(0);
                    }
                    depth++;
                    continue;
                } else if (c == '}' || c == ']') {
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

    private static int findMatchingDelimiter(String text, int openIdx, char openChar, char closeChar) {
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        for (int i = openIdx; i < text.length(); i++) {
            char c = text.charAt(i);
            if (esc) { esc = false; continue; }
            if (c == '\\' && inStr) { esc = true; continue; }
            if (c == '"') { inStr = !inStr; continue; }
            if (inStr) continue;
            if (c == openChar) depth++;
            else if (c == closeChar) {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    // ---- FTB Quests SNBT Parser (including 2100+ lang/en_us.snbt) ----
    private static void parseFtbQuests(Path normGameDir, QuestIndex index) {
        Path ftbRoot = normGameDir.resolve("config").resolve("ftbquests").resolve("quests");
        Path chaptersDir = ftbRoot.resolve("chapters");
        if (!Files.isDirectory(chaptersDir) || Files.isSymbolicLink(chaptersDir)) return;

        Map<String, String> ftbLang = loadFtbQuestsLang(normGameDir, ftbRoot.resolve("lang"));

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
                Map<String, String> topFields = extractTopLevelSnbtMap(text);
                String chapterId = unquoteSnbt(topFields.getOrDefault("id", ""));
                String rawChapterTitle = unquoteSnbt(topFields.getOrDefault("title", ""));
                String chapterTitle = resolveFtbLangValue(rawChapterTitle, ftbLang);
                if (chapterTitle.isBlank() && !chapterId.isBlank()) {
                    chapterTitle = ftbLang.getOrDefault("chapter." + chapterId.toLowerCase(Locale.ROOT) + ".title", "");
                }
                if (chapterTitle.isBlank()) {
                    chapterTitle = fallbackChapter;
                }
                chapterTitle = cleanFormatting(chapterTitle);
                index.chapters.add(chapterTitle);

                String questsArrayBody = extractTopLevelSnbtArrayBody(text, "quests");
                if (questsArrayBody == null) continue;

                List<String> questBlocks = extractTopLevelBraceBlocks(questsArrayBody, 0);
                for (String qb : questBlocks) {
                    Map<String, String> qFields = extractTopLevelSnbtMap(qb);
                    String qId = unquoteSnbt(qFields.getOrDefault("id", ""));
                    if (qId.isBlank()) qId = "quest";
                    String qIdLower = qId.toLowerCase(Locale.ROOT);

                    String rawTitle = unquoteSnbt(qFields.getOrDefault("title", ""));
                    String qTitle = resolveFtbLangValue(rawTitle, ftbLang);
                    if (qTitle.isBlank()) {
                        qTitle = ftbLang.getOrDefault("quest." + qIdLower + ".title", "");
                    }

                    String rawSub = unquoteSnbt(qFields.getOrDefault("subtitle", ""));
                    String qSub = resolveFtbLangValue(rawSub, ftbLang);
                    if (qSub.isBlank()) {
                        qSub = ftbLang.getOrDefault("quest." + qIdLower + ".quest_subtitle", "");
                    }

                    String qDesc = resolveSnbtStringArrayWithLang(extractTopLevelSnbtArrayBody(qb, "description"), ftbLang);
                    if (qDesc.isBlank()) {
                        qDesc = ftbLang.getOrDefault("quest." + qIdLower + ".quest_desc", "");
                    }
                    if (qDesc.isBlank()) {
                        qDesc = ftbLang.getOrDefault("quest." + qIdLower + ".description", "");
                    }
                    qTitle = cleanFormatting(qTitle);
                    qSub = cleanFormatting(qSub);
                    qDesc = cleanFormatting(qDesc);
                    if (!qSub.isBlank()) {
                        qDesc = qDesc.isBlank() ? qSub : qSub + " — " + qDesc;
                    }

                    Set<String> items = new LinkedHashSet<>();
                    String firstTaskLangTitle = "";
                    String tasksBody = extractTopLevelSnbtArrayBody(qb, "tasks");
                    if (tasksBody != null) {
                        for (String tb : extractTopLevelBraceBlocks(tasksBody, 0)) {
                            Matcher im = SNBT_ITEM.matcher(tb);
                            while (im.find()) {
                                items.add(im.group(1));
                            }
                            Matcher imo = SNBT_ITEM_OBJ.matcher(tb);
                            while (imo.find()) {
                                items.add(imo.group(1));
                            }
                            Map<String, String> tFields = extractTopLevelSnbtMap(tb);
                            String tid = unquoteSnbt(tFields.getOrDefault("id", ""));
                            if (!tid.isBlank()) {
                                String tidLower = tid.toLowerCase(Locale.ROOT);
                                index.taskToQuestId.put(tidLower, qId);
                                if (firstTaskLangTitle.isEmpty()) {
                                    firstTaskLangTitle = ftbLang.getOrDefault("task." + tidLower + ".title", "");
                                }
                            }
                        }
                    }
                    String rewardsBody = extractTopLevelSnbtArrayBody(qb, "rewards");
                    if (rewardsBody != null) {
                        Matcher im = SNBT_ITEM.matcher(rewardsBody);
                        while (im.find()) {
                            items.add(im.group(1));
                        }
                        Matcher imo = SNBT_ITEM_OBJ.matcher(rewardsBody);
                        while (imo.find()) {
                            items.add(imo.group(1));
                        }
                    }
                    if (qTitle.isBlank() && !firstTaskLangTitle.isBlank()) {
                        qTitle = cleanFormatting(firstTaskLangTitle);
                    }
                    if (qTitle.isBlank() && !items.isEmpty()) {
                        qTitle = items.iterator().next();
                    }

                    QuestSummary qs = new QuestSummary("FTB Quests", chapterTitle, qId, qTitle, qDesc, new ArrayList<>(items));
                    index.allDefs.add(qs);
                    index.defById.putIfAbsent(qIdLower, qs);
                }
            } catch (IOException ignored) {
            }
        }
    }

    private static Map<String, String> loadFtbQuestsLang(Path normGameDir, Path langDir) {
        Map<String, String> lang = new LinkedHashMap<>();
        if (!Files.isDirectory(langDir) || Files.isSymbolicLink(langDir)) return lang;
        List<Path> langFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(langDir, 4)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(normGameDir))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
                    .forEach(langFiles::add);
        } catch (IOException ignored) {
            return lang;
        }
        // Load non-en_us first as fallback, then en_us last so English always wins
        langFiles.sort(Comparator
                .comparing((Path p) -> isEnglishLangPath(p) ? 1 : 0)
                .thenComparing(Path::toString));

        for (Path lf : langFiles) {
            boolean english = isEnglishLangPath(lf);
            try {
                String text = Files.readString(lf, StandardCharsets.UTF_8);
                parseSnbtLangObject(text, lang, english);
            } catch (IOException ignored) {
            }
        }
        return lang;
    }

    private static boolean isEnglishLangPath(Path p) {
        String s = p.toString().toLowerCase(Locale.ROOT).replace('\\', '/');
        return s.endsWith("/en_us.snbt") || s.contains("/en_us/")
                || s.endsWith("/en_us.lang") || s.endsWith("/en_us.json");
    }

    private static void parseSnbtLangObject(String text, Map<String, String> lang, boolean overwrite) {
        int open = text.indexOf('{');
        if (open < 0) return;
        int close = findMatchingDelimiter(text, open, '{', '}');
        if (close <= open) return;
        String body = text.substring(open + 1, close);

        Map<String, String> entries = extractTopLevelSnbtMap("{" + body + "}");
        for (Map.Entry<String, String> e : entries.entrySet()) {
            String key = e.getKey().trim().toLowerCase(Locale.ROOT);
            String rawVal = e.getValue().trim();
            if (key.isEmpty() || rawVal.isEmpty()) continue;
            String val;
            if (rawVal.startsWith("[")) {
                int endArr = findMatchingDelimiter(rawVal, 0, '[', ']');
                String inner = endArr > 0 ? rawVal.substring(1, endArr) : rawVal.substring(1);
                val = joinQuotedSnbtStrings(inner);
            } else {
                val = unquoteSnbt(rawVal);
            }
            val = cleanFormatting(val);
            if (val.isEmpty()) continue;
            if (overwrite) {
                lang.put(key, val);
            } else {
                lang.putIfAbsent(key, val);
            }
        }
    }

    private static String resolveFtbLangValue(String raw, Map<String, String> lang) {
        if (raw == null || raw.isBlank()) return "";
        String t = raw.trim();
        Matcher m = LANG_REF_BRACED.matcher(t);
        if (m.matches()) {
            String key = m.group(1).trim().toLowerCase(Locale.ROOT);
            String resolved = lang.get(key);
            if (resolved != null && !resolved.isBlank()) return resolved;
            return t;
        }
        String direct = lang.get(t.toLowerCase(Locale.ROOT));
        return (direct != null && !direct.isBlank()) ? direct : t;
    }

    private static String resolveSnbtStringArrayWithLang(String arrayBody, Map<String, String> lang) {
        if (arrayBody == null || arrayBody.isBlank()) return "";
        List<String> parts = new ArrayList<>();
        Matcher m = SNBT_QUOTED.matcher(arrayBody);
        while (m.find()) {
            String s = unescapeSnbtString(m.group(1));
            s = resolveFtbLangValue(s, lang);
            s = cleanFormatting(s);
            if (!s.isEmpty()) parts.add(s);
        }
        return String.join(" ", parts);
    }

    private static String joinQuotedSnbtStrings(String slice) {
        List<String> parts = new ArrayList<>();
        Matcher m = SNBT_QUOTED.matcher(slice);
        while (m.find()) {
            String s = cleanFormatting(unescapeSnbtString(m.group(1)));
            if (!s.isEmpty()) parts.add(s);
        }
        return String.join(" ", parts);
    }

    private static Map<String, String> extractTopLevelSnbtMap(String block) {
        Map<String, String> map = new LinkedHashMap<>();
        int open = block.indexOf('{');
        if (open < 0) return map;
        int close = findMatchingDelimiter(block, open, '{', '}');
        if (close <= open) return map;

        int i = open + 1;
        while (i < close) {
            // Skip whitespace, commas, comments
            while (i < close) {
                char c = block.charAt(i);
                if (Character.isWhitespace(c) || c == ',') {
                    i++;
                } else if (c == '/' && i + 1 < close && block.charAt(i + 1) == '/') {
                    while (i < close && block.charAt(i) != '\n') i++;
                } else if (c == '#') {
                    while (i < close && block.charAt(i) != '\n') i++;
                } else {
                    break;
                }
            }
            if (i >= close) break;

            // Parse key (quoted or bare)
            String key;
            if (block.charAt(i) == '"') {
                int endQ = findClosingQuote(block, i);
                if (endQ < 0 || endQ >= close) break;
                key = unescapeSnbtString(block.substring(i + 1, endQ));
                i = endQ + 1;
            } else {
                int start = i;
                while (i < close && block.charAt(i) != ':' && !Character.isWhitespace(block.charAt(i))) {
                    i++;
                }
                key = block.substring(start, i).trim();
            }
            while (i < close && Character.isWhitespace(block.charAt(i))) i++;
            if (i >= close || block.charAt(i) != ':') {
                // Skip malformed token to next newline
                while (i < close && block.charAt(i) != '\n') i++;
                continue;
            }
            i++; // consume ':'
            while (i < close && Character.isWhitespace(block.charAt(i))) i++;
            if (i >= close) break;

            // Parse value (nested object, array, quoted string, or bare scalar)
            char vStart = block.charAt(i);
            String value;
            if (vStart == '{') {
                int endObj = findMatchingDelimiter(block, i, '{', '}');
                if (endObj < 0) break;
                value = block.substring(i, endObj + 1);
                i = endObj + 1;
            } else if (vStart == '[') {
                int endArr = findMatchingDelimiter(block, i, '[', ']');
                if (endArr < 0) break;
                value = block.substring(i, endArr + 1);
                i = endArr + 1;
            } else if (vStart == '"') {
                int endQ = findClosingQuote(block, i);
                if (endQ < 0) break;
                value = block.substring(i, endQ + 1);
                i = endQ + 1;
            } else {
                int start = i;
                while (i < close && block.charAt(i) != '\n' && block.charAt(i) != '\r' && block.charAt(i) != ',') {
                    i++;
                }
                value = block.substring(start, i).trim();
            }
            if (!key.isEmpty()) {
                map.put(key, value);
            }
        }
        return map;
    }

    private static String extractTopLevelSnbtArrayBody(String block, String key) {
        Map<String, String> map = extractTopLevelSnbtMap(block);
        String raw = map.get(key);
        if (raw == null || raw.length() < 2 || raw.charAt(0) != '[') return null;
        int end = findMatchingDelimiter(raw, 0, '[', ']');
        if (end <= 0) return null;
        return raw.substring(1, end);
    }

    private static int findClosingQuote(String text, int openQuoteIdx) {
        boolean esc = false;
        for (int i = openQuoteIdx + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (esc) { esc = false; continue; }
            if (c == '\\') { esc = true; continue; }
            if (c == '"') return i;
        }
        return -1;
    }

    private static String unquoteSnbt(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            return unescapeSnbtString(t.substring(1, t.length() - 1));
        }
        return t;
    }

    private static String unescapeSnbtString(String inner) {
        if (inner == null) return "";
        return inner.replace("\\\"", "\"").replace("\\n", " ").replace("\\\\", "\\").trim();
    }

    private static String stripQuotesAndFormatting(String raw) {
        return cleanFormatting(unquoteSnbt(raw));
    }

    private static String cleanFormatting(String raw) {
        if (raw == null) return "";
        return FORMAT_CODES.matcher(raw.replace("%n%", " ").replace("\\n", " ")).replaceAll("").trim();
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
                break;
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
            return Optional.of(cleanFormatting(m.group(1)));
        }
        return Optional.empty();
    }

    // ---- Better Questing / BQU JSON Parser ----
    private record ScopedJsonFile(Path allowedRoot, Path file) {
    }

    private record ParsedJsonFile(Path allowedRoot, Path file, JsonObject root, boolean inQuestLinesDir) {
    }

    private static void parseBetterQuesting(Path normGameDir, Path normWorldDir, QuestIndex index) {
        List<ScopedJsonFile> jsonFiles = new ArrayList<>();
        Map<String, String> bqLang = new LinkedHashMap<>();
        if (normGameDir != null) {
            Path configBq = normGameDir.resolve("config").resolve("betterquesting");
            collectBetterQuestingLangInto(normGameDir, configBq, normGameDir.resolve("resources"), bqLang);
            collectBqDefinitionFiles(normGameDir, configBq, jsonFiles);
        }
        if (normWorldDir != null) {
            Path worldBq = normWorldDir.resolve("betterquesting");
            collectBetterQuestingLangInto(normWorldDir, worldBq, null, bqLang);
            collectBqDefinitionFiles(normWorldDir, worldBq, jsonFiles);
        }
        if (jsonFiles.isEmpty()) return;

        Map<String, String> questAliasToChapter = new LinkedHashMap<>();

        // First pass: load QuestLines (from QuestDatabase/DefaultQuests/QuestLines.json and split QuestLines/**)
        List<ParsedJsonFile> parsedFiles = new ArrayList<>();
        Map<Path, String> lineDirToName = new LinkedHashMap<>();
        List<ParsedJsonFile> lineEntryFiles = new ArrayList<>();
        Set<Path> seenFiles = new LinkedHashSet<>();
        for (ScopedJsonFile scoped : jsonFiles) {
            Path normFile = scoped.file.toAbsolutePath().normalize();
            if (!seenFiles.add(normFile)) continue;
            String relLower = scoped.allowedRoot.relativize(normFile).toString().toLowerCase(Locale.ROOT).replace('\\', '/');
            String fileNameLower = normFile.getFileName().toString().toLowerCase(Locale.ROOT);
            if (fileNameLower.equals("questsettings.json")
                    || fileNameLower.equals("questlinesorder.json")
                    || fileNameLower.equals("namecache.json")
                    || fileNameLower.equals("questprogress.json")
                    || relLower.contains("/questprogress/")) {
                continue;
            }
            try {
                JsonElement parsed = JsonParser.parseString(Files.readString(normFile, StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) continue;
                JsonObject root = parsed.getAsJsonObject();
                boolean inQuestLinesDir = relLower.contains("/questlines/");
                ParsedJsonFile pf = new ParsedJsonFile(scoped.allowedRoot, normFile, root, inQuestLinesDir);
                parsedFiles.add(pf);

                JsonElement qlEl = getElementByPrefix(root, "questLines");
                if (qlEl != null) {
                    for (JsonObject lineObj : iterateChildObjects(qlEl)) {
                        indexBqQuestLine(lineObj, bqLang, questAliasToChapter);
                    }
                } else if (inQuestLinesDir && (getElementByPrefix(root, "quests") != null || fileNameLower.equals("questline.json"))) {
                    String lineName = indexBqQuestLine(root, bqLang, questAliasToChapter);
                    if (!lineName.isEmpty() && normFile.getParent() != null) {
                        lineDirToName.put(normFile.getParent().toAbsolutePath().normalize(), lineName);
                    }
                } else if (inQuestLinesDir) {
                    lineEntryFiles.add(pf);
                }
            } catch (Exception ignored) {
            }
        }
        // Handle BQU split QuestLines/<LineFolder>/<QuestEntry>.json sibling files
        for (ParsedJsonFile entryPf : lineEntryFiles) {
            Path parent = entryPf.file.getParent();
            if (parent == null) continue;
            String lineName = lineDirToName.get(parent.toAbsolutePath().normalize());
            if (lineName == null || lineName.isEmpty()) continue;
            BqQuestIds qIds = extractBqIdsWithPrefixes(entryPf.root, "id", "questID", "integerID");
            for (String alias : qIds.aliases) {
                questAliasToChapter.putIfAbsent(alias, lineName);
            }
        }

        // Second pass: load quests and attach resolved QuestLine chapter names & localized titles
        for (ParsedJsonFile pf : parsedFiles) {
            JsonObject root = pf.root;
            JsonElement dbEl = getElementByPrefix(root, "questDatabase");
            if (dbEl != null) {
                if (dbEl.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> entry : dbEl.getAsJsonObject().entrySet()) {
                        if (!entry.getValue().isJsonObject()) continue;
                        parseBqQuestObject(entry.getKey(), null, entry.getValue().getAsJsonObject(), bqLang, questAliasToChapter, index);
                    }
                } else if (dbEl.isJsonArray()) {
                    int idx = 0;
                    for (JsonElement child : dbEl.getAsJsonArray()) {
                        if (!child.isJsonObject()) continue;
                        parseBqQuestObject(idx + ":10", null, child.getAsJsonObject(), bqLang, questAliasToChapter, index);
                        idx++;
                    }
                }
            } else if (!pf.inQuestLinesDir && getObjectByPrefix(root, "properties") != null) {
                String folderChapter = inferBqFolderChapter(pf.file);
                String stem = pf.file.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                parseBqQuestObject(stem, folderChapter, root, bqLang, questAliasToChapter, index);
            }
        }
    }

    private static void collectBqDefinitionFiles(Path allowedRoot, Path bqDir, List<ScopedJsonFile> out) {
        if (allowedRoot == null || bqDir == null || !Files.isDirectory(bqDir) || Files.isSymbolicLink(bqDir)) return;
        Path normBq = bqDir.toAbsolutePath().normalize();
        if (!normBq.startsWith(allowedRoot)) return;
        List<Path> found = new ArrayList<>();
        for (String topFile : List.of("DefaultQuests.json", "QuestDatabase.json", "QuestLines.json")) {
            Path p = normBq.resolve(topFile);
            if (Files.isRegularFile(p) && !Files.isSymbolicLink(p) && p.toAbsolutePath().normalize().startsWith(allowedRoot)) {
                found.add(p);
            }
        }
        Path splitDir = normBq.resolve("DefaultQuests");
        if (Files.isDirectory(splitDir) && !Files.isSymbolicLink(splitDir) && splitDir.toAbsolutePath().normalize().startsWith(allowedRoot)) {
            try (Stream<Path> walk = Files.walk(splitDir, 6)) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> p.toAbsolutePath().normalize().startsWith(allowedRoot))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                        .forEach(found::add);
            } catch (IOException ignored) {
            }
        }
        found.sort(Comparator.comparing(Path::toString));
        for (Path p : found) {
            out.add(new ScopedJsonFile(allowedRoot, p));
        }
    }

    private static String indexBqQuestLine(
            JsonObject lineObj,
            Map<String, String> bqLang,
            Map<String, String> questAliasToChapter
    ) {
        String rawLineName = "";
        JsonObject props = getObjectByPrefix(lineObj, "properties");
        if (props != null) {
            JsonObject bq = getObjectByPrefix(props, "betterquesting");
            if (bq != null) {
                rawLineName = getStringByPrefix(bq, "name");
            }
        }
        if (rawLineName.isEmpty()) {
            rawLineName = getStringByPrefix(lineObj, "name");
        }
        String lineName = resolveBqLangValue(rawLineName, bqLang);
        if (lineName.isEmpty()) {
            BqQuestIds lineIds = extractBqIdsWithPrefixes(lineObj, "lineID", "id");
            for (String alias : lineIds.aliases) {
                String fromLang = lookupBqLineLang(alias, bqLang);
                if (!fromLang.isEmpty()) {
                    lineName = fromLang;
                    break;
                }
            }
        }
        if (lineName.isEmpty()) return "";

        JsonElement questsEl = getElementByPrefix(lineObj, "quests");
        if (questsEl != null) {
            for (JsonObject qe : iterateChildObjects(questsEl)) {
                BqQuestIds qIds = extractBqIdsWithPrefixes(qe, "id", "questID", "integerID");
                for (String alias : qIds.aliases) {
                    questAliasToChapter.putIfAbsent(alias, lineName);
                }
            }
        }
        return lineName;
    }

    private static String inferBqFolderChapter(Path file) {
        Path parent = file.getParent();
        if (parent == null) return null;
        String folder = parent.getFileName().toString().trim();
        if (folder.isEmpty()
                || folder.equalsIgnoreCase("Quests")
                || folder.equalsIgnoreCase("DefaultQuests")
                || folder.equalsIgnoreCase("betterquesting")
                || folder.equalsIgnoreCase("NoQuestLine")
                || folder.equalsIgnoreCase("MultipleQuestLine")) {
            return null;
        }
        // Strip trailing "-<base64/uuid>" suffix used by BQU split folders (supports '-' inside Base64URL)
        Matcher sm = BQU_TRAILING_UUID_SUFFIX.matcher(folder);
        if (sm.matches() && tryDecodeUuid(sm.group(2)) != null) {
            folder = sm.group(1).replace('_', ' ').trim();
        }
        return folder.isEmpty() ? null : folder;
    }

    private static void parseBqQuestObject(
            String fallbackKey,
            String folderChapter,
            JsonObject qObj,
            Map<String, String> bqLang,
            Map<String, String> questAliasToChapter,
            QuestIndex index
    ) {
        BqQuestIds ids = extractBqQuestIds(qObj, fallbackKey, true);

        String rawTitle = "";
        String rawDesc = "";
        JsonObject props = getObjectByPrefix(qObj, "properties");
        if (props != null) {
            JsonObject bq = getObjectByPrefix(props, "betterquesting");
            if (bq != null) {
                rawTitle = getStringByPrefix(bq, "name");
                rawDesc = getStringByPrefix(bq, "desc");
                if (rawTitle.isEmpty()) rawTitle = getStringByPrefix(bq, "title");
                if (rawDesc.isEmpty()) rawDesc = getStringByPrefix(bq, "description");
            }
        }

        String title = resolveBqLangValue(rawTitle, bqLang);
        String desc = resolveBqLangValue(rawDesc, bqLang);
        if (title.isEmpty()) {
            for (String alias : ids.aliases) {
                String fromLang = lookupBqQuestLang(alias, "name", "title", bqLang);
                if (!fromLang.isEmpty()) {
                    title = fromLang;
                    break;
                }
            }
        }
        if (desc.isEmpty()) {
            for (String alias : ids.aliases) {
                String fromLang = lookupBqQuestLang(alias, "desc", "description", bqLang);
                if (!fromLang.isEmpty()) {
                    desc = fromLang;
                    break;
                }
            }
        }

        Set<String> items = new LinkedHashSet<>();
        collectBqItemIds(getElementByPrefix(qObj, "tasks"), items);
        collectBqItemIds(getElementByPrefix(qObj, "rewards"), items);

        if (title.isBlank() && desc.isBlank() && items.isEmpty()) return;

        String chapter = null;
        for (String alias : ids.aliases) {
            chapter = questAliasToChapter.get(alias);
            if (chapter != null && !chapter.isBlank()) break;
        }
        if (chapter == null || chapter.isBlank()) {
            chapter = (folderChapter != null && !folderChapter.isBlank()) ? folderChapter : "Better Questing";
        }

        String canonicalId = !ids.canonicalId.isEmpty() ? ids.canonicalId : (fallbackKey == null ? "quest" : fallbackKey);

        // Deduplicate if the same quest appears in both DefaultQuests.json and split DefaultQuests/
        QuestSummary existing = null;
        for (String alias : ids.aliases) {
            existing = index.defById.get(alias);
            if (existing != null) break;
        }
        if (existing != null) {
            if (existing.title().isBlank() && !title.isBlank()) {
                QuestSummary upgraded = new QuestSummary("Better Questing", chapter, existing.id(), title,
                        desc.isBlank() ? existing.description() : desc,
                        items.isEmpty() ? existing.items() : new ArrayList<>(items));
                int pos = index.allDefs.indexOf(existing);
                if (pos >= 0) index.allDefs.set(pos, upgraded);
                index.chapters.add(chapter);
                for (String alias : ids.aliases) {
                    index.defById.put(alias, upgraded);
                }
            }
            return;
        }

        index.chapters.add(chapter);
        QuestSummary qs = new QuestSummary("Better Questing", chapter, canonicalId, title, desc, new ArrayList<>(items));
        index.allDefs.add(qs);
        // Never index NBT list entry keys (e.g. "2:10") as lookup aliases to prevent cross-list collisions
        for (String alias : ids.aliases) {
            if (!isNbtListEntryKey(alias)) {
                index.defById.putIfAbsent(alias, qs);
            }
        }
    }

    private static final class BqQuestIds {
        String canonicalId = "";
        final Set<String> aliases = new LinkedHashSet<>();
    }

    private static BqQuestIds extractBqQuestIds(JsonObject obj, String fallbackKey, boolean includeFallbackStem) {
        BqQuestIds ids = new BqQuestIds();
        if (obj != null) {
            // 1. BQU 128-bit UUID stored as questIDHigh:4 + questIDLow:4
            Long high = getLongByPrefix(obj, "questIDHigh");
            Long low = getLongByPrefix(obj, "questIDLow");
            if (high != null && low != null) {
                UUID uuid = new UUID(high, low);
                ids.canonicalId = uuid.toString().toLowerCase(Locale.ROOT);
                addUuidAliases(uuid, ids.aliases);
            }

            // 2. questID:8 (UUID / base64 / string) or questID:3 (int)
            String qIdStr = getStringByPrefix(obj, "questID");
            if (!qIdStr.isEmpty() && !isNbtListEntryKey(qIdStr)) {
                if (ids.canonicalId.isEmpty()) ids.canonicalId = qIdStr;
                ids.aliases.addAll(expandIdAliases(qIdStr));
            }

            // 3. integerID:3 (BQU legacy numeric ID alongside UUID)
            String intId = getStringByPrefix(obj, "integerID");
            if (!intId.isEmpty() && !isNbtListEntryKey(intId)) {
                if (ids.canonicalId.isEmpty()) ids.canonicalId = intId;
                ids.aliases.add(intId.toLowerCase(Locale.ROOT));
            }
        }

        // 4. Split-file stem (never use NBT list entry key like "2:10")
        if (includeFallbackStem && fallbackKey != null && !fallbackKey.isBlank()) {
            String stem = fallbackKey.trim();
            if (!isNbtListEntryKey(stem)) {
                if (ids.canonicalId.isEmpty()) ids.canonicalId = stem;
                ids.aliases.addAll(expandIdAliases(stem));
                // BQU split filenames like "First_Steel-AAAAAAAAAAAAAAAAAAAABg==" (supports '-' inside Base64URL)
                Matcher sm = BQU_TRAILING_UUID_SUFFIX.matcher(stem);
                if (sm.matches()) {
                    UUID tailUuid = tryDecodeUuid(sm.group(2));
                    if (tailUuid != null) {
                        addUuidAliases(tailUuid, ids.aliases);
                        if (ids.canonicalId.equals(stem)) {
                            ids.canonicalId = tailUuid.toString().toLowerCase(Locale.ROOT);
                        }
                    }
                }
            }
        }
        return ids;
    }

    private static BqQuestIds extractBqIdsWithPrefixes(JsonObject obj, String... prefixes) {
        BqQuestIds ids = new BqQuestIds();
        if (obj == null) return ids;
        for (String prefix : prefixes) {
            Long high = getLongByPrefix(obj, prefix + "High");
            Long low = getLongByPrefix(obj, prefix + "Low");
            if (high != null && low != null) {
                UUID uuid = new UUID(high, low);
                if (ids.canonicalId.isEmpty()) ids.canonicalId = uuid.toString().toLowerCase(Locale.ROOT);
                addUuidAliases(uuid, ids.aliases);
            }
            String val = getStringByPrefix(obj, prefix);
            if (!val.isEmpty() && !isNbtListEntryKey(val)) {
                if (ids.canonicalId.isEmpty()) ids.canonicalId = val;
                ids.aliases.addAll(expandIdAliases(val));
            }
        }
        return ids;
    }

    private static void collectBetterQuestingLangInto(
            Path allowedRoot,
            Path bqDir,
            Path extraResourcesDir,
            Map<String, String> lang
    ) {
        if (allowedRoot == null || bqDir == null || !Files.isDirectory(bqDir) || Files.isSymbolicLink(bqDir)) return;
        Path normBq = bqDir.toAbsolutePath().normalize();
        if (!normBq.startsWith(allowedRoot)) return;
        List<Path> candidates = new ArrayList<>();
        collectLangFiles(allowedRoot, normBq.resolve("resources"), 6, candidates);
        collectLangFiles(allowedRoot, normBq.resolve("lang"), 3, candidates);
        try (Stream<Path> ls = Files.list(normBq)) {
            ls.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(allowedRoot))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".lang"))
                    .forEach(candidates::add);
        } catch (IOException ignored) {
        }
        if (extraResourcesDir != null) {
            collectLangFiles(allowedRoot, extraResourcesDir, 5, candidates);
        }

        candidates.sort(Comparator
                .comparing((Path p) -> isEnglishLangPath(p) ? 1 : 0)
                .thenComparing(Path::toString));

        Set<Path> seen = new LinkedHashSet<>();
        for (Path f : candidates) {
            Path nf = f.toAbsolutePath().normalize();
            if (!seen.add(nf)) continue;
            String nameLower = nf.getFileName().toString().toLowerCase(Locale.ROOT);
            boolean english = isEnglishLangPath(nf);
            try {
                if (nameLower.endsWith(".lang")) {
                    parseDotLangFile(Files.readString(nf, StandardCharsets.UTF_8), lang, english);
                } else if (nameLower.endsWith(".json") && nf.toString().toLowerCase(Locale.ROOT).replace('\\', '/').contains("/lang/")) {
                    parseJsonLangFile(Files.readString(nf, StandardCharsets.UTF_8), lang, english);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static void collectLangFiles(Path normGameDir, Path dir, int maxDepth, List<Path> out) {
        if (!Files.isDirectory(dir) || Files.isSymbolicLink(dir)) return;
        try (Stream<Path> walk = Files.walk(dir, maxDepth)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(normGameDir))
                    .filter(p -> {
                        String s = p.toString().toLowerCase(Locale.ROOT).replace('\\', '/');
                        return s.endsWith(".lang") || (s.endsWith(".json") && s.contains("/lang/"));
                    })
                    .forEach(out::add);
        } catch (IOException ignored) {
        }
    }

    private static void parseDotLangFile(String text, Map<String, String> lang, boolean overwrite) {
        for (String line : text.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) continue;
            int eq = trimmed.indexOf('=');
            if (eq <= 0 || eq >= trimmed.length() - 1) continue;
            String key = trimmed.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String val = cleanFormatting(trimmed.substring(eq + 1).trim());
            if (key.isEmpty() || val.isEmpty()) continue;
            if (overwrite) lang.put(key, val);
            else lang.putIfAbsent(key, val);
        }
    }

    private static void parseJsonLangFile(String text, Map<String, String> lang, boolean overwrite) {
        JsonElement el = JsonParser.parseString(text);
        if (!el.isJsonObject()) return;
        for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
            if (!e.getValue().isJsonPrimitive()) continue;
            String key = e.getKey().trim().toLowerCase(Locale.ROOT);
            String val = cleanFormatting(e.getValue().getAsString());
            if (key.isEmpty() || val.isEmpty()) continue;
            if (overwrite) lang.put(key, val);
            else lang.putIfAbsent(key, val);
        }
    }

    private static String resolveBqLangValue(String raw, Map<String, String> lang) {
        if (raw == null || raw.isBlank()) return "";
        String t = raw.trim();
        Matcher m = LANG_REF_BRACED.matcher(t);
        String keyCandidate = m.matches() ? m.group(1).trim() : t;
        String hit = lang.get(keyCandidate.toLowerCase(Locale.ROOT));
        if (hit != null && !hit.isEmpty()) {
            return hit;
        }
        return cleanFormatting(t);
    }

    private static String lookupBqQuestLang(String alias, String primarySuffix, String altSuffix, Map<String, String> lang) {
        for (String prefix : List.of("betterquesting.quest.", "bq.quest.", "quest.")) {
            String v = lang.get(prefix + alias + "." + primarySuffix);
            if (v != null && !v.isEmpty()) return v;
            v = lang.get(prefix + alias + "." + altSuffix);
            if (v != null && !v.isEmpty()) return v;
        }
        return "";
    }

    private static String lookupBqLineLang(String alias, Map<String, String> lang) {
        for (String prefix : List.of("betterquesting.questline.", "bq.questline.", "questline.")) {
            String v = lang.get(prefix + alias + ".name");
            if (v != null && !v.isEmpty()) return v;
            v = lang.get(prefix + alias + ".title");
            if (v != null && !v.isEmpty()) return v;
        }
        return "";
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

    private static List<JsonObject> iterateChildObjects(JsonElement el) {
        List<JsonObject> out = new ArrayList<>();
        if (el == null || el.isJsonNull()) return out;
        if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                if (e.getValue().isJsonObject()) out.add(e.getValue().getAsJsonObject());
            }
        } else if (el.isJsonArray()) {
            for (JsonElement child : el.getAsJsonArray()) {
                if (child.isJsonObject()) out.add(child.getAsJsonObject());
            }
        }
        return out;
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

    private static JsonObject getObjectByPrefix(JsonObject obj, String prefix) {
        JsonElement el = getElementByPrefix(obj, prefix);
        return (el != null && el.isJsonObject()) ? el.getAsJsonObject() : null;
    }

    private static String getStringByPrefix(JsonObject obj, String prefix) {
        JsonElement el = getElementByPrefix(obj, prefix);
        return (el != null && el.isJsonPrimitive()) ? el.getAsString().trim() : "";
    }

    private static Long getLongByPrefix(JsonObject obj, String prefix) {
        JsonElement el = getElementByPrefix(obj, prefix);
        if (el == null || !el.isJsonPrimitive()) return null;
        JsonPrimitive prim = el.getAsJsonPrimitive();
        try {
            if (prim.isNumber()) {
                return prim.getAsLong();
            }
            if (prim.isString()) {
                String s = prim.getAsString().trim();
                if (s.endsWith("L") || s.endsWith("l")) {
                    s = s.substring(0, s.length() - 1).trim();
                }
                if (s.isEmpty()) return null;
                return Long.parseLong(s);
            }
        } catch (NumberFormatException ignored) {
        }
        return null;
    }
}
