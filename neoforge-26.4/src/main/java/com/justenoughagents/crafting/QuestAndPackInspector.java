package com.justenoughagents.crafting;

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
 * 2. FTB Quests chapters (`config/ftbquests/quests/chapters/**.snbt`)
 * 3. Better Questing quest databases (`config/betterquesting/DefaultQuests.json` and `DefaultQuests/**.json`)
 *
 * Zero hard mod dependencies — degrades cleanly when a quest mod is not installed.
 */
public final class QuestAndPackInspector {
    private static final Pattern SNBT_TITLE = Pattern.compile("(?m)^\\s*title\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_SUBTITLE = Pattern.compile("(?m)^\\s*subtitle\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_ITEM = Pattern.compile("item\\s*:\\s*\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"");
    private static final Pattern SNBT_ITEM_OBJ_START = Pattern.compile("\\bitem\\s*:\\s*\\{");
    private static final Pattern SNBT_ID = Pattern.compile("(?m)^\\s*id\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_INLINE_ID = Pattern.compile("\\bid\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_QUOTED = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_UUID_FIELD = Pattern.compile("(?m)^\\s*uuid\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_NAME_FIELD = Pattern.compile("(?m)^\\s*name\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_PLAYER_NAME_FIELD = Pattern.compile("(?m)^\\s*player_name\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNBT_FTBTEAMS_DISPLAY_NAME = Pattern.compile("\"ftbteams:display_name\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SNBT_ENTRY_KEY = Pattern.compile("(?m)^\\s*(?:\"([^\"]+)\"|([A-Za-z0-9_-]+))\\s*:\\s*([^\\r\\n]+)");
    private static final Pattern SNBT_TEAM_ID = Pattern.compile("(?m)^\\s*(?:id|team_id)\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern NBT_LIST_ENTRY_KEY = Pattern.compile("^\\d+:(?:[1-9]|1[0-2])$");
    private static final Pattern UUID_HEX_32 = Pattern.compile("^[0-9a-f]{32}$");
    private static final Pattern BASE64_UUID_16 = Pattern.compile("^[A-Za-z0-9+/_-]{22}(?:==)?$");
    private static final Pattern FILENAME_B64_SUFFIX = Pattern.compile("^(?:.+?)-([A-Za-z0-9_-]{22}(?:==)?)$");
    private static final long MAX_LANG_FILE_BYTES = 16L * 1024 * 1024;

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
     *   with `NameCache.json` and `usercache.json` player name<->UUID lookup.
     * Enriches quest IDs with chapter/title metadata from `config/ftbquests` (including `lang/en_us.snbt`)
     * and `config/betterquesting` (including split `DefaultQuests/Quests/**`, `QuestLines/**`, and `.lang` files).
     */
    public static String inspectCompletedQuests(
            Path gameDir,
            Path worldDir,
            String playerNameOrUuid,
            String query,
            String status,
            int limit
    ) {
        return inspectCompletedQuests(gameDir, worldDir, playerNameOrUuid, null, query, status, limit);
    }

    /**
     * Same as {@link #inspectCompletedQuests(Path, Path, String, String, String, int)}, also accepting
     * a live {@code playerNameHint} (e.g. {@code player.getName().getString()}) so the player's actual
     * username is always displayed instead of a bare UUID.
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
        String cleanHint = sanitizePlayerNameHint(playerNameHint);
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
        Map<String, QuestSummary> defByRawKey = new LinkedHashMap<>();
        if (gameDir != null) {
            parseFtbQuests(gameDir, allDefs, chapters, taskToQuestId);
            parseBetterQuesting(gameDir, allDefs, chapters, defById, defByRawKey);
        }
        // Fallback/enrichment: Better Questing live DB & QuestLines stored directly under <worldDir>/betterquesting/
        parseBetterQuestingFromDir(normWorld.resolve("betterquesting"), normWorld, gameDir, allDefs, chapters, defById, defByRawKey, true);
        for (QuestSummary qs : allDefs) {
            if (!isNbtListEntryKey(qs.id())) {
                defById.putIfAbsent(qs.id().toLowerCase(Locale.ROOT), qs);
            }
        }

        // Load player name <-> UUID mappings (live hint takes highest priority)
        Map<String, String> nameToUuid = new LinkedHashMap<>();
        Map<String, String> uuidToName = new LinkedHashMap<>();
        String reqNorm = normalizeUuidKey(requestedPlayer);
        if (!cleanHint.isEmpty() && isUuidLike(reqNorm)) {
            uuidToName.putIfAbsent(reqNorm, cleanHint);
            nameToUuid.putIfAbsent(cleanHint.toLowerCase(Locale.ROOT), reqNorm);
        }
        loadBqNameCache(normWorld.resolve("betterquesting").resolve("NameCache.json"), normWorld, nameToUuid, uuidToName);
        if (gameDir != null) {
            Path normGame = gameDir.toAbsolutePath().normalize();
            loadBqNameCache(normGame.resolve("config").resolve("betterquesting").resolve("NameCache.json"), normGame, nameToUuid, uuidToName);
            loadUserCache(normGame.resolve("usercache.json"), nameToUuid, uuidToName);
        }
        loadUserCache(normWorld.resolve("usercache.json"), nameToUuid, uuidToName);
        if (normWorld.getParent() != null) loadUserCache(normWorld.getParent().resolve("usercache.json"), nameToUuid, uuidToName);
        if (normWorld.getParent() != null && normWorld.getParent().getParent() != null) {
            loadUserCache(normWorld.getParent().getParent().resolve("usercache.json"), nameToUuid, uuidToName);
        }

        // Collect completed / in-progress progress records from both FTB Quests and Better Questing
        List<PlayerQuestProgress> progressRecords = new ArrayList<>();
        collectFtbQuestProgress(normWorld, requestedPlayer, nameToUuid, uuidToName, taskToQuestId, defById, progressRecords);
        collectBetterQuestingProgress(normWorld, requestedPlayer, nameToUuid, uuidToName, defById, defByRawKey, progressRecords);

        if (progressRecords.isEmpty()) {
            boolean hasAnyProgressDir = Files.isDirectory(normWorld.resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("data").resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("serverconfig").resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("betterquesting"));
            if (!hasAnyProgressDir) {
                return "No quest progress files found in this world (checked ftbquests/, data/ftbquests/, serverconfig/ftbquests/, betterquesting/).";
            }
            if (!requestedPlayer.isEmpty()) {
                String resolvedName = !cleanHint.isEmpty() ? cleanHint : uuidToName.getOrDefault(reqNorm, "");
                String who = !resolvedName.isEmpty() && isUuidLike(reqNorm)
                        ? formatPlayerLabel(resolvedName, requestedPlayer)
                        : requestedPlayer;
                return "No quest progress matched player '" + who + "' in this world.";
            }
            return "Quest progress folders exist, but no player completion entries were found yet.";
        }

        StringBuilder sb = new StringBuilder();
        int totalDefs = allDefs.size();
        for (PlayerQuestProgress rec : progressRecords) {
            sb.append("=== ").append(rec.source()).append(" Progress: ").append(rec.label()).append(" ===\n");
            sb.append("Completed: ").append(rec.completedItems().size());
            if (totalDefs > 0) {
                double pct = (rec.completedItems().size() * 100.0) / totalDefs;
                sb.append(" / ").append(totalDefs).append(String.format(Locale.ROOT, " (%.1f%%)", pct));
            }
            sb.append(" | In Progress: ").append(rec.inProgressItems().size()).append("\n");

            if (mode.equals("completed") || mode.equals("all")) {
                appendProgressSection(sb, "Completed Quests", rec.completedItems(), defById, defByRawKey, q, maxResults);
            }
            if (mode.equals("in_progress") || mode.equals("all")) {
                appendProgressSection(sb, "In-Progress Quests", rec.inProgressItems(), defById, defByRawKey, q, maxResults);
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    private record BqResolvedId(String canonicalId, List<String> aliases, boolean isFallbackRawKey) {
    }

    private record ProgressEntry(String id, List<String> aliases, boolean isFallbackRawKey) {
        static ProgressEntry simple(String id) {
            String clean = id == null ? "" : id.trim();
            return new ProgressEntry(clean, clean.isEmpty() ? List.of() : List.of(clean.toLowerCase(Locale.ROOT)), isNbtListEntryKey(clean));
        }

        static ProgressEntry fromBq(BqResolvedId resolved) {
            return new ProgressEntry(resolved.canonicalId(), resolved.aliases(), resolved.isFallbackRawKey());
        }
    }

    private record PlayerQuestProgress(
            String source,
            String label,
            List<ProgressEntry> completedItems,
            List<ProgressEntry> inProgressItems
    ) {
    }

    private static QuestSummary resolveDefForEntry(
            ProgressEntry entry,
            Map<String, QuestSummary> defById,
            Map<String, QuestSummary> defByRawKey
    ) {
        if (entry == null) return null;
        for (String alias : entry.aliases()) {
            QuestSummary hit = defById.get(alias);
            if (hit != null) return hit;
        }
        if (!entry.id().isEmpty() && !isNbtListEntryKey(entry.id())) {
            QuestSummary hit = defById.get(entry.id().toLowerCase(Locale.ROOT));
            if (hit != null) return hit;
        }
        if (entry.isFallbackRawKey()) {
            for (String alias : entry.aliases()) {
                QuestSummary hit = defByRawKey.get(alias);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static void appendProgressSection(
            StringBuilder sb,
            String heading,
            List<ProgressEntry> entries,
            Map<String, QuestSummary> defById,
            Map<String, QuestSummary> defByRawKey,
            String q,
            int maxResults
    ) {
        if (entries.isEmpty()) {
            sb.append(heading).append(": (none)\n");
            return;
        }
        List<String> lines = new ArrayList<>();
        int matchedTotal = 0;
        for (ProgressEntry entry : entries) {
            QuestSummary def = resolveDefForEntry(entry, defById, defByRawKey);
            String id = entry.id();
            boolean rawKeyOnly = isNbtListEntryKey(id);
            String chapter = def != null ? def.chapter() : "Unknown";
            String title;
            if (def != null && !def.title().isBlank()) {
                title = def.title();
            } else if (def != null && !def.id().isBlank() && !isNbtListEntryKey(def.id())) {
                title = def.id();
            } else if (rawKeyOnly) {
                title = "Unresolved Better Questing entry (quest metadata not found; raw list index omitted)";
            } else {
                title = id;
            }
            String itemsStr = (def != null && !def.items().isEmpty())
                    ? String.join(", ", def.items().subList(0, Math.min(3, def.items().size())))
                    : "";
            if (!q.isEmpty()) {
                boolean hit = (!rawKeyOnly && id.toLowerCase(Locale.ROOT).contains(q))
                        || chapter.toLowerCase(Locale.ROOT).contains(q)
                        || title.toLowerCase(Locale.ROOT).contains(q)
                        || (def != null && def.items().stream().anyMatch(it -> it.toLowerCase(Locale.ROOT).contains(q)));
                if (!hit) continue;
            }
            matchedTotal++;
            if (lines.size() < maxResults) {
                StringBuilder row = new StringBuilder();
                row.append(" - [").append(chapter).append("] ").append(title);
                String displayId = !rawKeyOnly ? id : (def != null && !isNbtListEntryKey(def.id()) ? def.id() : "");
                if (!displayId.isEmpty()) {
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
        // Expand with FTB Teams party/team UUIDs (and names) if present
        Map<String, Set<String>> playerToTeamUuids = loadFtbTeamsMapping(worldDir, uuidToName);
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
                    Set<String> embeddedPlayerUuids = extractSectionKeys(text, "player_data");
                    if (fileName.isEmpty()) {
                        String cached = uuidToName.get(normFileUuid);
                        if (cached != null) fileName = cached;
                    }
                    if (fileName.isEmpty()) {
                        for (String eu : embeddedPlayerUuids) {
                            String cached = uuidToName.get(normalizeUuidKey(eu));
                            if (cached != null && !cached.isEmpty()) {
                                fileName = cached;
                                break;
                            }
                        }
                    }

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
                        List<ProgressEntry> compList = new ArrayList<>();
                        for (String cid : completed) compList.add(ProgressEntry.simple(cid));
                        List<ProgressEntry> progList = new ArrayList<>();
                        for (String pid : inProgress) progList.add(ProgressEntry.simple(pid));
                        String label = formatPlayerLabel(fileName, fileUuid);
                        out.add(new PlayerQuestProgress("FTB Quests", label, compList, progList));
                    }
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static Map<String, Set<String>> loadFtbTeamsMapping(Path worldDir, Map<String, String> uuidToName) {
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
                        String teamName = matchFirst(SNBT_PLAYER_NAME_FIELD, text)
                                .or(() -> matchFirst(SNBT_NAME_FIELD, text))
                                .or(() -> matchFirst(SNBT_FTBTEAMS_DISPLAY_NAME, text))
                                .orElse("");
                        if (!teamName.isEmpty()) {
                            String cleanName = unescapeSnbtString(teamName);
                            if (!teamId.isEmpty()) uuidToName.putIfAbsent(teamId, cleanName);
                            if (!stemKey.isEmpty() && f.toString().toLowerCase(Locale.ROOT).contains("player")) {
                                uuidToName.putIfAbsent(stemKey, cleanName);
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
            Map<String, QuestSummary> defByRawKey,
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
        files.sort(Comparator.comparing(p -> p.toString()));

        Set<String> targetUuids = resolveTargetUuidKeys(requestedPlayer, nameToUuid);
        Map<String, List<ProgressEntry>> completedByUuid = new LinkedHashMap<>();
        Map<String, List<ProgressEntry>> inProgressByUuid = new LinkedHashMap<>();

        for (Path file : files) {
            try {
                JsonElement el = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
                if (!el.isJsonObject()) continue;
                JsonObject root = el.getAsJsonObject();
                JsonElement qpEl = getElementByPrefixIgnoreCase(root, "questProgress");
                if (qpEl != null && qpEl.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> entry : qpEl.getAsJsonObject().entrySet()) {
                        if (!entry.getValue().isJsonObject()) continue;
                        parseBqQuestProgressEntry(entry.getKey(), entry.getValue().getAsJsonObject(), completedByUuid, inProgressByUuid);
                    }
                } else if (qpEl != null && qpEl.isJsonArray()) {
                    int idx = 0;
                    for (JsonElement item : qpEl.getAsJsonArray()) {
                        if (item.isJsonObject()) {
                            parseBqQuestProgressEntry(idx + ":10", item.getAsJsonObject(), completedByUuid, inProgressByUuid);
                        }
                        idx++;
                    }
                } else {
                    String stem = file.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                    parseBqQuestProgressEntry(stem, root, completedByUuid, inProgressByUuid);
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
            List<ProgressEntry> comp = dedupeProgressEntries(completedByUuid.getOrDefault(normUuid, List.of()), defById, defByRawKey);
            List<ProgressEntry> rawProg = dedupeProgressEntries(inProgressByUuid.getOrDefault(normUuid, List.of()), defById, defByRawKey);
            List<ProgressEntry> prog = removeMatchingProgressEntries(rawProg, comp, defById, defByRawKey);
            String label = formatPlayerLabel(displayName, normUuid);
            out.add(new PlayerQuestProgress("Better Questing", label, comp, prog));
        }
    }

    private static List<ProgressEntry> dedupeProgressEntries(
            List<ProgressEntry> entries,
            Map<String, QuestSummary> defById,
            Map<String, QuestSummary> defByRawKey
    ) {
        Map<String, ProgressEntry> out = new LinkedHashMap<>();
        for (ProgressEntry entry : entries) {
            String key = canonicalProgressKey(entry, defById, defByRawKey);
            out.putIfAbsent(key, entry);
        }
        return new ArrayList<>(out.values());
    }

    private static List<ProgressEntry> removeMatchingProgressEntries(
            List<ProgressEntry> candidates,
            List<ProgressEntry> completed,
            Map<String, QuestSummary> defById,
            Map<String, QuestSummary> defByRawKey
    ) {
        Set<String> completedKeys = new LinkedHashSet<>();
        for (ProgressEntry c : completed) {
            completedKeys.add(canonicalProgressKey(c, defById, defByRawKey));
            completedKeys.addAll(c.aliases());
        }
        List<ProgressEntry> filtered = new ArrayList<>();
        for (ProgressEntry entry : candidates) {
            String key = canonicalProgressKey(entry, defById, defByRawKey);
            if (completedKeys.contains(key)) continue;
            boolean aliasHit = false;
            if (!entry.isFallbackRawKey()) {
                for (String a : entry.aliases()) {
                    if (completedKeys.contains(a)) {
                        aliasHit = true;
                        break;
                    }
                }
            }
            if (!aliasHit) filtered.add(entry);
        }
        return filtered;
    }

    private static String canonicalProgressKey(
            ProgressEntry entry,
            Map<String, QuestSummary> defById,
            Map<String, QuestSummary> defByRawKey
    ) {
        QuestSummary def = resolveDefForEntry(entry, defById, defByRawKey);
        if (def != null) {
            return "def:" + def.source() + ":" + def.chapter() + ":" + def.id() + ":" + def.title();
        }
        if (entry.isFallbackRawKey()) {
            return "raw:" + entry.id().toLowerCase(Locale.ROOT);
        }
        return "id:" + entry.id().toLowerCase(Locale.ROOT);
    }

    private static void parseBqQuestProgressEntry(
            String fallbackId,
            JsonObject obj,
            Map<String, List<ProgressEntry>> completedByUuid,
            Map<String, List<ProgressEntry>> inProgressByUuid
    ) {
        BqResolvedId resolved = resolveBqQuestId(obj, fallbackId, "questID");
        ProgressEntry entry = ProgressEntry.fromBq(resolved);

        // Format A: completed:9 -> { "0:10": { "uuid:8": "...", "timestamp:4": ... } } or array
        JsonElement completedEl = getElementByPrefixIgnoreCase(obj, "completed");
        if (completedEl != null && completedEl.isJsonObject()) {
            for (Map.Entry<String, JsonElement> ce : completedEl.getAsJsonObject().entrySet()) {
                if (!ce.getValue().isJsonObject()) continue;
                String uuid = getStringByPrefixIgnoreCase(ce.getValue().getAsJsonObject(), "uuid");
                String key = normalizeUuidKey(uuid);
                if (!key.isEmpty()) {
                    completedByUuid.computeIfAbsent(key, k -> new ArrayList<>()).add(entry);
                }
            }
        } else if (completedEl != null && completedEl.isJsonArray()) {
            for (JsonElement ce : completedEl.getAsJsonArray()) {
                if (!ce.isJsonObject()) continue;
                String uuid = getStringByPrefixIgnoreCase(ce.getAsJsonObject(), "uuid");
                String key = normalizeUuidKey(uuid);
                if (!key.isEmpty()) {
                    completedByUuid.computeIfAbsent(key, k -> new ArrayList<>()).add(entry);
                }
            }
        }
        // Format B: progress:9 -> { "<uuid>": { "completed:1": 1 } }
        JsonObject progressObj = getObjectByPrefixIgnoreCase(obj, "progress");
        if (progressObj != null) {
            for (Map.Entry<String, JsonElement> pe : progressObj.entrySet()) {
                if (!pe.getValue().isJsonObject()) continue;
                String key = normalizeUuidKey(pe.getKey());
                if (key.isEmpty()) continue;
                String flag = getStringByPrefixIgnoreCase(pe.getValue().getAsJsonObject(), "completed");
                if ("1".equals(flag) || "true".equalsIgnoreCase(flag)) {
                    completedByUuid.computeIfAbsent(key, k -> new ArrayList<>()).add(entry);
                } else {
                    inProgressByUuid.computeIfAbsent(key, k -> new ArrayList<>()).add(entry);
                }
            }
        }
        // Task-level progress (completeUsers / userProgress)
        JsonElement tasksEl = getElementByPrefixIgnoreCase(obj, "tasks");
        if (tasksEl != null) {
            List<JsonObject> taskObjs = collectChildObjects(tasksEl);
            for (JsonObject task : taskObjs) {
                JsonElement completeUsers = getElementByPrefixIgnoreCase(task, "completeUsers");
                if (completeUsers != null && completeUsers.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> ue : completeUsers.getAsJsonObject().entrySet()) {
                        if (ue.getValue().isJsonPrimitive()) {
                            String key = normalizeUuidKey(ue.getValue().getAsString());
                            if (!key.isEmpty()) {
                                inProgressByUuid.computeIfAbsent(key, k -> new ArrayList<>()).add(entry);
                            }
                        }
                    }
                } else if (completeUsers != null && completeUsers.isJsonArray()) {
                    for (JsonElement ue : completeUsers.getAsJsonArray()) {
                        if (ue.isJsonPrimitive()) {
                            String key = normalizeUuidKey(ue.getAsString());
                            if (!key.isEmpty()) {
                                inProgressByUuid.computeIfAbsent(key, k -> new ArrayList<>()).add(entry);
                            }
                        }
                    }
                }
                JsonElement userProg = getElementByPrefixIgnoreCase(task, "userProgress");
                for (JsonObject upObj : collectChildObjects(userProg)) {
                    String uuid = getStringByPrefixIgnoreCase(upObj, "uuid");
                    String key = normalizeUuidKey(uuid);
                    if (!key.isEmpty()) {
                        inProgressByUuid.computeIfAbsent(key, k -> new ArrayList<>()).add(entry);
                    }
                }
            }
        }
    }

    private static void loadBqNameCache(Path file, Path allowedRoot, Map<String, String> nameToUuid, Map<String, String> uuidToName) {
        if (file == null || !Files.isRegularFile(file) || Files.isSymbolicLink(file)) return;
        Path norm = file.toAbsolutePath().normalize();
        if (allowedRoot != null && !norm.startsWith(allowedRoot)) return;
        try {
            JsonElement el = JsonParser.parseString(Files.readString(norm, StandardCharsets.UTF_8));
            if (el.isJsonObject()) {
                JsonObject root = el.getAsJsonObject();
                JsonElement cacheEl = getElementByPrefixIgnoreCase(root, "nameCache");
                if (cacheEl != null) {
                    for (JsonObject entry : collectChildObjects(cacheEl)) {
                        addNameUuidEntry(entry, nameToUuid, uuidToName);
                    }
                } else {
                    for (JsonObject entry : collectChildObjects(root)) {
                        addNameUuidEntry(entry, nameToUuid, uuidToName);
                    }
                }
            } else if (el.isJsonArray()) {
                for (JsonObject entry : collectChildObjects(el)) {
                    addNameUuidEntry(entry, nameToUuid, uuidToName);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void addNameUuidEntry(JsonObject entry, Map<String, String> nameToUuid, Map<String, String> uuidToName) {
        String uuid = normalizeUuidKey(getStringByPrefixIgnoreCase(entry, "uuid"));
        String name = getStringByPrefixIgnoreCase(entry, "name").trim();
        if (!name.isEmpty() && !uuid.isEmpty()) {
            nameToUuid.putIfAbsent(name.toLowerCase(Locale.ROOT), uuid);
            uuidToName.putIfAbsent(uuid, name);
        }
    }

    private static String sanitizePlayerNameHint(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) return "";
        if (trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\")) return "";
        if (isUuidLike(normalizeUuidKey(trimmed))) return "";
        return trimmed.replaceAll("[\\r\\n\\t]", " ").trim();
    }

    private static String formatPlayerLabel(String displayName, String uuid) {
        String name = displayName == null ? "" : displayName.trim();
        String id = uuid == null ? "" : uuid.trim();
        if (!name.isEmpty()) {
            if (!id.isEmpty() && !id.equalsIgnoreCase(name)) {
                return name + " [" + id + "]";
            }
            return name;
        }
        return id;
    }

    private static boolean isUuidLike(String normalized) {
        return normalized != null && UUID_HEX_32.matcher(normalized).matches();
    }

    private static boolean isNbtListEntryKey(String key) {
        return key != null && NBT_LIST_ENTRY_KEY.matcher(key.trim()).matches();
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
        Path chaptersDir = normGame.resolve("config").resolve("ftbquests").resolve("quests").resolve("chapters");
        if (!Files.isDirectory(chaptersDir) || Files.isSymbolicLink(chaptersDir)) return;

        Map<String, String> ftbLang = loadFtbQuestLang(normGame);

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
                int questsIdx = text.indexOf("quests:");
                String header = questsIdx > 0 ? text.substring(0, questsIdx) : text;
                String trimmedHeader = header.trim();
                if (trimmedHeader.startsWith("{") && findMatchingBrace(trimmedHeader, 0) < 0) {
                    header = trimmedHeader.substring(1);
                }
                String chapterId = extractSnbtTopLevelString(header, "id");
                String rawChapterTitle = extractSnbtTopLevelString(header, "title");
                if (rawChapterTitle.isEmpty()) {
                    rawChapterTitle = matchFirst(SNBT_TITLE, header).orElse("");
                }
                String chapterTitle = resolveFtbText(rawChapterTitle, ftbLang);
                if (chapterTitle.isBlank() && !chapterId.isEmpty()) {
                    chapterTitle = ftbLang.getOrDefault("chapter." + chapterId.toLowerCase(Locale.ROOT) + ".title", "");
                }
                if (chapterTitle.isBlank()) chapterTitle = fallbackChapter;
                chapterTitle = cleanQuestText(chapterTitle);
                chapters.add(chapterTitle);

                if (questsIdx < 0) continue;
                int arrStart = text.indexOf('[', questsIdx);
                if (arrStart < 0) continue;

                List<String> questBlocks = extractTopLevelBraceBlocks(text, arrStart + 1);
                for (String qb : questBlocks) {
                    String qId = extractSnbtTopLevelString(qb, "id");
                    if (qId.isEmpty()) qId = "quest";
                    String qIdLower = qId.toLowerCase(Locale.ROOT);

                    String qTitle = resolveFtbText(extractSnbtTopLevelString(qb, "title"), ftbLang);
                    if (qTitle.isBlank()) {
                        qTitle = ftbLang.getOrDefault("quest." + qIdLower + ".title", "");
                    }

                    String qSub = resolveFtbText(extractSnbtTopLevelString(qb, "subtitle"), ftbLang);
                    if (qSub.isBlank()) {
                        qSub = ftbLang.getOrDefault("quest." + qIdLower + ".quest_subtitle",
                                ftbLang.getOrDefault("quest." + qIdLower + ".subtitle", ""));
                    }

                    String qDesc = extractSnbtTopLevelStringArray(qb, "description", ftbLang);
                    if (qDesc.isBlank()) {
                        qDesc = ftbLang.getOrDefault("quest." + qIdLower + ".quest_desc",
                                ftbLang.getOrDefault("quest." + qIdLower + ".description",
                                        ftbLang.getOrDefault("quest." + qIdLower + ".desc", "")));
                    }
                    if (!qSub.isBlank()) {
                        qDesc = qDesc.isBlank() ? qSub : qSub + " — " + qDesc;
                    }

                    Set<String> items = new LinkedHashSet<>();
                    extractSnbtItems(qb, items);

                    String firstTaskId = "";
                    int tasksIdx = qb.indexOf("tasks:");
                    if (tasksIdx >= 0) {
                        int tArr = qb.indexOf('[', tasksIdx);
                        if (tArr >= 0) {
                            for (String tb : extractTopLevelBraceBlocks(qb, tArr + 1)) {
                                String tid = extractSnbtTopLevelString(tb, "id");
                                if (!tid.isEmpty()) {
                                    if (firstTaskId.isEmpty()) firstTaskId = tid;
                                    if (taskToQuestId != null) {
                                        taskToQuestId.put(tid.toLowerCase(Locale.ROOT), qId);
                                    }
                                }
                            }
                        }
                    }

                    if (qTitle.isBlank() && !firstTaskId.isEmpty()) {
                        qTitle = ftbLang.getOrDefault("task." + firstTaskId.toLowerCase(Locale.ROOT) + ".title", "");
                    }
                    if (qTitle.isBlank() && !items.isEmpty()) {
                        qTitle = items.iterator().next();
                    }
                    out.add(new QuestSummary("FTB Quests", chapterTitle, qId, cleanQuestText(qTitle), cleanQuestText(qDesc), new ArrayList<>(items)));
                }
            } catch (IOException ignored) {
            }
        }
    }

    private static Map<String, String> loadFtbQuestLang(Path normGame) {
        Map<String, String> lang = new LinkedHashMap<>();
        Path langDir = normGame.resolve("config").resolve("ftbquests").resolve("quests").resolve("lang");
        if (!Files.isDirectory(langDir) || Files.isSymbolicLink(langDir)) return lang;
        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(langDir, 3)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(normGame))
                    .filter(p -> {
                        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        if (!name.endsWith(".snbt")) return false;
                        if (name.equals("en_us.snbt")) return true;
                        Path rel = langDir.relativize(p);
                        return rel.getNameCount() >= 2 && rel.getName(0).toString().equalsIgnoreCase("en_us");
                    })
                    .forEach(files::add);
        } catch (IOException ignored) {
            return lang;
        }
        files.sort(Comparator.comparing(Path::toString));
        for (Path f : files) {
            try {
                if (Files.size(f) > MAX_LANG_FILE_BYTES) continue;
                parseSnbtLangFile(Files.readString(f, StandardCharsets.UTF_8), lang);
            } catch (IOException ignored) {
            }
        }
        return lang;
    }

    private static void parseSnbtLangFile(String text, Map<String, String> out) {
        int i = 0;
        int n = text.length();
        // Enter outer compound brace if present
        while (i < n && text.charAt(i) != '{') i++;
        if (i >= n) return;
        i++;
        while (i < n) {
            i = skipSnbtWsAndComments(text, i);
            if (i >= n || text.charAt(i) == '}') break;
            if (text.charAt(i) == ',') { i++; continue; }

            String key;
            if (text.charAt(i) == '"') {
                int[] next = new int[1];
                key = readSnbtQuotedString(text, i, next);
                i = next[0];
            } else {
                int start = i;
                while (i < n) {
                    char c = text.charAt(i);
                    if (c == ':' || Character.isWhitespace(c)) break;
                    i++;
                }
                key = text.substring(start, i).trim();
            }

            i = skipSnbtWsAndComments(text, i);
            if (i >= n || text.charAt(i) != ':') {
                // Advance to next line to avoid stalling on malformed lines
                while (i < n && text.charAt(i) != '\n') i++;
                continue;
            }
            i = skipSnbtWsAndComments(text, i + 1);
            if (i >= n) break;

            String val = "";
            if (text.charAt(i) == '"') {
                int[] next = new int[1];
                val = cleanQuestText(readSnbtQuotedString(text, i, next));
                i = next[0];
            } else if (text.charAt(i) == '[') {
                int[] next = new int[1];
                val = readSnbtStringArrayValue(text, i, next, null);
                i = next[0];
            } else if (text.charAt(i) == '{') {
                int end = findMatchingBrace(text, i);
                i = end >= 0 ? end + 1 : n;
            } else {
                while (i < n && text.charAt(i) != '\n' && text.charAt(i) != '\r' && text.charAt(i) != ',') i++;
            }
            if (!key.isEmpty() && !val.isEmpty()) {
                out.putIfAbsent(key.toLowerCase(Locale.ROOT), val);
            }
        }
    }

    private static int skipSnbtWsAndComments(String text, int i) {
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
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
        int i = openQuoteIdx + 1;
        int n = text.length();
        boolean esc = false;
        while (i < n) {
            char c = text.charAt(i++);
            if (esc) {
                switch (c) {
                    case 'n' -> sb.append(' ');
                    case 'r' -> { }
                    case 't' -> sb.append(' ');
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    default -> sb.append(c);
                }
                esc = false;
            } else if (c == '\\') {
                esc = true;
            } else if (c == '"') {
                break;
            } else {
                sb.append(c);
            }
        }
        outNextIdx[0] = i;
        return sb.toString();
    }

    private static String readSnbtStringArrayValue(String text, int openBracketIdx, int[] outNextIdx, Map<String, String> ftbLang) {
        List<String> parts = new ArrayList<>();
        int i = openBracketIdx + 1;
        int n = text.length();
        while (i < n) {
            i = skipSnbtWsAndComments(text, i);
            if (i >= n) break;
            char c = text.charAt(i);
            if (c == ']') {
                i++;
                break;
            }
            if (c == '"') {
                int[] next = new int[1];
                String raw = readSnbtQuotedString(text, i, next);
                String s = cleanQuestText(ftbLang != null ? resolveFtbText(raw, ftbLang) : raw);
                if (!s.isEmpty()) parts.add(s);
                i = next[0];
            } else {
                i++;
            }
        }
        outNextIdx[0] = i;
        return String.join(" ", parts);
    }

    private static String extractSnbtTopLevelString(String block, String targetKey) {
        String inner = stripOuterBraces(block);
        int depthBrace = 0;
        int depthBracket = 0;
        int i = 0;
        int n = inner.length();
        while (i < n) {
            char c = inner.charAt(i);
            if (c == '/' && i + 1 < n && inner.charAt(i + 1) == '/') {
                while (i < n && inner.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '#') {
                while (i < n && inner.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '"') {
                int[] next = new int[1];
                String k = readSnbtQuotedString(inner, i, next);
                int j = skipSnbtWsAndComments(inner, next[0]);
                if (depthBrace == 0 && depthBracket == 0 && k.equals(targetKey) && j < n && inner.charAt(j) == ':') {
                    j = skipSnbtWsAndComments(inner, j + 1);
                    if (j < n && inner.charAt(j) == '"') {
                        int[] valNext = new int[1];
                        return cleanQuestText(readSnbtQuotedString(inner, j, valNext));
                    }
                }
                i = next[0];
                continue;
            }
            if (depthBrace == 0 && depthBracket == 0 && Character.isJavaIdentifierStart(c)) {
                int start = i;
                while (i < n && (Character.isJavaIdentifierPart(inner.charAt(i)) || inner.charAt(i) == '-')) i++;
                String k = inner.substring(start, i);
                int j = skipSnbtWsAndComments(inner, i);
                if (k.equals(targetKey) && j < n && inner.charAt(j) == ':') {
                    j = skipSnbtWsAndComments(inner, j + 1);
                    if (j < n && inner.charAt(j) == '"') {
                        int[] valNext = new int[1];
                        return cleanQuestText(readSnbtQuotedString(inner, j, valNext));
                    }
                }
                continue;
            }
            if (c == '{') depthBrace++;
            else if (c == '}') depthBrace = Math.max(0, depthBrace - 1);
            else if (c == '[') depthBracket++;
            else if (c == ']') depthBracket = Math.max(0, depthBracket - 1);
            i++;
        }
        return "";
    }

    private static String extractSnbtTopLevelStringArray(String block, String targetKey, Map<String, String> ftbLang) {
        String inner = stripOuterBraces(block);
        int depthBrace = 0;
        int depthBracket = 0;
        int i = 0;
        int n = inner.length();
        while (i < n) {
            char c = inner.charAt(i);
            if (c == '/' && i + 1 < n && inner.charAt(i + 1) == '/') {
                while (i < n && inner.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '#') {
                while (i < n && inner.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '"') {
                int[] next = new int[1];
                readSnbtQuotedString(inner, i, next);
                i = next[0];
                continue;
            }
            if (depthBrace == 0 && depthBracket == 0 && Character.isJavaIdentifierStart(c)) {
                int start = i;
                while (i < n && (Character.isJavaIdentifierPart(inner.charAt(i)) || inner.charAt(i) == '-')) i++;
                String k = inner.substring(start, i);
                int j = skipSnbtWsAndComments(inner, i);
                if (k.equals(targetKey) && j < n && inner.charAt(j) == ':') {
                    j = skipSnbtWsAndComments(inner, j + 1);
                    if (j < n && inner.charAt(j) == '[') {
                        int[] arrNext = new int[1];
                        return readSnbtStringArrayValue(inner, j, arrNext, ftbLang);
                    }
                    if (j < n && inner.charAt(j) == '"') {
                        int[] valNext = new int[1];
                        return resolveFtbText(cleanQuestText(readSnbtQuotedString(inner, j, valNext)), ftbLang);
                    }
                }
                continue;
            }
            if (c == '{') depthBrace++;
            else if (c == '}') depthBrace = Math.max(0, depthBrace - 1);
            else if (c == '[') depthBracket++;
            else if (c == ']') depthBracket = Math.max(0, depthBracket - 1);
            i++;
        }
        return "";
    }

    private static String stripOuterBraces(String block) {
        String trimmed = block.trim();
        if (trimmed.startsWith("{") && trimmed.endsWith("}") && trimmed.length() >= 2) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static void extractSnbtItems(String qb, Set<String> items) {
        Matcher im = SNBT_ITEM.matcher(qb);
        while (im.find()) {
            items.add(im.group(1));
        }
        Matcher om = SNBT_ITEM_OBJ_START.matcher(qb);
        while (om.find()) {
            int braceIdx = qb.indexOf('{', om.start());
            if (braceIdx < 0) continue;
            int endIdx = findMatchingBrace(qb, braceIdx);
            if (endIdx <= braceIdx) continue;
            String itemObj = qb.substring(braceIdx, endIdx + 1);
            String id = extractSnbtTopLevelString(itemObj, "id");
            if (id.contains(":")) {
                items.add(id);
            }
        }
    }

    private static String resolveFtbText(String raw, Map<String, String> ftbLang) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.length() > 2 && t.startsWith("{") && t.endsWith("}")) {
            String key = t.substring(1, t.length() - 1).trim().toLowerCase(Locale.ROOT);
            String localized = ftbLang.get(key);
            if (localized != null && !localized.isBlank()) {
                return localized;
            }
        }
        return t;
    }

    private static String unescapeSnbtString(String raw) {
        if (raw == null) return "";
        return raw.replace("\\\"", "\"").replace("\\\\", "\\").trim();
    }

    private static String cleanQuestText(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("(?i)\\u00a7[0-9a-fk-or]", "")
                .replaceAll("(?i)(?<![A-Za-z0-9])&[0-9a-fk-or]", "")
                .replace("%n", " ")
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

    // ---- Better Questing / BQU JSON + Localization Parser ----
    private static void parseBetterQuesting(Path gameDir, List<QuestSummary> out, Set<String> chapters) {
        parseBetterQuesting(gameDir, out, chapters, null, null);
    }

    private static void parseBetterQuesting(
            Path gameDir,
            List<QuestSummary> out,
            Set<String> chapters,
            Map<String, QuestSummary> defById,
            Map<String, QuestSummary> defByRawKey
    ) {
        if (gameDir == null) return;
        Path normGame = gameDir.toAbsolutePath().normalize();
        parseBetterQuestingFromDir(normGame.resolve("config").resolve("betterquesting"), normGame, normGame, out, chapters, defById, defByRawKey, false);
    }

    private static void parseBetterQuestingFromDir(
            Path bqDir,
            Path allowedRoot,
            Path langGameDir,
            List<QuestSummary> out,
            Set<String> chapters,
            Map<String, QuestSummary> defById,
            Map<String, QuestSummary> defByRawKey,
            boolean skipAlreadyIndexed
    ) {
        if (bqDir == null || !Files.isDirectory(bqDir) || Files.isSymbolicLink(bqDir)) return;
        Path normBq = bqDir.toAbsolutePath().normalize();
        if (allowedRoot != null && !normBq.startsWith(allowedRoot)) return;

        Map<String, String> bqLang = langGameDir != null
                ? loadBetterQuestingLang(langGameDir.toAbsolutePath().normalize())
                : Map.of();
        Map<String, String> questAliasToChapter = new LinkedHashMap<>();
        Map<Path, String> lineFolderToChapter = new LinkedHashMap<>();

        List<Path> jsonFiles = new ArrayList<>();
        for (String name : List.of("DefaultQuests.json", "QuestDatabase.json", "QuestLines.json")) {
            Path p = normBq.resolve(name);
            if (Files.isRegularFile(p) && !Files.isSymbolicLink(p) && (allowedRoot == null || p.toAbsolutePath().normalize().startsWith(allowedRoot))) {
                jsonFiles.add(p);
            }
        }
        Path splitDir = normBq.resolve("DefaultQuests");
        if (Files.isDirectory(splitDir) && !Files.isSymbolicLink(splitDir)) {
            try (Stream<Path> walk = Files.walk(splitDir, 5)) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> allowedRoot == null || p.toAbsolutePath().normalize().startsWith(allowedRoot))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                        .forEach(jsonFiles::add);
            } catch (IOException ignored) {
            }
        }
        jsonFiles.sort(Comparator.comparing(Path::toString));

        // Pass 1: parse all QuestLines to build quest-alias -> chapter name mapping
        List<Path> questFiles = new ArrayList<>();
        List<Path> lineSiblingEntries = new ArrayList<>();
        for (Path file : jsonFiles) {
            String lowerPath = file.toString().toLowerCase(Locale.ROOT).replace('\\', '/');
            String lowerName = file.getFileName().toString().toLowerCase(Locale.ROOT);
            if (lowerName.equals("namecache.json") || lowerName.equals("lifedatabase.json")
                    || lowerName.equals("questsettings.json") || lowerName.equals("questprogress.json")) {
                continue;
            }
            boolean isLinePath = lowerPath.contains("/questlines/") || lowerName.equals("questlines.json");
            try {
                JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) continue;
                JsonObject root = parsed.getAsJsonObject();

                JsonElement qlEl = getElementByPrefixIgnoreCase(root, "questLines");
                if (qlEl != null) {
                    parseBqQuestLinesCollection(qlEl, bqLang, chapters, questAliasToChapter);
                } else if (isLinePath) {
                    String stem = file.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                    if (getElementByPrefixIgnoreCase(root, "properties") != null || getElementByPrefixIgnoreCase(root, "quests") != null) {
                        boolean isNamedLineFile = stem.equalsIgnoreCase("QuestLine") || stem.equalsIgnoreCase("QuestLines");
                        String lineFallback = isNamedLineFile && file.getParent() != null && file.getParent().getFileName() != null
                                ? file.getParent().getFileName().toString()
                                : stem;
                        String resolvedChapter = parseBqSingleQuestLine(lineFallback, root, bqLang, chapters, questAliasToChapter);
                        if (!resolvedChapter.isBlank() && file.getParent() != null) {
                            lineFolderToChapter.putIfAbsent(file.getParent().toAbsolutePath().normalize(), resolvedChapter);
                        }
                    } else if (lowerName.equals("questlines.json")) {
                        parseBqQuestLinesCollection(root, bqLang, chapters, questAliasToChapter);
                    } else {
                        // BQU split QuestLines/<LineFolder>/<QuestEntry>.json sibling without properties:10
                        lineSiblingEntries.add(file);
                    }
                }
                if (!isLinePath) {
                    questFiles.add(file);
                }
            } catch (Exception ignored) {
            }
        }

        // Resolve split QuestLines/<LineFolder>/<QuestEntry>.json siblings against their folder's QuestLine.json
        for (Path entryFile : lineSiblingEntries) {
            Path parent = entryFile.getParent() != null ? entryFile.getParent().toAbsolutePath().normalize() : null;
            String chapterName = parent != null ? lineFolderToChapter.getOrDefault(parent, "") : "";
            if (chapterName.isBlank() && parent != null && parent.getFileName() != null) {
                String dirName = parent.getFileName().toString();
                if (!dirName.equalsIgnoreCase("QuestLines")) {
                    chapterName = cleanQuestText(stripBqFilenameUuid(dirName));
                }
            }
            if (chapterName.isBlank()) continue;
            try {
                JsonElement parsed = JsonParser.parseString(Files.readString(entryFile, StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) continue;
                JsonObject obj = parsed.getAsJsonObject();
                BqResolvedId qRef = resolveBqQuestId(obj, "", "id");
                if (qRef.isFallbackRawKey()) {
                    BqResolvedId alt = resolveBqQuestId(obj, "", "questID");
                    if (!alt.isFallbackRawKey()) qRef = alt;
                }
                if (!qRef.isFallbackRawKey()) {
                    chapters.add(chapterName);
                    for (String alias : qRef.aliases()) {
                        questAliasToChapter.putIfAbsent(alias, chapterName);
                    }
                }
            } catch (Exception ignored) {
            }
        }

        // Backfill chapter names on any quests already loaded from config/ when world QuestLines enriches them
        if (skipAlreadyIndexed && !questAliasToChapter.isEmpty()) {
            for (int i = 0; i < out.size(); i++) {
                QuestSummary existing = out.get(i);
                if (existing.source().equals("Better Questing") && existing.chapter().equals("Better Questing")) {
                    String mapped = questAliasToChapter.get(existing.id().toLowerCase(Locale.ROOT));
                    if (mapped != null && !mapped.isBlank()) {
                        QuestSummary updated = new QuestSummary(existing.source(), mapped, existing.id(), existing.title(), existing.description(), existing.items());
                        out.set(i, updated);
                        if (defById != null) {
                            defById.replaceAll((k, v) -> v == existing ? updated : v);
                        }
                    }
                }
            }
        }

        // Pass 2: parse quests (DefaultQuests.json, QuestDatabase.json, and split DefaultQuests/Quests/**)
        for (Path file : questFiles) {
            try {
                JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) continue;
                JsonObject root = parsed.getAsJsonObject();
                String lowerName = file.getFileName().toString().toLowerCase(Locale.ROOT);

                JsonElement dbEl = getElementByPrefixIgnoreCase(root, "questDatabase");
                if (dbEl != null) {
                    parseBqQuestCollection(dbEl, null, bqLang, questAliasToChapter, chapters, out, defById, defByRawKey, skipAlreadyIndexed);
                } else if (lowerName.equals("questdatabase.json")) {
                    parseBqQuestCollection(root, null, bqLang, questAliasToChapter, chapters, out, defById, defByRawKey, skipAlreadyIndexed);
                } else if (getElementByPrefixIgnoreCase(root, "properties") != null
                        || getElementByPrefixIgnoreCase(root, "tasks") != null
                        || getElementByPrefixIgnoreCase(root, "questID") != null
                        || getElementByPrefixIgnoreCase(root, "questIDHigh") != null) {
                    String folderFallback = inferBqSplitChapter(file);
                    String stem = file.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                    parseBqQuestObject(stem, folderFallback, bqLang, questAliasToChapter, chapters, root, out, defById, defByRawKey, skipAlreadyIndexed);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static void parseBqQuestLinesCollection(
            JsonElement qlEl,
            Map<String, String> bqLang,
            Set<String> chapters,
            Map<String, String> questAliasToChapter
    ) {
        if (qlEl.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : qlEl.getAsJsonObject().entrySet()) {
                if (e.getValue().isJsonObject()) {
                    parseBqSingleQuestLine(e.getKey(), e.getValue().getAsJsonObject(), bqLang, chapters, questAliasToChapter);
                }
            }
        } else if (qlEl.isJsonArray()) {
            int idx = 0;
            for (JsonElement item : qlEl.getAsJsonArray()) {
                if (item.isJsonObject()) {
                    parseBqSingleQuestLine(idx + ":10", item.getAsJsonObject(), bqLang, chapters, questAliasToChapter);
                }
                idx++;
            }
        }
    }

    private static String parseBqSingleQuestLine(
            String fallbackKey,
            JsonObject lineObj,
            Map<String, String> bqLang,
            Set<String> chapters,
            Map<String, String> questAliasToChapter
    ) {
        BqResolvedId lineId = resolveBqQuestId(lineObj, fallbackKey, "lineID");
        if (lineId.isFallbackRawKey()) {
            BqResolvedId alt = resolveBqQuestId(lineObj, fallbackKey, "questLineID");
            if (!alt.isFallbackRawKey()) lineId = alt;
        }
        String rawName = "";
        JsonObject props = getObjectByPrefixIgnoreCase(lineObj, "properties");
        if (props != null) {
            JsonObject bq = getObjectByPrefixIgnoreCase(props, "betterquesting");
            if (bq != null) {
                rawName = getStringByPrefixIgnoreCase(bq, "name");
            }
        }
        String chapterName = resolveBqLocalized(rawName, "betterquesting.questline.", ".name", lineId.aliases(), bqLang);
        if (chapterName.isBlank()) {
            String stripped = stripBqFilenameUuid(fallbackKey);
            if (!stripped.isBlank() && !isNbtListEntryKey(stripped)
                    && !stripped.equalsIgnoreCase("QuestLine") && !stripped.equalsIgnoreCase("QuestLines")) {
                chapterName = stripped;
            }
        }
        chapterName = cleanQuestText(chapterName);
        if (chapterName.isBlank()) return "";
        chapters.add(chapterName);

        JsonElement questsEl = getElementByPrefixIgnoreCase(lineObj, "quests");
        if (questsEl != null) {
            for (JsonObject entry : collectChildObjects(questsEl)) {
                BqResolvedId qRef = resolveBqQuestId(entry, "", "id");
                if (qRef.isFallbackRawKey()) {
                    BqResolvedId alt = resolveBqQuestId(entry, "", "questID");
                    if (!alt.isFallbackRawKey()) qRef = alt;
                }
                if (!qRef.isFallbackRawKey()) {
                    for (String alias : qRef.aliases()) {
                        questAliasToChapter.putIfAbsent(alias, chapterName);
                    }
                }
            }
        }
        return chapterName;
    }

    private static void parseBqQuestCollection(
            JsonElement dbEl,
            String folderFallback,
            Map<String, String> bqLang,
            Map<String, String> questAliasToChapter,
            Set<String> chapters,
            List<QuestSummary> out,
            Map<String, QuestSummary> defById,
            Map<String, QuestSummary> defByRawKey,
            boolean skipAlreadyIndexed
    ) {
        if (dbEl.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : dbEl.getAsJsonObject().entrySet()) {
                if (!entry.getValue().isJsonObject()) continue;
                parseBqQuestObject(entry.getKey(), folderFallback, bqLang, questAliasToChapter, chapters,
                        entry.getValue().getAsJsonObject(), out, defById, defByRawKey, skipAlreadyIndexed);
            }
        } else if (dbEl.isJsonArray()) {
            int idx = 0;
            for (JsonElement item : dbEl.getAsJsonArray()) {
                if (item.isJsonObject()) {
                    parseBqQuestObject(idx + ":10", folderFallback, bqLang, questAliasToChapter, chapters,
                            item.getAsJsonObject(), out, defById, defByRawKey, skipAlreadyIndexed);
                }
                idx++;
            }
        }
    }

    private static void parseBqQuestObject(
            String rawKey,
            String folderFallback,
            Map<String, String> bqLang,
            Map<String, String> questAliasToChapter,
            Set<String> chapters,
            JsonObject qObj,
            List<QuestSummary> out,
            Map<String, QuestSummary> defById,
            Map<String, QuestSummary> defByRawKey,
            boolean skipAlreadyIndexed
    ) {
        BqResolvedId resolved = resolveBqQuestId(qObj, rawKey, "questID");
        if (skipAlreadyIndexed) {
            if (!resolved.isFallbackRawKey() && defById != null) {
                for (String alias : resolved.aliases()) {
                    if (defById.containsKey(alias)) return;
                }
            } else if (resolved.isFallbackRawKey() && defByRawKey != null) {
                for (String alias : resolved.aliases()) {
                    if (defByRawKey.containsKey(alias)) return;
                }
            }
        }
        String rawTitle = "";
        String rawDesc = "";
        JsonObject props = getObjectByPrefixIgnoreCase(qObj, "properties");
        if (props != null) {
            JsonObject bq = getObjectByPrefixIgnoreCase(props, "betterquesting");
            if (bq != null) {
                rawTitle = getStringByPrefixIgnoreCase(bq, "name");
                rawDesc = getStringByPrefixIgnoreCase(bq, "desc");
            }
        }

        String title = cleanQuestText(resolveBqLocalized(rawTitle, "betterquesting.quest.", ".name", resolved.aliases(), bqLang));
        String desc = cleanQuestText(resolveBqLocalized(rawDesc, "betterquesting.quest.", ".desc", resolved.aliases(), bqLang));

        Set<String> items = new LinkedHashSet<>();
        collectBqItemIds(getElementByPrefixIgnoreCase(qObj, "tasks"), items);
        collectBqItemIds(getElementByPrefixIgnoreCase(qObj, "rewards"), items);

        String chapter = "";
        if (!resolved.isFallbackRawKey()) {
            for (String alias : resolved.aliases()) {
                String mapped = questAliasToChapter.get(alias);
                if (mapped != null && !mapped.isBlank()) {
                    chapter = mapped;
                    break;
                }
            }
        }
        if (chapter.isBlank() && folderFallback != null && !folderFallback.isBlank()) {
            chapter = folderFallback;
        }
        if (chapter.isBlank()) {
            chapter = "Better Questing";
        }

        if (!title.isBlank() || !desc.isBlank() || !items.isEmpty()) {
            chapters.add(chapter);
            QuestSummary summary = new QuestSummary("Better Questing", chapter, resolved.canonicalId(), title, desc, new ArrayList<>(items));
            out.add(summary);
            if (!resolved.isFallbackRawKey() && defById != null) {
                for (String alias : resolved.aliases()) {
                    if (!isNbtListEntryKey(alias)) {
                        defById.putIfAbsent(alias, summary);
                    }
                }
            } else if (resolved.isFallbackRawKey() && defByRawKey != null) {
                for (String alias : resolved.aliases()) {
                    defByRawKey.putIfAbsent(alias, summary);
                }
                if (rawKey != null && !rawKey.isBlank()) {
                    defByRawKey.putIfAbsent(rawKey.trim().toLowerCase(Locale.ROOT), summary);
                }
            }
        }
    }

    private static String resolveBqLocalized(
            String rawValue,
            String keyPrefix,
            String keySuffix,
            List<String> aliases,
            Map<String, String> bqLang
    ) {
        String raw = rawValue == null ? "" : rawValue.trim();
        if (!raw.isEmpty()) {
            String direct = bqLang.get(raw.toLowerCase(Locale.ROOT));
            if (direct != null && !direct.isBlank()) return direct;
        }
        if (raw.isEmpty() || looksLikeLangKey(raw)) {
            for (String alias : aliases) {
                String hit = bqLang.get((keyPrefix + alias + keySuffix).toLowerCase(Locale.ROOT));
                if (hit != null && !hit.isBlank()) return hit;
            }
        }
        return raw;
    }

    private static boolean looksLikeLangKey(String value) {
        return value.indexOf(' ') < 0 && value.indexOf('.') >= 0;
    }

    private static String inferBqSplitChapter(Path file) {
        Path parent = file.getParent();
        if (parent == null || parent.getFileName() == null) return "Better Questing";
        String dir = parent.getFileName().toString();
        if (dir.equalsIgnoreCase("Quests") || dir.equalsIgnoreCase("DefaultQuests") || dir.equalsIgnoreCase("betterquesting")) {
            return "Better Questing";
        }
        String stripped = stripBqFilenameUuid(dir);
        return stripped.isBlank() ? dir : stripped;
    }

    private static String stripBqFilenameUuid(String raw) {
        if (raw == null) return "";
        String clean = raw.replaceFirst("(?i)\\.json$", "").trim();
        Matcher m = FILENAME_B64_SUFFIX.matcher(clean);
        if (m.matches()) {
            int dash = m.start(1) - 1;
            if (dash > 0) return clean.substring(0, dash).trim();
        }
        return clean;
    }

    private static Map<String, String> loadBetterQuestingLang(Path normGame) {
        Map<String, String> lang = new LinkedHashMap<>();
        List<Path> roots = List.of(
                normGame.resolve("config").resolve("betterquesting").resolve("resources"),
                normGame.resolve("config").resolve("betterquesting").resolve("lang"),
                normGame.resolve("resources"),
                normGame.resolve("kubejs").resolve("assets"),
                normGame.resolve("config").resolve("txloader").resolve("load")
        );
        for (Path root : roots) {
            if (!Files.isDirectory(root) || Files.isSymbolicLink(root)) continue;
            List<Path> files = new ArrayList<>();
            try (Stream<Path> walk = Files.walk(root, 6)) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> p.toAbsolutePath().normalize().startsWith(normGame))
                        .filter(p -> {
                            String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                            return name.equals("en_us.lang") || name.equals("en_us.json");
                        })
                        .forEach(files::add);
            } catch (IOException ignored) {
                continue;
            }
            files.sort(Comparator.comparing(Path::toString));
            for (Path f : files) {
                try {
                    if (Files.size(f) > MAX_LANG_FILE_BYTES) continue;
                    String content = Files.readString(f, StandardCharsets.UTF_8);
                    String name = f.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (name.endsWith(".lang")) {
                        parseDotLangFile(content, lang);
                    } else if (name.endsWith(".json")) {
                        parseJsonLangFile(content, lang);
                    }
                } catch (Exception ignored) {
                }
            }
        }
        return lang;
    }

    private static void parseDotLangFile(String content, Map<String, String> out) {
        String[] lines = content.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) continue;
            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            String key = trimmed.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String val = cleanQuestText(trimmed.substring(eq + 1).trim());
            if (!key.isEmpty() && !val.isEmpty()) {
                out.putIfAbsent(key, val);
            }
        }
    }

    private static void parseJsonLangFile(String content, Map<String, String> out) {
        JsonElement el = JsonParser.parseString(content);
        if (!el.isJsonObject()) return;
        for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
            if (e.getValue().isJsonPrimitive()) {
                String key = e.getKey().trim().toLowerCase(Locale.ROOT);
                String val = cleanQuestText(e.getValue().getAsString());
                if (!key.isEmpty() && !val.isEmpty()) {
                    out.putIfAbsent(key, val);
                }
            }
        }
    }

    private static BqResolvedId resolveBqQuestId(JsonObject obj, String fallbackKey, String idPrefix) {
        Set<String> aliases = new LinkedHashSet<>();
        Long high = getLongByPrefixIgnoreCase(obj, idPrefix + "High");
        Long low = getLongByPrefixIgnoreCase(obj, idPrefix + "Low");
        if (high != null && low != null) {
            UUID uuid = new UUID(high, low);
            addUuidAliases(uuid, aliases);
            String canonical = (high == 0L && low >= 0L)
                    ? String.valueOf(low)
                    : uuid.toString().toLowerCase(Locale.ROOT);
            String intId = getStringByPrefixIgnoreCase(obj, "integerID");
            if (!intId.isEmpty()) aliases.add(intId.toLowerCase(Locale.ROOT));
            return new BqResolvedId(canonical, new ArrayList<>(aliases), false);
        }

        String explicitId = getStringByPrefixIgnoreCase(obj, idPrefix);
        if (!explicitId.isEmpty()) {
            aliases.add(explicitId.toLowerCase(Locale.ROOT));
            UUID parsed = tryParseBqUuid(explicitId);
            if (parsed != null) {
                addUuidAliases(parsed, aliases);
            }
            String intId = getStringByPrefixIgnoreCase(obj, "integerID");
            if (!intId.isEmpty()) aliases.add(intId.toLowerCase(Locale.ROOT));
            return new BqResolvedId(explicitId, new ArrayList<>(aliases), false);
        }

        String intId = getStringByPrefixIgnoreCase(obj, "integerID");
        if (!intId.isEmpty()) {
            aliases.add(intId.toLowerCase(Locale.ROOT));
            return new BqResolvedId(intId, new ArrayList<>(aliases), false);
        }

        String cleanFallback = fallbackKey == null ? "" : fallbackKey.replaceFirst("(?i)\\.json$", "").trim();
        if (!cleanFallback.isEmpty()) {
            Matcher fm = FILENAME_B64_SUFFIX.matcher(cleanFallback);
            if (fm.matches()) {
                UUID parsed = tryParseBqUuid(fm.group(1));
                if (parsed != null) {
                    addUuidAliases(parsed, aliases);
                    String canonical = (parsed.getMostSignificantBits() == 0L && parsed.getLeastSignificantBits() >= 0L)
                            ? String.valueOf(parsed.getLeastSignificantBits())
                            : parsed.toString().toLowerCase(Locale.ROOT);
                    return new BqResolvedId(canonical, new ArrayList<>(aliases), false);
                }
            } else {
                UUID parsed = tryParseBqUuid(cleanFallback);
                if (parsed != null) {
                    addUuidAliases(parsed, aliases);
                    String canonical = (parsed.getMostSignificantBits() == 0L && parsed.getLeastSignificantBits() >= 0L)
                            ? String.valueOf(parsed.getLeastSignificantBits())
                            : parsed.toString().toLowerCase(Locale.ROOT);
                    return new BqResolvedId(canonical, new ArrayList<>(aliases), false);
                }
            }
            aliases.add(cleanFallback.toLowerCase(Locale.ROOT));
            return new BqResolvedId(cleanFallback, new ArrayList<>(aliases), true);
        }
        return new BqResolvedId("", List.of(), true);
    }

    private static void addUuidAliases(UUID uuid, Set<String> aliases) {
        String dashed = uuid.toString().toLowerCase(Locale.ROOT);
        aliases.add(dashed);
        aliases.add(dashed.replace("-", ""));
        ByteBuffer bb = ByteBuffer.wrap(new byte[16]);
        bb.putLong(uuid.getMostSignificantBits());
        bb.putLong(uuid.getLeastSignificantBits());
        byte[] bytes = bb.array();
        String b64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String b64Std = Base64.getEncoder().withoutPadding().encodeToString(bytes);
        aliases.add(b64Url.toLowerCase(Locale.ROOT));
        aliases.add(b64Std.toLowerCase(Locale.ROOT));
        aliases.add((b64Url + "==").toLowerCase(Locale.ROOT));
        aliases.add((b64Std + "==").toLowerCase(Locale.ROOT));
        if (uuid.getMostSignificantBits() == 0L && uuid.getLeastSignificantBits() >= 0L) {
            aliases.add(String.valueOf(uuid.getLeastSignificantBits()));
        }
    }

    private static UUID tryParseBqUuid(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        try {
            if (s.contains("-") && s.length() == 36) {
                return UUID.fromString(s);
            }
        } catch (IllegalArgumentException ignored) {
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (isUuidLike(lower)) {
            String dashed = lower.substring(0, 8) + "-" + lower.substring(8, 12) + "-"
                    + lower.substring(12, 16) + "-" + lower.substring(16, 20) + "-" + lower.substring(20, 32);
            try {
                return UUID.fromString(dashed);
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (BASE64_UUID_16.matcher(s).matches()) {
            try {
                String padded = s.endsWith("==") ? s : (s + "==");
                byte[] decoded;
                if (padded.contains("-") || padded.contains("_")) {
                    decoded = Base64.getUrlDecoder().decode(padded);
                } else {
                    decoded = Base64.getDecoder().decode(padded);
                }
                if (decoded.length == 16) {
                    ByteBuffer bb = ByteBuffer.wrap(decoded);
                    return new UUID(bb.getLong(), bb.getLong());
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        return null;
    }

    private static List<JsonObject> collectChildObjects(JsonElement el) {
        List<JsonObject> out = new ArrayList<>();
        if (el == null || el.isJsonNull()) return out;
        if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                if (e.getValue().isJsonObject()) {
                    out.add(e.getValue().getAsJsonObject());
                }
            }
        } else if (el.isJsonArray()) {
            for (JsonElement child : el.getAsJsonArray()) {
                if (child.isJsonObject()) {
                    out.add(child.getAsJsonObject());
                }
            }
        }
        return out;
    }

    private static void collectBqItemIds(JsonElement el, Set<String> items) {
        if (el == null || el.isJsonNull()) return;
        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            String itemId = getStringByPrefixIgnoreCase(o, "id");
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

    private static JsonElement getElementByPrefixIgnoreCase(JsonObject obj, String prefix) {
        if (obj == null || prefix == null) return null;
        String lower = prefix.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            String k = e.getKey().toLowerCase(Locale.ROOT);
            if (k.equals(lower) || k.startsWith(lower + ":")) {
                return e.getValue();
            }
        }
        return null;
    }

    private static JsonObject getObjectByPrefixIgnoreCase(JsonObject obj, String prefix) {
        JsonElement el = getElementByPrefixIgnoreCase(obj, prefix);
        return (el != null && el.isJsonObject()) ? el.getAsJsonObject() : null;
    }

    private static String getStringByPrefixIgnoreCase(JsonObject obj, String prefix) {
        JsonElement el = getElementByPrefixIgnoreCase(obj, prefix);
        return (el != null && el.isJsonPrimitive()) ? el.getAsString().trim() : "";
    }

    private static Long getLongByPrefixIgnoreCase(JsonObject obj, String prefix) {
        JsonElement el = getElementByPrefixIgnoreCase(obj, prefix);
        if (el == null || !el.isJsonPrimitive()) return null;
        try {
            if (el.getAsJsonPrimitive().isNumber()) {
                return el.getAsLong();
            }
            String s = el.getAsString().trim().replaceAll("[lLsSbB]$", "");
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
