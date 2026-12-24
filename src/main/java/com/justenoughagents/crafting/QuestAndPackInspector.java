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
 * 2. FTB Quests chapters (`config/ftbquests/quests/chapters/**.snbt` + `config/ftbquests/quests/lang/en_us.snbt`)
 * 3. Better Questing / BQU quest databases (`DefaultQuests.json`, `QuestDatabase.json`, `QuestLines.json`,
 *    split `DefaultQuests/Quests/**.json`, `DefaultQuests/QuestLines/**.json`, and `.lang`/`.json` localization files)
 *
 * Zero hard mod dependencies — degrades cleanly when a quest mod is not installed.
 */
public final class QuestAndPackInspector {
    private static final Pattern SNBT_TITLE = Pattern.compile("(?m)^\\s*title\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_SUBTITLE = Pattern.compile("(?m)^\\s*subtitle\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_ITEM = Pattern.compile("\\bitem\\s*:\\s*\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"");
    private static final Pattern SNBT_ITEM_OBJ = Pattern.compile("\\bitem\\s*:\\s*\\{[^{}]*\\bid\\s*:\\s*\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"");
    private static final Pattern SNBT_QUOTED = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_UUID_FIELD = Pattern.compile("(?m)^\\s*uuid\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_NAME_FIELD = Pattern.compile("(?m)^\\s*name\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_DISPLAY_NAME = Pattern.compile("\"ftbteams:display_name\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_ENTRY_KEY = Pattern.compile("(?m)^\\s*(?:\"([^\"]+)\"|([A-Za-z0-9_.-]+))\\s*:\\s*([^\\r\\n]+)");
    private static final Pattern SNBT_TEAM_ID = Pattern.compile("(?m)^\\s*(?:id|team_id)\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_QUESTS_KEY = Pattern.compile("\\bquests\\s*:\\s*\\[");
    private static final Pattern SNBT_TASKS_KEY = Pattern.compile("\\btasks\\s*:\\s*\\[");
    private static final Pattern FORMAT_CODES = Pattern.compile("[&§][0-9a-fk-orA-FK-OR]");
    private static final Pattern NBT_COMPOUND_LIST_KEY = Pattern.compile("^\\d+:10$");
    private static final Pattern UUID_DASHED = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern UUID_HEX = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final Pattern BASE64_UUID_PADDED = Pattern.compile("^[A-Za-z0-9+/_-]{22}==$");
    private static final Pattern BASE64_UUID_UNPADDED = Pattern.compile("^[A-Za-z0-9+/_-]{22}$");
    private static final String UNRESOLVED_BQ_PREFIX = "__bq_unresolved_entry:";
    private static final String SYNTHETIC_BQ_DEF_PREFIX = "__bq_def_entry:";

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
        parseBetterQuesting(gameDir, null, all, chapters, null);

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
            String displayTitle = formatQuestDisplayTitle(qs.title(), qs.id());
            sb.append(" - [").append(qs.source()).append(" | ").append(qs.chapter()).append("] ")
                    .append(displayTitle).append("\n");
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
     * Backward-compatible 6-arg overload of {@link #inspectCompletedQuests(Path, Path, String, String, String, String, int)}.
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
     * Inspects completed (and optionally in-progress) quests for a player from world save progress files:
     * - FTB Quests (`<world>/ftbquests/*.snbt`, `data/ftbquests/*.snbt`, `serverconfig/ftbquests/*.snbt`)
     *   with FTB Teams player->party UUID & display name resolution (`<world>/ftbteams/**.snbt`).
     * - Better Questing / BQU (`<world>/betterquesting/QuestProgress.json` and split `QuestProgress/**.json`)
     *   with `NameCache.json` and `usercache.json` player name<->UUID lookup.
     * Enriches quest IDs with chapter/title metadata from `config/ftbquests` (including `lang/en_us.snbt`)
     * and `config/betterquesting` + `<world>/betterquesting` (including `QuestLines`, `QuestDatabase.json`,
     * split `DefaultQuests/Quests/**`, and `.lang` localization files).
     */
    public static String inspectCompletedQuests(
            Path gameDir,
            Path worldDir,
            String playerNameOrUuid,
            String playerNameHint,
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
        if (gameDir != null) {
            parseFtbQuests(gameDir, allDefs, chapters, taskToQuestId);
            for (QuestSummary qs : allDefs) {
                if (!isSyntheticDefId(qs.id()) && !qs.id().isBlank()) {
                    defById.putIfAbsent(qs.id().toLowerCase(Locale.ROOT), qs);
                }
            }
        }
        parseBetterQuesting(gameDir, normWorld, allDefs, chapters, defById);

        // Load player name <-> UUID caches (priority: live hint > NameCache.json > usercache.json > FTB Teams)
        Map<String, String> nameToUuid = new LinkedHashMap<>();
        Map<String, String> uuidToName = new LinkedHashMap<>();
        if (!sanitizedHint.isEmpty() && looksLikeUuid(requestedPlayer)) {
            String normReqUuid = normalizeUuidKey(requestedPlayer);
            uuidToName.put(normReqUuid, sanitizedHint);
            nameToUuid.putIfAbsent(sanitizedHint.toLowerCase(Locale.ROOT), normReqUuid);
        }
        loadBetterQuestingNameCache(normWorld, nameToUuid, uuidToName);
        if (gameDir != null) loadUserCache(gameDir.resolve("usercache.json"), nameToUuid, uuidToName);
        loadUserCache(normWorld.resolve("usercache.json"), nameToUuid, uuidToName);
        if (normWorld.getParent() != null) loadUserCache(normWorld.getParent().resolve("usercache.json"), nameToUuid, uuidToName);
        if (normWorld.getParent() != null && normWorld.getParent().getParent() != null) {
            loadUserCache(normWorld.getParent().getParent().resolve("usercache.json"), nameToUuid, uuidToName);
        }
        Map<String, Set<String>> playerToTeamUuids = loadFtbTeamsMapping(normWorld, nameToUuid, uuidToName);

        // Collect completed / in-progress progress records from both FTB Quests and Better Questing
        List<PlayerQuestProgress> progressRecords = new ArrayList<>();
        collectFtbQuestProgress(normWorld, requestedPlayer, sanitizedHint, nameToUuid, uuidToName, playerToTeamUuids, taskToQuestId, defById, progressRecords);
        collectBetterQuestingProgress(normWorld, requestedPlayer, sanitizedHint, nameToUuid, uuidToName, progressRecords);

        if (progressRecords.isEmpty()) {
            boolean hasAnyProgressDir = Files.isDirectory(normWorld.resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("data").resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("serverconfig").resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("betterquesting"));
            if (!hasAnyProgressDir) {
                return "No quest progress files found in this world (checked ftbquests/, data/ftbquests/, serverconfig/ftbquests/, betterquesting/).";
            }
            if (!requestedPlayer.isEmpty()) {
                String displayReq = formatPlayerLabel(requestedPlayer, uuidToName, sanitizedHint);
                return "No quest progress matched player '" + displayReq + "' in this world.";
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
            boolean unresolvedEntry = id.startsWith(UNRESOLVED_BQ_PREFIX);
            QuestSummary def = unresolvedEntry ? null : lookupQuestDef(defById, id);
            String chapter = def != null ? def.chapter() : (unresolvedEntry ? "Better Questing" : "Unknown");
            String title;
            if (unresolvedEntry) {
                String idx = id.substring(UNRESOLVED_BQ_PREFIX.length());
                title = "Unresolved quest title (progress list entry #" + idx + "; missing questID field)";
            } else if (def != null && !def.title().isBlank()) {
                title = def.title();
            } else {
                title = isNbtCompoundListKey(id)
                        ? "Unresolved quest title (progress list entry #" + stripNbtTagSuffix(id) + "; missing questID field)"
                        : id;
            }
            String itemsStr = (def != null && !def.items().isEmpty())
                    ? String.join(", ", def.items().subList(0, Math.min(3, def.items().size())))
                    : "";
            if (!q.isEmpty()) {
                boolean hit = (!unresolvedEntry && id.toLowerCase(Locale.ROOT).contains(q))
                        || chapter.toLowerCase(Locale.ROOT).contains(q)
                        || title.toLowerCase(Locale.ROOT).contains(q)
                        || (def != null && def.items().stream().anyMatch(it -> it.toLowerCase(Locale.ROOT).contains(q)));
                if (!hit) continue;
            }
            matchedTotal++;
            if (lines.size() < maxResults) {
                StringBuilder row = new StringBuilder();
                row.append(" - [").append(chapter).append("] ").append(title);
                if (!unresolvedEntry && !isNbtCompoundListKey(id)) {
                    row.append(" (id: ").append(id).append(")");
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

    private static QuestSummary lookupQuestDef(Map<String, QuestSummary> defById, String rawId) {
        if (rawId == null || rawId.isBlank() || defById == null || defById.isEmpty()) return null;
        String lower = rawId.trim().toLowerCase(Locale.ROOT);
        QuestSummary direct = defById.get(lower);
        if (direct != null) return direct;
        String decodedUuid = tryDecodeBase64Uuid(rawId.trim());
        if (!decodedUuid.isEmpty()) {
            direct = defById.get(decodedUuid);
            if (direct != null) return direct;
            direct = defById.get(decodedUuid.replace("-", ""));
            if (direct != null) return direct;
        }
        if (UUID_DASHED.matcher(lower).matches()) {
            return defById.get(lower.replace("-", ""));
        }
        if (UUID_HEX.matcher(lower).matches()) {
            return defById.get(formatHexAsUuid(lower));
        }
        return null;
    }

    private static void collectFtbQuestProgress(
            Path worldDir,
            String requestedPlayer,
            String playerNameHint,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName,
            Map<String, Set<String>> playerToTeamUuids,
            Map<String, String> taskToQuestId,
            Map<String, QuestSummary> defById,
            List<PlayerQuestProgress> out
    ) {
        List<Path> dirs = List.of(
                worldDir.resolve("ftbquests"),
                worldDir.resolve("data").resolve("ftbquests"),
                worldDir.resolve("serverconfig").resolve("ftbquests")
        );
        Set<String> targetUuids = resolveTargetUuidKeys(requestedPlayer, playerNameHint, nameToUuid);
        if (!targetUuids.isEmpty()) {
            Set<String> expanded = new LinkedHashSet<>(targetUuids);
            for (String u : targetUuids) {
                Set<String> teams = playerToTeamUuids.get(u);
                if (teams != null) expanded.addAll(teams);
            }
            targetUuids = expanded;
        }
        String reqLower = requestedPlayer.toLowerCase(Locale.ROOT);
        String hintLower = playerNameHint.toLowerCase(Locale.ROOT);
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
                    String fileName = matchFirst(SNBT_NAME_FIELD, text).map(QuestAndPackInspector::unescapeSnbt).orElse("");
                    String normFileUuid = normalizeUuidKey(fileUuid);
                    if (!fileName.isEmpty() && !normFileUuid.isEmpty()) {
                        uuidToName.putIfAbsent(normFileUuid, fileName);
                    }
                    String resolvedName = uuidToName.getOrDefault(normFileUuid, fileName);
                    if (!fileName.isEmpty() && !resolvedName.equals(fileName) && looksLikeUuid(requestedPlayer)
                            && normalizeUuidKey(requestedPlayer).equals(normFileUuid)) {
                        // Prefer live player name when requested player IS this UUID
                    } else if (!fileName.isEmpty() && !uuidToName.containsKey(normFileUuid)) {
                        resolvedName = fileName;
                    } else if (resolvedName.isEmpty()) {
                        resolvedName = fileName;
                    }
                    Set<String> embeddedPlayerUuids = extractSectionKeys(text, "player_data");

                    if (!requestedPlayer.isEmpty()) {
                        boolean matches = targetUuids.contains(normFileUuid)
                                || (!resolvedName.isEmpty() && resolvedName.equalsIgnoreCase(requestedPlayer))
                                || (!fileName.isEmpty() && fileName.equalsIgnoreCase(requestedPlayer))
                                || (!hintLower.isEmpty() && (!resolvedName.isEmpty() && resolvedName.equalsIgnoreCase(playerNameHint)))
                                || fileStem.equalsIgnoreCase(requestedPlayer)
                                || embeddedPlayerUuids.stream().map(QuestAndPackInspector::normalizeUuidKey).anyMatch(targetUuids::contains);
                        if (!matches && !reqLower.isEmpty()
                                && !resolvedName.toLowerCase(Locale.ROOT).contains(reqLower)
                                && !fileName.toLowerCase(Locale.ROOT).contains(reqLower)) {
                            continue;
                        }
                    }

                    Set<String> completed = new LinkedHashSet<>();
                    for (String rawId : extractSectionKeys(text, "completed")) {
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

                    if (!requestedPlayer.isEmpty() || !completed.isEmpty() || !inProgress.isEmpty()) {
                        String label = resolvedName.isEmpty() ? fileUuid : (resolvedName + " [" + fileUuid + "]");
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
        Path teamsDir = worldDir.resolve("ftbteams");
        if (!Files.isDirectory(teamsDir) || Files.isSymbolicLink(teamsDir)) return map;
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
                    String displayName = matchFirst(SNBT_DISPLAY_NAME, text)
                            .or(() -> matchFirst(SNBT_NAME_FIELD, text))
                            .map(QuestAndPackInspector::unescapeSnbt)
                            .orElse("");
                    if (!displayName.isEmpty()) {
                        if (!teamId.isEmpty()) {
                            uuidToName.putIfAbsent(teamId, displayName);
                            nameToUuid.putIfAbsent(displayName.toLowerCase(Locale.ROOT), teamId);
                        }
                        if (!stemKey.isEmpty()) {
                            uuidToName.putIfAbsent(stemKey, displayName);
                            nameToUuid.putIfAbsent(displayName.toLowerCase(Locale.ROOT), stemKey);
                        }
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
        return map;
    }

    private static void collectBetterQuestingProgress(
            Path worldDir,
            String requestedPlayer,
            String playerNameHint,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName,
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

        Set<String> targetUuids = resolveTargetUuidKeys(requestedPlayer, playerNameHint, nameToUuid);
        Map<String, Set<String>> completedByUuid = new LinkedHashMap<>();
        Map<String, Set<String>> inProgressByUuid = new LinkedHashMap<>();

        for (Path file : files) {
            try {
                JsonElement el = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
                if (!el.isJsonObject()) continue;
                JsonObject root = el.getAsJsonObject();

                // Format A/B: questProgress:9 as object or array
                JsonElement qpEl = getElementByPrefix(root, "questProgress");
                if (qpEl != null && qpEl.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> entry : qpEl.getAsJsonObject().entrySet()) {
                        if (!entry.getValue().isJsonObject()) continue;
                        parseBqQuestProgressEntry(entry.getKey(), entry.getValue().getAsJsonObject(), completedByUuid, inProgressByUuid);
                    }
                    continue;
                } else if (qpEl != null && qpEl.isJsonArray()) {
                    JsonArray arr = qpEl.getAsJsonArray();
                    for (int i = 0; i < arr.size(); i++) {
                        if (!arr.get(i).isJsonObject()) continue;
                        parseBqQuestProgressEntry(i + ":10", arr.get(i).getAsJsonObject(), completedByUuid, inProgressByUuid);
                    }
                    continue;
                }

                // Format C: quest_progress -> { "<playerUuid>": { "quest_database": { "<id>": { "completed:1": 1 } } } }
                JsonObject altProgress = getObjectByPrefix(root, "quest_progress");
                if (altProgress != null) {
                    parseBqPlayerKeyedProgress(altProgress, completedByUuid, inProgressByUuid);
                    continue;
                }

                // Split QuestProgress file: single quest object (or named by quest ID)
                String stem = file.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                parseBqQuestProgressEntry(stem, root, completedByUuid, inProgressByUuid);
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
                        || (!playerNameHint.isEmpty() && !displayName.isEmpty() && displayName.equalsIgnoreCase(playerNameHint))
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

    private static void parseBqPlayerKeyedProgress(
            JsonObject altProgress,
            Map<String, Set<String>> completedByUuid,
            Map<String, Set<String>> inProgressByUuid
    ) {
        for (Map.Entry<String, JsonElement> playerEntry : altProgress.entrySet()) {
            if (!playerEntry.getValue().isJsonObject()) continue;
            String uuidKey = normalizeUuidKey(playerEntry.getKey());
            if (uuidKey.isEmpty()) continue;
            JsonObject playerObj = playerEntry.getValue().getAsJsonObject();
            JsonObject questDb = getObjectByPrefix(playerObj, "quest_database");
            if (questDb == null) questDb = playerObj;
            for (Map.Entry<String, JsonElement> qEntry : questDb.entrySet()) {
                if (!qEntry.getValue().isJsonObject()) continue;
                JsonObject qObj = qEntry.getValue().getAsJsonObject();
                BqQuestIdInfo idInfo = extractBqQuestId(qObj, qEntry.getKey());
                String questId = idInfo.progressKey(qEntry.getKey());
                String flag = getStringByPrefix(qObj, "completed");
                if ("1".equals(flag) || "true".equalsIgnoreCase(flag)) {
                    completedByUuid.computeIfAbsent(uuidKey, k -> new LinkedHashSet<>()).add(questId);
                } else {
                    inProgressByUuid.computeIfAbsent(uuidKey, k -> new LinkedHashSet<>()).add(questId);
                }
            }
        }
    }

    private static void parseBqQuestProgressEntry(
            String fallbackId,
            JsonObject obj,
            Map<String, Set<String>> completedByUuid,
            Map<String, Set<String>> inProgressByUuid
    ) {
        BqQuestIdInfo idInfo = extractBqQuestId(obj, fallbackId);
        String questId = idInfo.progressKey(fallbackId);

        // Format A: completed:9 -> object map or array of { uuid:8 / uuidHigh:4+uuidLow:4, timestamp:4 }
        JsonElement completedEl = getElementByPrefix(obj, "completed");
        if (completedEl != null) {
            for (String key : extractBqUuidList(completedEl)) {
                completedByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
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
            for (JsonObject task : iterateJsonObjects(tasksEl)) {
                JsonElement completeUsersEl = getElementByPrefix(task, "completeUsers");
                if (completeUsersEl != null) {
                    for (String key : extractBqUuidList(completeUsersEl)) {
                        inProgressByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
                }
                JsonElement userProgEl = getElementByPrefix(task, "userProgress");
                if (userProgEl != null) {
                    for (String key : extractBqUuidList(userProgEl)) {
                        inProgressByUuid.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(questId);
                    }
                }
            }
        }
    }

    private static List<String> extractBqUuidList(JsonElement container) {
        List<String> keys = new ArrayList<>();
        if (container == null || container.isJsonNull()) return keys;
        Iterable<JsonElement> items;
        if (container.isJsonObject()) {
            items = container.getAsJsonObject().entrySet().stream().map(Map.Entry::getValue).toList();
        } else if (container.isJsonArray()) {
            items = container.getAsJsonArray();
        } else if (container.isJsonPrimitive()) {
            String key = normalizeUuidKey(container.getAsString());
            if (!key.isEmpty()) keys.add(key);
            return keys;
        } else {
            return keys;
        }
        for (JsonElement item : items) {
            if (item.isJsonPrimitive()) {
                String key = normalizeUuidKey(item.getAsString());
                if (!key.isEmpty()) keys.add(key);
            } else if (item.isJsonObject()) {
                String uuid = extractUuidFromObject(item.getAsJsonObject(), "uuid");
                String key = normalizeUuidKey(uuid);
                if (!key.isEmpty()) keys.add(key);
            }
        }
        return keys;
    }

    private static void loadBetterQuestingNameCache(
            Path worldDir,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        Path bqDir = worldDir.resolve("betterquesting");
        if (!Files.isDirectory(bqDir) || Files.isSymbolicLink(bqDir)) return;
        Path cacheFile = bqDir.resolve("NameCache.json");
        if (!Files.isRegularFile(cacheFile) || Files.isSymbolicLink(cacheFile)) return;
        if (!cacheFile.toAbsolutePath().normalize().startsWith(worldDir)) return;
        try {
            JsonElement el = JsonParser.parseString(Files.readString(cacheFile, StandardCharsets.UTF_8));
            if (!el.isJsonObject()) return;
            JsonObject root = el.getAsJsonObject();
            JsonElement cacheEl = getElementByPrefix(root, "nameCache");
            if (cacheEl == null) cacheEl = getElementByPrefix(root, "name_cache");
            if (cacheEl == null) return;

            if (cacheEl.isJsonObject()) {
                for (Map.Entry<String, JsonElement> entry : cacheEl.getAsJsonObject().entrySet()) {
                    if (entry.getValue().isJsonObject()) {
                        JsonObject o = entry.getValue().getAsJsonObject();
                        String uuid = extractUuidFromObject(o, "uuid");
                        if (uuid.isEmpty()) uuid = extractUuidFromObject(o, "id");
                        if (uuid.isEmpty() && looksLikeUuid(entry.getKey())) uuid = entry.getKey();
                        String name = firstNonEmpty(
                                getStringByPrefix(o, "name"),
                                getStringByPrefix(o, "lastKnownName"),
                                getStringByPrefix(o, "username"),
                                getStringByPrefix(o, "playerName")
                        );
                        recordPlayerMapping(uuid, name, nameToUuid, uuidToName);
                    } else if (entry.getValue().isJsonPrimitive() && looksLikeUuid(entry.getKey())) {
                        recordPlayerMapping(entry.getKey(), entry.getValue().getAsString(), nameToUuid, uuidToName);
                    }
                }
            } else if (cacheEl.isJsonArray()) {
                for (JsonElement item : cacheEl.getAsJsonArray()) {
                    if (!item.isJsonObject()) continue;
                    JsonObject o = item.getAsJsonObject();
                    String uuid = extractUuidFromObject(o, "uuid");
                    if (uuid.isEmpty()) uuid = extractUuidFromObject(o, "id");
                    String name = firstNonEmpty(
                            getStringByPrefix(o, "name"),
                            getStringByPrefix(o, "lastKnownName"),
                            getStringByPrefix(o, "username"),
                            getStringByPrefix(o, "playerName")
                    );
                    recordPlayerMapping(uuid, name, nameToUuid, uuidToName);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void recordPlayerMapping(
            String rawUuid,
            String rawName,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        String name = sanitizePlayerName(rawName);
        String uuid = normalizeUuidKey(rawUuid);
        if (name.isEmpty() || uuid.isEmpty() || "null".equalsIgnoreCase(name)) return;
        uuidToName.putIfAbsent(uuid, name);
        nameToUuid.putIfAbsent(name.toLowerCase(Locale.ROOT), uuid);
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
                String uuid = o.has("uuid") && o.get("uuid").isJsonPrimitive() ? o.get("uuid").getAsString() : "";
                recordPlayerMapping(uuid, name, nameToUuid, uuidToName);
            }
        } catch (Exception ignored) {
        }
    }

    private static Set<String> resolveTargetUuidKeys(
            String requestedPlayer,
            String playerNameHint,
            Map<String, String> nameToUuid
    ) {
        Set<String> out = new LinkedHashSet<>();
        if (requestedPlayer != null && !requestedPlayer.isBlank()) {
            if (looksLikeUuid(requestedPlayer)) {
                out.add(normalizeUuidKey(requestedPlayer));
            }
            String mapped = nameToUuid.get(requestedPlayer.trim().toLowerCase(Locale.ROOT));
            if (mapped != null && !mapped.isEmpty()) out.add(mapped);
        }
        if (playerNameHint != null && !playerNameHint.isBlank()) {
            String mapped = nameToUuid.get(playerNameHint.trim().toLowerCase(Locale.ROOT));
            if (mapped != null && !mapped.isEmpty()) out.add(mapped);
        }
        return out;
    }

    private static String formatPlayerLabel(String rawPlayer, Map<String, String> uuidToName, String hint) {
        if (rawPlayer == null || rawPlayer.isBlank()) return "";
        if (looksLikeUuid(rawPlayer)) {
            String norm = normalizeUuidKey(rawPlayer);
            String name = uuidToName.getOrDefault(norm, hint);
            if (name != null && !name.isBlank()) {
                return name + " [" + norm + "]";
            }
            return norm;
        }
        return rawPlayer;
    }

    private static String sanitizePlayerName(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("[\\r\\n\\t]", " ").trim();
    }

    private static boolean looksLikeUuid(String raw) {
        if (raw == null) return false;
        String trimmed = raw.trim();
        return UUID_DASHED.matcher(trimmed).matches() || UUID_HEX.matcher(trimmed).matches();
    }

    private static String normalizeUuidKey(String raw) {
        if (raw == null) return "";
        return raw.trim().toLowerCase(Locale.ROOT).replace("-", "");
    }

    private static String formatHexAsUuid(String hex32) {
        if (hex32 == null || hex32.length() != 32) return "";
        String lower = hex32.toLowerCase(Locale.ROOT);
        return lower.substring(0, 8) + "-" + lower.substring(8, 12) + "-" + lower.substring(12, 16)
                + "-" + lower.substring(16, 20) + "-" + lower.substring(20, 32);
    }

    private static String extractUuidFromObject(JsonObject obj, String baseKey) {
        if (obj == null) return "";
        Optional<Long> high = getLongByPrefix(obj, baseKey + "High");
        Optional<Long> low = getLongByPrefix(obj, baseKey + "Low");
        if (high.isPresent() && low.isPresent()) {
            return new UUID(high.get(), low.get()).toString();
        }
        String raw = getStringByPrefix(obj, baseKey);
        if (!raw.isEmpty()) {
            String decoded = tryDecodeBase64Uuid(raw);
            if (!decoded.isEmpty() && BASE64_UUID_PADDED.matcher(raw).matches()) {
                return decoded;
            }
            return raw;
        }
        return "";
    }

    private static String tryDecodeBase64Uuid(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (!BASE64_UUID_PADDED.matcher(s).matches() && !BASE64_UUID_UNPADDED.matcher(s).matches()) {
            return "";
        }
        try {
            byte[] bytes = (s.contains("-") || s.contains("_"))
                    ? Base64.getUrlDecoder().decode(s)
                    : Base64.getDecoder().decode(s);
            if (bytes.length != 16) return "";
            ByteBuffer buf = ByteBuffer.wrap(bytes);
            long high = buf.getLong();
            long low = buf.getLong();
            return new UUID(high, low).toString().toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException ignored) {
            return "";
        }
    }

    private static boolean isNbtCompoundListKey(String raw) {
        return raw != null && NBT_COMPOUND_LIST_KEY.matcher(raw.trim()).matches();
    }

    private static String stripNbtTagSuffix(String raw) {
        if (raw == null) return "";
        int colon = raw.indexOf(':');
        return colon >= 0 ? raw.substring(0, colon) : raw;
    }

    private static boolean isSyntheticDefId(String id) {
        return id != null && (id.startsWith(SYNTHETIC_BQ_DEF_PREFIX) || id.startsWith(UNRESOLVED_BQ_PREFIX));
    }

    private static String formatQuestDisplayTitle(String title, String id) {
        if (title != null && !title.isBlank()) return title;
        if (id == null || id.isBlank() || isSyntheticDefId(id) || isNbtCompoundListKey(id)) {
            return "Unnamed Quest";
        }
        return id;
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

    // ---- FTB Quests SNBT + lang/en_us.snbt Parser ----
    private static void parseFtbQuests(Path gameDir, List<QuestSummary> out, Set<String> chapters) {
        parseFtbQuests(gameDir, out, chapters, null);
    }

    private static void parseFtbQuests(Path gameDir, List<QuestSummary> out, Set<String> chapters, Map<String, String> taskToQuestId) {
        Path questsRoot = gameDir.resolve("config").resolve("ftbquests").resolve("quests");
        Path chaptersDir = questsRoot.resolve("chapters");
        if (!Files.isDirectory(chaptersDir) || Files.isSymbolicLink(chaptersDir)) return;

        Path normGameDir = gameDir.toAbsolutePath().normalize();
        Map<String, String> ftbLang = loadFtbQuestsLang(questsRoot.resolve("lang"), normGameDir);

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
                Map<String, String> chapterFields = extractTopLevelSnbtFields(text);
                String chapterId = unquoteSnbt(chapterFields.getOrDefault("id", ""));
                String rawChapterTitle = unquoteSnbt(chapterFields.getOrDefault("title", ""));
                String chapterTitle = resolveFtbLangText(
                        rawChapterTitle,
                        chapterId.isEmpty() ? "" : ("chapter." + chapterId + ".title"),
                        ftbLang
                );
                if (chapterTitle.isBlank()) {
                    Matcher qm = SNBT_QUESTS_KEY.matcher(text);
                    String header = qm.find() ? text.substring(0, qm.start()) : text;
                    String headerTitle = matchFirst(SNBT_TITLE, header).map(QuestAndPackInspector::unescapeSnbt).orElse("");
                    chapterTitle = resolveFtbLangText(
                            headerTitle,
                            chapterId.isEmpty() ? "" : ("chapter." + chapterId + ".title"),
                            ftbLang
                    );
                }
                if (chapterTitle.isBlank()) {
                    chapterTitle = fallbackChapter;
                }
                chapters.add(chapterTitle);

                Matcher qm = SNBT_QUESTS_KEY.matcher(text);
                if (!qm.find()) continue;
                int arrStart = text.indexOf('[', qm.start());
                if (arrStart < 0) continue;

                List<String> questBlocks = extractTopLevelBraceBlocks(text, arrStart + 1);
                for (String qb : questBlocks) {
                    Map<String, String> qFields = extractTopLevelSnbtFields(qb);
                    String rawQId = unquoteSnbt(qFields.getOrDefault("id", ""));
                    final String qId = rawQId.isBlank() ? "quest" : rawQId;

                    String rawTitle = unquoteSnbt(qFields.getOrDefault("title", ""));
                    String qTitle = resolveFtbLangText(
                            rawTitle,
                            "quest." + qId + ".title",
                            ftbLang
                    );

                    String rawSub = unquoteSnbt(qFields.getOrDefault("subtitle", ""));
                    String qSub = resolveFtbLangText(
                            rawSub,
                            "quest." + qId + ".quest_subtitle",
                            ftbLang
                    );

                    String qDesc = resolveFtbDescription(
                            extractSnbtStringArray(qb, "description"),
                            qFields.getOrDefault("description", ""),
                            "quest." + qId + ".quest_desc",
                            ftbLang
                    );
                    if (!qSub.isBlank()) {
                        qDesc = qDesc.isBlank() ? qSub : qSub + " — " + qDesc;
                    }

                    Set<String> items = new LinkedHashSet<>();
                    Matcher im = SNBT_ITEM.matcher(qb);
                    while (im.find()) {
                        items.add(im.group(1));
                    }
                    Matcher imo = SNBT_ITEM_OBJ.matcher(qb);
                    while (imo.find()) {
                        items.add(imo.group(1));
                    }
                    if (qTitle.isBlank() && !items.isEmpty()) {
                        qTitle = items.iterator().next();
                    }
                    if (taskToQuestId != null) {
                        Matcher tm = SNBT_TASKS_KEY.matcher(qb);
                        if (tm.find()) {
                            int tArr = qb.indexOf('[', tm.start());
                            if (tArr >= 0) {
                                for (String tb : extractTopLevelBraceBlocks(qb, tArr + 1)) {
                                    Map<String, String> tFields = extractTopLevelSnbtFields(tb);
                                    String tid = unquoteSnbt(tFields.getOrDefault("id", ""));
                                    if (!tid.isBlank()) {
                                        taskToQuestId.put(tid.toLowerCase(Locale.ROOT), qId);
                                    }
                                }
                            }
                        }
                    }
                    out.add(new QuestSummary("FTB Quests", chapterTitle, qId, qTitle, qDesc, new ArrayList<>(items)));
                }
            } catch (IOException ignored) {
            }
        }
    }

    private static Map<String, String> loadFtbQuestsLang(Path langDir, Path normGameDir) {
        Map<String, String> lang = new LinkedHashMap<>();
        if (!Files.isDirectory(langDir) || Files.isSymbolicLink(langDir)) return lang;
        if (!langDir.toAbsolutePath().normalize().startsWith(normGameDir)) return lang;

        List<Path> snbtFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(langDir, 2)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(normGameDir))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
                    .forEach(snbtFiles::add);
        } catch (IOException ignored) {
            return lang;
        }
        if (snbtFiles.isEmpty()) return lang;

        Path enUs = null;
        for (Path f : snbtFiles) {
            if (f.getFileName().toString().equalsIgnoreCase("en_us.snbt")) {
                enUs = f;
                break;
            }
        }
        List<Path> toLoad = enUs != null ? List.of(enUs) : snbtFiles;
        for (Path f : toLoad) {
            try {
                String text = Files.readString(f, StandardCharsets.UTF_8);
                Map<String, String> fields = extractTopLevelSnbtFields(text);
                for (Map.Entry<String, String> e : fields.entrySet()) {
                    String key = e.getKey().trim().toLowerCase(Locale.ROOT);
                    String val = e.getValue().trim();
                    String resolved;
                    if (val.startsWith("[")) {
                        resolved = joinSnbtQuotedStrings(val);
                    } else {
                        resolved = unquoteSnbt(val);
                    }
                    if (!key.isEmpty() && !resolved.isEmpty()) {
                        lang.putIfAbsent(key, stripFormatCodes(resolved));
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return lang;
    }

    private static Map<String, String> extractTopLevelSnbtFields(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        if (text == null || text.isBlank()) return out;
        int start = 0;
        int end = text.length();
        while (start < end && Character.isWhitespace(text.charAt(start))) start++;
        if (start < end && text.charAt(start) == '{') {
            int match = findMatchingBrace(text, start);
            if (match > start) {
                start = start + 1;
                end = match;
            }
        }

        int i = start;
        while (i < end) {
            i = skipSnbtWhitespaceAndComments(text, i, end);
            if (i >= end) break;
            char c = text.charAt(i);
            if (c == ',' || c == ';') {
                i++;
                continue;
            }
            // Read key (quoted or bare)
            String key;
            if (c == '"') {
                int closeQuote = findClosingQuote(text, i, end);
                if (closeQuote < 0) break;
                key = unescapeSnbt(text.substring(i + 1, closeQuote));
                i = closeQuote + 1;
            } else {
                int keyStart = i;
                while (i < end && isSnbtKeyChar(text.charAt(i))) i++;
                if (i == keyStart) {
                    i++;
                    continue;
                }
                key = text.substring(keyStart, i);
            }
            i = skipSnbtWhitespaceAndComments(text, i, end);
            if (i >= end || text.charAt(i) != ':') {
                continue;
            }
            i++; // consume ':'
            i = skipSnbtWhitespaceAndComments(text, i, end);
            if (i >= end) break;

            // Read value token
            char vc = text.charAt(i);
            int valEnd;
            if (vc == '"') {
                int closeQuote = findClosingQuote(text, i, end);
                if (closeQuote < 0) break;
                valEnd = closeQuote + 1;
            } else if (vc == '{') {
                int closeBrace = findMatchingBrace(text, i);
                valEnd = closeBrace >= 0 ? Math.min(closeBrace + 1, end) : end;
            } else if (vc == '[') {
                int closeBracket = findMatchingBracket(text, i);
                valEnd = closeBracket >= 0 ? Math.min(closeBracket + 1, end) : end;
            } else {
                valEnd = i;
                while (valEnd < end) {
                    char ch = text.charAt(valEnd);
                    if (ch == '\n' || ch == '\r' || ch == ',' || ch == ';' || ch == '}') break;
                    valEnd++;
                }
            }
            String value = text.substring(i, valEnd).trim();
            if (!key.isEmpty()) {
                out.putIfAbsent(key, value);
            }
            i = valEnd;
        }
        return out;
    }

    private static int skipSnbtWhitespaceAndComments(String text, int i, int end) {
        while (i < end) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '#' || (c == '/' && i + 1 < end && text.charAt(i + 1) == '/')) {
                while (i < end && text.charAt(i) != '\n' && text.charAt(i) != '\r') i++;
            } else {
                break;
            }
        }
        return i;
    }

    private static int findClosingQuote(String text, int openQuoteIdx, int end) {
        boolean esc = false;
        for (int i = openQuoteIdx + 1; i < end; i++) {
            char c = text.charAt(i);
            if (esc) {
                esc = false;
            } else if (c == '\\') {
                esc = true;
            } else if (c == '"') {
                return i;
            }
        }
        return -1;
    }

    private static boolean isSnbtKeyChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '-' || c == '+';
    }

    private static String unquoteSnbt(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            return stripFormatCodes(unescapeSnbt(t.substring(1, t.length() - 1))).trim();
        }
        if (t.startsWith("[") || t.startsWith("{")) return "";
        return stripFormatCodes(unescapeSnbt(t)).trim();
    }

    private static String unescapeSnbt(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replace("\\\"", "\"")
                .replace("\\n", " ")
                .replace("\\\\", "\\");
    }

    private static String stripFormatCodes(String s) {
        if (s == null || s.isEmpty()) return "";
        return FORMAT_CODES.matcher(s).replaceAll("").trim();
    }

    private static String resolveFtbLangText(String raw, String fallbackKey, Map<String, String> langMap) {
        String val = raw == null ? "" : raw.trim();
        if (val.startsWith("{") && val.endsWith("}") && val.length() > 2) {
            String refKey = val.substring(1, val.length() - 1).trim().toLowerCase(Locale.ROOT);
            String resolved = langMap.get(refKey);
            if (resolved != null && !resolved.isBlank()) return resolved;
        }
        if (!val.isBlank()) {
            return stripFormatCodes(val);
        }
        if (fallbackKey != null && !fallbackKey.isBlank()) {
            String resolved = langMap.get(fallbackKey.toLowerCase(Locale.ROOT));
            if (resolved != null && !resolved.isBlank()) return resolved;
        }
        return "";
    }

    private static String resolveFtbDescription(
            String extractedArray,
            String rawField,
            String fallbackKey,
            Map<String, String> langMap
    ) {
        String desc = extractedArray == null ? "" : extractedArray.trim();
        if (desc.isEmpty() && rawField != null && !rawField.isBlank()) {
            desc = rawField.trim().startsWith("[") ? joinSnbtQuotedStrings(rawField) : unquoteSnbt(rawField);
        }
        if (!desc.isEmpty()) {
            if (desc.startsWith("{") && desc.endsWith("}") && desc.length() > 2) {
                String refKey = desc.substring(1, desc.length() - 1).trim().toLowerCase(Locale.ROOT);
                String resolved = langMap.get(refKey);
                if (resolved != null && !resolved.isBlank()) return resolved;
            }
            return stripFormatCodes(desc);
        }
        if (fallbackKey != null && !fallbackKey.isBlank()) {
            String resolved = langMap.get(fallbackKey.toLowerCase(Locale.ROOT));
            if (resolved != null && !resolved.isBlank()) return resolved;
        }
        return "";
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

    private static String extractSnbtStringArray(String block, String key) {
        Map<String, String> fields = extractTopLevelSnbtFields(block);
        String raw = fields.get(key);
        if (raw == null) return "";
        if (raw.startsWith("[")) {
            return joinSnbtQuotedStrings(raw);
        }
        return unquoteSnbt(raw);
    }

    private static String joinSnbtQuotedStrings(String slice) {
        List<String> parts = new ArrayList<>();
        Matcher m = SNBT_QUOTED.matcher(slice);
        while (m.find()) {
            String s = stripFormatCodes(unescapeSnbt(m.group(1))).trim();
            if (!s.isEmpty()) parts.add(s);
        }
        return String.join(" ", parts);
    }

    private static Optional<String> matchFirst(Pattern p, String text) {
        Matcher m = p.matcher(text);
        if (m.find()) {
            return Optional.of(stripFormatCodes(m.group(1)));
        }
        return Optional.empty();
    }

    // ---- Better Questing / BQU JSON + QuestLines + .lang Parser ----
    private record BqQuestIdInfo(String primaryId, Set<String> aliases, boolean isRealId) {
        String progressKey(String fallbackId) {
            if (isRealId && !primaryId.isBlank()) return primaryId;
            String fb = fallbackId == null ? "" : fallbackId.trim();
            if (fb.isEmpty() || isNbtCompoundListKey(fb)) {
                return UNRESOLVED_BQ_PREFIX + stripNbtTagSuffix(fb);
            }
            return fb;
        }
    }

    private record PendingBqQuest(
            String displayId,
            Set<String> aliases,
            String fallbackChapter,
            String title,
            String desc,
            List<String> items
    ) {
    }

    private static void parseBetterQuesting(
            Path gameDir,
            Path worldDir,
            List<QuestSummary> out,
            Set<String> chapters,
            Map<String, QuestSummary> defById
    ) {
        List<Path> roots = new ArrayList<>();
        if (gameDir != null) {
            Path cfgBq = gameDir.resolve("config").resolve("betterquesting");
            if (Files.isDirectory(cfgBq) && !Files.isSymbolicLink(cfgBq)) {
                roots.add(cfgBq.toAbsolutePath().normalize());
            }
        }
        if (worldDir != null) {
            Path wBq = worldDir.resolve("betterquesting");
            if (Files.isDirectory(wBq) && !Files.isSymbolicLink(wBq)) {
                Path norm = wBq.toAbsolutePath().normalize();
                if (!roots.contains(norm)) roots.add(norm);
            }
        }
        if (roots.isEmpty()) return;

        Map<String, String> langMap = loadBetterQuestingLang(gameDir, worldDir);
        Map<String, String> questAliasToChapter = new LinkedHashMap<>();
        Map<Path, String> questLineNameByDir = new LinkedHashMap<>();
        Map<Path, List<JsonObject>> pendingLineEntriesByDir = new LinkedHashMap<>();
        List<PendingBqQuest> parsedQuests = new ArrayList<>();
        Set<Path> seenFiles = new LinkedHashSet<>();

        for (Path bqDir : roots) {
            List<Path> jsonFiles = new ArrayList<>();
            for (String singleName : List.of("DefaultQuests.json", "QuestDatabase.json", "QuestLines.json")) {
                Path f = bqDir.resolve(singleName);
                if (Files.isRegularFile(f) && !Files.isSymbolicLink(f)) {
                    jsonFiles.add(f);
                }
            }
            Path splitDir = bqDir.resolve("DefaultQuests");
            if (Files.isDirectory(splitDir) && !Files.isSymbolicLink(splitDir)) {
                try (Stream<Path> walk = Files.walk(splitDir, 5)) {
                    walk.filter(Files::isRegularFile)
                            .filter(p -> !Files.isSymbolicLink(p))
                            .filter(p -> p.toAbsolutePath().normalize().startsWith(bqDir))
                            .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                            .forEach(jsonFiles::add);
                } catch (IOException ignored) {
                }
            }
            jsonFiles.sort(Comparator.comparing(Path::toString));

            for (Path file : jsonFiles) {
                Path normFile = file.toAbsolutePath().normalize();
                if (!seenFiles.add(normFile)) continue;
                try {
                    JsonElement parsed = JsonParser.parseString(Files.readString(normFile, StandardCharsets.UTF_8));
                    if (!parsed.isJsonObject()) continue;
                    JsonObject root = parsed.getAsJsonObject();

                    // Parse quest lines first when present in the same file
                    JsonElement qlEl = getElementByPrefix(root, "questLines");
                    if (qlEl != null) {
                        for (JsonObject lineObj : iterateJsonObjects(qlEl)) {
                            parseBqQuestLineObject(lineObj, langMap, questAliasToChapter);
                        }
                    }

                    // Parse quest database (DefaultQuests.json / QuestDatabase.json)
                    JsonElement dbEl = getElementByPrefix(root, "questDatabase");
                    if (dbEl != null) {
                        if (dbEl.isJsonObject()) {
                            for (Map.Entry<String, JsonElement> entry : dbEl.getAsJsonObject().entrySet()) {
                                if (!entry.getValue().isJsonObject()) continue;
                                parseBqQuestObject(entry.getKey(), "Better Questing", entry.getValue().getAsJsonObject(), langMap, parsedQuests);
                            }
                        } else if (dbEl.isJsonArray()) {
                            JsonArray arr = dbEl.getAsJsonArray();
                            for (int i = 0; i < arr.size(); i++) {
                                if (!arr.get(i).isJsonObject()) continue;
                                parseBqQuestObject(i + ":10", "Better Questing", arr.get(i).getAsJsonObject(), langMap, parsedQuests);
                            }
                        }
                        continue;
                    }

                    String pathLower = normFile.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
                    boolean inQuestLinesDir = pathLower.contains("/questlines/");
                    if (getObjectByPrefix(root, "properties") == null) {
                        // BQU split QuestLines/<LineFolder>/<QuestEntry>.json sibling files hold { idHigh:4, idLow:4 }
                        if (inQuestLinesDir && normFile.getParent() != null) {
                            pendingLineEntriesByDir.computeIfAbsent(normFile.getParent(), k -> new ArrayList<>()).add(root);
                        }
                        continue;
                    }

                    // Split QuestLine file vs split Quest file
                    boolean looksLikeLine = inQuestLinesDir
                            || normFile.getFileName().toString().equalsIgnoreCase("QuestLine.json")
                            || getElementByPrefix(root, "lineID") != null
                            || getLongByPrefix(root, "lineIDHigh").isPresent()
                            || (getElementByPrefix(root, "quests") != null && getElementByPrefix(root, "tasks") == null);
                    if (looksLikeLine) {
                        String lineTitle = parseBqQuestLineObject(root, langMap, questAliasToChapter);
                        if (!lineTitle.isBlank() && inQuestLinesDir && normFile.getParent() != null) {
                            questLineNameByDir.putIfAbsent(normFile.getParent(), lineTitle);
                        }
                    } else {
                        String fallbackChapter = resolveBqFolderChapter(normFile);
                        String stem = normFile.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                        parseBqQuestObject(stem, fallbackChapter, root, langMap, parsedQuests);
                    }
                } catch (Exception ignored) {
                }
            }
        }

        // Resolve sibling QuestLines/<LineFolder>/<QuestEntry>.json entries against their QuestLine.json title
        for (Map.Entry<Path, List<JsonObject>> pending : pendingLineEntriesByDir.entrySet()) {
            Path dir = pending.getKey();
            String lineTitle = null;
            while (dir != null && dir.toString().replace('\\', '/').toLowerCase(Locale.ROOT).contains("/questlines")) {
                lineTitle = questLineNameByDir.get(dir);
                if (lineTitle != null && !lineTitle.isBlank()) break;
                dir = dir.getParent();
            }
            if (lineTitle == null || lineTitle.isBlank()) continue;
            for (JsonObject entry : pending.getValue()) {
                registerQuestLineEntryAliases(entry, lineTitle, questAliasToChapter);
            }
        }

        // Deduplicate quests across config/world files when a real alias matches
        Set<String> seenQuestAliases = new LinkedHashSet<>();
        for (PendingBqQuest pq : parsedQuests) {
            boolean duplicate = false;
            if (!pq.aliases().isEmpty()) {
                for (String alias : pq.aliases()) {
                    if (seenQuestAliases.contains(alias)) {
                        duplicate = true;
                        break;
                    }
                }
            }
            if (duplicate) continue;
            seenQuestAliases.addAll(pq.aliases());

            String chapter = pq.fallbackChapter();
            for (String alias : pq.aliases()) {
                String mappedChapter = questAliasToChapter.get(alias);
                if (mappedChapter != null && !mappedChapter.isBlank()) {
                    chapter = mappedChapter;
                    break;
                }
            }
            if (chapter.isBlank()) chapter = "Better Questing";
            chapters.add(chapter);

            QuestSummary qs = new QuestSummary("Better Questing", chapter, pq.displayId(), pq.title(), pq.desc(), pq.items());
            out.add(qs);
            if (defById != null) {
                for (String alias : pq.aliases()) {
                    defById.putIfAbsent(alias, qs);
                }
            }
        }
    }

    private static String parseBqQuestLineObject(
            JsonObject lineObj,
            Map<String, String> langMap,
            Map<String, String> questAliasToChapter
    ) {
        String rawName = "";
        JsonObject props = getObjectByPrefix(lineObj, "properties");
        if (props != null) {
            JsonObject bq = getObjectByPrefix(props, "betterquesting");
            if (bq != null) {
                rawName = getStringByPrefix(bq, "name");
            }
        }
        String lineTitle = resolveBqLangText(rawName, langMap);
        if (lineTitle.isBlank()) return "";

        JsonElement questsEl = getElementByPrefix(lineObj, "quests");
        if (questsEl != null) {
            for (JsonObject entry : iterateJsonObjects(questsEl)) {
                registerQuestLineEntryAliases(entry, lineTitle, questAliasToChapter);
            }
        }
        return lineTitle;
    }

    private static void registerQuestLineEntryAliases(
            JsonObject entry,
            String lineTitle,
            Map<String, String> questAliasToChapter
    ) {
        BqQuestIdInfo idInfo = extractBqQuestId(entry, "");
        for (String alias : idInfo.aliases()) {
            questAliasToChapter.putIfAbsent(alias, lineTitle);
        }
        BqQuestIdInfo altId = extractBqQuestIdByBaseKey(entry, "id");
        for (String alias : altId.aliases()) {
            questAliasToChapter.putIfAbsent(alias, lineTitle);
        }
    }

    private static void parseBqQuestObject(
            String fallbackId,
            String fallbackChapter,
            JsonObject qObj,
            Map<String, String> langMap,
            List<PendingBqQuest> out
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

        BqQuestIdInfo idInfo = extractBqQuestId(qObj, fallbackId);
        String displayId;
        if (idInfo.isRealId() && !idInfo.primaryId().isBlank()) {
            displayId = idInfo.primaryId();
        } else if (fallbackId != null && !fallbackId.isBlank() && !isNbtCompoundListKey(fallbackId)) {
            displayId = fallbackId;
        } else {
            displayId = SYNTHETIC_BQ_DEF_PREFIX + stripNbtTagSuffix(fallbackId);
        }

        if (!title.isBlank() || !desc.isBlank() || !items.isEmpty()) {
            out.add(new PendingBqQuest(displayId, idInfo.aliases(), fallbackChapter, title, desc, new ArrayList<>(items)));
        }
    }

    private static BqQuestIdInfo extractBqQuestId(JsonObject obj, String fallbackId) {
        BqQuestIdInfo byQuestId = extractBqQuestIdByBaseKey(obj, "questID");
        Set<String> aliases = new LinkedHashSet<>(byQuestId.aliases());
        String primary = byQuestId.primaryId();
        boolean isReal = byQuestId.isRealId();

        String intId = getStringByPrefix(obj, "integerID");
        if (!intId.isEmpty() && !isNbtCompoundListKey(intId)) {
            aliases.add(intId.toLowerCase(Locale.ROOT));
            if (!isReal) {
                primary = intId;
                isReal = true;
            }
        }

        if (!isReal && fallbackId != null && !fallbackId.isBlank() && !isNbtCompoundListKey(fallbackId)) {
            String fb = fallbackId.trim();
            primary = fb;
            isReal = true;
            addIdAliases(fb, aliases);
        }
        return new BqQuestIdInfo(primary, aliases, isReal);
    }

    private static BqQuestIdInfo extractBqQuestIdByBaseKey(JsonObject obj, String baseKey) {
        Set<String> aliases = new LinkedHashSet<>();
        String primary = "";
        boolean isReal = false;

        Optional<Long> high = getLongByPrefix(obj, baseKey + "High");
        Optional<Long> low = getLongByPrefix(obj, baseKey + "Low");
        if (high.isPresent() && low.isPresent()) {
            String uuidStr = new UUID(high.get(), low.get()).toString().toLowerCase(Locale.ROOT);
            primary = uuidStr;
            isReal = true;
            aliases.add(uuidStr);
            aliases.add(uuidStr.replace("-", ""));
        }

        String raw = getStringByPrefix(obj, baseKey);
        if (!raw.isEmpty() && !isNbtCompoundListKey(raw)) {
            String decoded = tryDecodeBase64Uuid(raw);
            if (!decoded.isEmpty()) {
                if (!isReal) {
                    primary = BASE64_UUID_PADDED.matcher(raw).matches() ? decoded : raw;
                    isReal = true;
                }
                aliases.add(decoded);
                aliases.add(decoded.replace("-", ""));
                aliases.add(raw.toLowerCase(Locale.ROOT));
            } else {
                if (!isReal) {
                    primary = raw;
                    isReal = true;
                }
                addIdAliases(raw, aliases);
            }
        }

        return new BqQuestIdInfo(primary, aliases, isReal);
    }

    private static void addIdAliases(String raw, Set<String> aliases) {
        if (raw == null || raw.isBlank() || isNbtCompoundListKey(raw)) return;
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        aliases.add(lower);
        String decoded = tryDecodeBase64Uuid(trimmed);
        if (!decoded.isEmpty()) {
            aliases.add(decoded);
            aliases.add(decoded.replace("-", ""));
        } else if (UUID_DASHED.matcher(lower).matches()) {
            aliases.add(lower.replace("-", ""));
        } else if (UUID_HEX.matcher(lower).matches()) {
            aliases.add(formatHexAsUuid(lower));
        }
    }

    private static String resolveBqFolderChapter(Path questFile) {
        Path parent = questFile.getParent();
        if (parent == null || parent.getFileName() == null) return "Better Questing";
        String name = parent.getFileName().toString().trim();
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.isEmpty() || lower.equals("quests") || lower.equals("defaultquests")
                || lower.equals("betterquesting") || lower.equals("noquestline")) {
            return "Better Questing";
        }
        return name;
    }

    private static Map<String, String> loadBetterQuestingLang(Path gameDir, Path worldDir) {
        Map<String, String> lang = new LinkedHashMap<>();
        List<Path[]> searchRoots = new ArrayList<>();
        if (gameDir != null) {
            Path normGame = gameDir.toAbsolutePath().normalize();
            searchRoots.add(new Path[]{normGame, normGame.resolve("config").resolve("betterquesting").resolve("resources")});
            searchRoots.add(new Path[]{normGame, normGame.resolve("config").resolve("betterquesting").resolve("lang")});
            searchRoots.add(new Path[]{normGame, normGame.resolve("config").resolve("betterquesting").resolve("DefaultQuests").resolve("lang")});
            searchRoots.add(new Path[]{normGame, normGame.resolve("resources")});
            searchRoots.add(new Path[]{normGame, normGame.resolve("kubejs").resolve("assets")});
        }
        if (worldDir != null) {
            Path normWorld = worldDir.toAbsolutePath().normalize();
            searchRoots.add(new Path[]{normWorld, normWorld.resolve("betterquesting").resolve("lang")});
        }

        List<Path> preferred = new ArrayList<>();
        List<Path> fallback = new ArrayList<>();
        for (Path[] pair : searchRoots) {
            Path sandboxRoot = pair[0];
            Path dir = pair[1];
            if (!Files.isDirectory(dir) || Files.isSymbolicLink(dir)) continue;
            if (!dir.toAbsolutePath().normalize().startsWith(sandboxRoot)) continue;
            try (Stream<Path> walk = Files.walk(dir, 4)) {
                List<Path> found = walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> p.toAbsolutePath().normalize().startsWith(sandboxRoot))
                        .filter(p -> {
                            String fn = p.getFileName().toString().toLowerCase(Locale.ROOT);
                            return fn.endsWith(".lang") || fn.endsWith(".json");
                        })
                        .sorted(Comparator.comparing(Path::toString))
                        .toList();
                for (Path f : found) {
                    String fn = f.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (fn.equals("en_us.lang") || fn.equals("en_us.json")) {
                        preferred.add(f);
                    } else if (fn.endsWith(".lang")) {
                        fallback.add(f);
                    }
                }
            } catch (IOException ignored) {
            }
        }
        for (Path f : preferred) loadLangFile(f, lang);
        if (lang.isEmpty()) {
            for (Path f : fallback) loadLangFile(f, lang);
        }
        return lang;
    }

    private static void loadLangFile(Path file, Map<String, String> lang) {
        try {
            String fn = file.getFileName().toString().toLowerCase(Locale.ROOT);
            String text = Files.readString(file, StandardCharsets.UTF_8);
            if (fn.endsWith(".json")) {
                JsonElement el = JsonParser.parseString(text);
                if (!el.isJsonObject()) return;
                for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                    if (e.getValue().isJsonPrimitive()) {
                        String val = stripFormatCodes(e.getValue().getAsString().replace("\\n", " ")).trim();
                        if (!val.isEmpty()) {
                            lang.putIfAbsent(e.getKey().trim().toLowerCase(Locale.ROOT), val);
                        }
                    }
                }
            } else {
                for (String rawLine : text.split("\\r?\\n")) {
                    String line = rawLine.trim();
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    String key = line.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                    String val = stripFormatCodes(line.substring(eq + 1).replace("\\n", " ")).trim();
                    if (!key.isEmpty() && !val.isEmpty()) {
                        lang.putIfAbsent(key, val);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static String resolveBqLangText(String raw, Map<String, String> langMap) {
        if (raw == null || raw.isBlank()) return "";
        String trimmed = raw.trim();
        if (langMap != null && !langMap.isEmpty()) {
            String exact = langMap.get(trimmed.toLowerCase(Locale.ROOT));
            if (exact != null && !exact.isBlank()) return exact;
        }
        return stripFormatCodes(trimmed.replace("\\n", " "));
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

    private static List<JsonObject> iterateJsonObjects(JsonElement container) {
        List<JsonObject> list = new ArrayList<>();
        if (container == null || container.isJsonNull()) return list;
        if (container.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : container.getAsJsonObject().entrySet()) {
                if (e.getValue().isJsonObject()) list.add(e.getValue().getAsJsonObject());
            }
        } else if (container.isJsonArray()) {
            for (JsonElement e : container.getAsJsonArray()) {
                if (e.isJsonObject()) list.add(e.getAsJsonObject());
            }
        }
        return list;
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
        if (el != null && el.isJsonPrimitive()) {
            return el.getAsString().trim();
        }
        return "";
    }

    private static Optional<Long> getLongByPrefix(JsonObject obj, String prefix) {
        JsonElement el = getElementByPrefix(obj, prefix);
        if (el == null || !el.isJsonPrimitive()) return Optional.empty();
        try {
            return Optional.of(el.getAsLong());
        } catch (NumberFormatException ignored) {
            try {
                String s = el.getAsString().trim().replaceFirst("[Ll]$", "");
                return Optional.of(Long.parseLong(s));
            } catch (NumberFormatException ignored2) {
                return Optional.empty();
            }
        }
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v.trim();
        }
        return "";
    }
}
