package com.justenoughagents.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.compat.GregTechMetaItemSupport;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Pure Java 8 reader for Minecraft 1.12.2 quest books and player progress:
 * - Better Questing / Better Questing Unofficial (DefaultQuests.json, QuestDatabase.json,
 *   split DefaultQuests/Quests/**, QuestLines/**, QuestProgress.json, split QuestProgress/**,
 *   NameCache.json, and .lang/.json localization files)
 * - FTB Quests 1.12.2 (config/ftbquests/&lt;mode&gt;/chapters/*.snbt or chapters/&lt;dir&gt;/chapter.snbt + quest files)
 * - HQM (config/hqm/default/sets/*.json, config/hqm/sets/*.json, and HardcoreQuesting/players/*.json)
 */
public final class QuestBookReader {
    private static final Pattern NBT_LIST_KEY_PATTERN = Pattern.compile("^(\\d+):([1-9]|1[0-2])$");
    private static final Pattern HEX_UUID_PATTERN = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final Pattern DASHED_UUID_PATTERN = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern BASE64_ID_PATTERN = Pattern.compile("^[A-Za-z0-9+/_-]{22}={0,2}$");
    private static final Pattern BASE64_SUFFIX_PATTERN = Pattern.compile("-([A-Za-z0-9+/_-]{22}={0,2})$");
    private static final Pattern DIGITS_PATTERN = Pattern.compile("^\\d+$");
    private static final String UNRESOLVED_ENTRY_PREFIX = "__jea_unresolved_entry:";

    private QuestBookReader() {
    }

    public static String searchQuests(Path gameDir, String query, int limit) {
        if (gameDir == null) return "Game directory unavailable.";
        Path normGame = gameDir.toAbsolutePath().normalize();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(limit <= 0 ? 12 : limit, 25));

        List<String> results = new ArrayList<String>();
        readBetterQuesting(normGame, null, q, cap, results);
        if (results.size() < cap) {
            readFtbQuests112(normGame, q, cap - results.size(), results);
        }
        if (results.size() < cap) {
            readHqmQuests(normGame, q, cap - results.size(), results);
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

    /**
     * Backward-compatible 6-argument overload.
     */
    public static String inspectCompletedQuests(
            Path gameDir,
            Path worldDir,
            String playerNameOrUuid,
            String query,
            String status,
            int limit
    ) {
        return inspectCompletedQuests(gameDir, worldDir, playerNameOrUuid, query, status, limit, null, null);
    }

    /**
     * 7-argument overload accepting a live player username hint.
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
        String uuidHint = isUuidLike(playerNameOrUuid) ? playerNameOrUuid : null;
        return inspectCompletedQuests(gameDir, worldDir, playerNameOrUuid, query, status, limit, livePlayerNameHint, uuidHint);
    }

    /**
     * Pure Java 8 reader for completed (and optionally in-progress) player quests:
     * - Better Questing (`&lt;world&gt;/betterquesting/QuestProgress.json` and split `QuestProgress/**.json`)
     * - FTB Quests (`&lt;world&gt;/ftbquests/*.snbt`, `data/ftbquests/*.snbt`, `serverconfig/ftbquests/*.snbt`)
     * - HQM (`&lt;world&gt;/HardcoreQuesting/players/*.json`)
     * Cross-references quest IDs with titles, chapters, and required items across BQ/BQU, FTB Quests 1.12.2, and HQM,
     * and resolves player usernames from the live player hint, NameCache.json, usercache.json, usernamecache.json,
     * and FTB Teams/Quests `name:` fields.
     */
    public static String inspectCompletedQuests(
            Path gameDir,
            Path worldDir,
            String playerNameOrUuid,
            String query,
            String status,
            int limit,
            String livePlayerNameHint,
            String livePlayerUuidHint
    ) {
        if (worldDir == null) {
            return "Quest completion data unavailable: no local world save directory is accessible in this context "
                    + "(e.g. you may be connected to a remote multiplayer server).";
        }
        Path normWorld = worldDir.toAbsolutePath().normalize();
        if (!Files.isDirectory(normWorld)) {
            return "Quest completion data unavailable: world directory not found.";
        }
        Path normGame = gameDir != null ? gameDir.toAbsolutePath().normalize() : null;
        String requested = playerNameOrUuid == null ? "" : playerNameOrUuid.trim();
        if (requested.contains("..") || requested.contains("/") || requested.contains("\\")) {
            return "Error: invalid player name or UUID.";
        }
        String liveName = livePlayerNameHint == null ? "" : livePlayerNameHint.trim();
        String normLiveUuid = normalizeUuid(livePlayerUuidHint);
        if (!isHexUuid(normLiveUuid)) normLiveUuid = "";

        String mode = (status == null || status.trim().isEmpty()) ? "completed" : status.trim().toLowerCase(Locale.ROOT);
        if (!"completed".equals(mode) && !"in_progress".equals(mode) && !"all".equals(mode)) {
            mode = "completed";
        }
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(limit <= 0 ? 25 : limit, 60));

        // 1. Index quest definitions (BQ/BQU + QuestLines + .lang, FTB Quests 1.12.2, HQM)
        QuestIndex bqIndex = loadBetterQuestingIndex(normGame, normWorld);
        QuestIndex ftbIndex = loadFtbQuestsIndex(normGame);
        QuestIndex hqmIndex = loadHqmIndex(normGame);

        // 2. Build player name <-> UUID caches (live player hint -> NameCache.json -> usercache/usernamecache -> FTB Teams/Quests)
        Map<String, String> nameToUuid = new LinkedHashMap<String, String>();
        Map<String, String> uuidToName = new LinkedHashMap<String, String>();
        if (!liveName.isEmpty() && !normLiveUuid.isEmpty()) {
            uuidToName.put(normLiveUuid, liveName);
            nameToUuid.put(liveName.toLowerCase(Locale.ROOT), normLiveUuid);
        }
        loadBqNameCache(normWorld.resolve("betterquesting").resolve("NameCache.json"), normWorld, nameToUuid, uuidToName);
        if (normGame != null) {
            loadBqNameCache(normGame.resolve("config").resolve("betterquesting").resolve("NameCache.json"), normGame, nameToUuid, uuidToName);
            loadUserCache(normGame.resolve("usercache.json"), normGame, nameToUuid, uuidToName);
            loadForgeUsernameCache(normGame.resolve("usernamecache.json"), normGame, nameToUuid, uuidToName);
        }
        if (normWorld.getParent() != null) {
            Path p1 = normWorld.getParent();
            loadUserCache(p1.resolve("usercache.json"), p1, nameToUuid, uuidToName);
            loadForgeUsernameCache(p1.resolve("usernamecache.json"), p1, nameToUuid, uuidToName);
            if (p1.getParent() != null) {
                Path p2 = p1.getParent();
                loadUserCache(p2.resolve("usercache.json"), p2, nameToUuid, uuidToName);
                loadForgeUsernameCache(p2.resolve("usernamecache.json"), p2, nameToUuid, uuidToName);
            }
        }
        loadFtbTeamNames(normWorld, nameToUuid, uuidToName);

        Set<String> targetUuids = resolveTargetUuidKeys(requested, nameToUuid, liveName, normLiveUuid);

        List<PlayerProgress> records = new ArrayList<PlayerProgress>();
        collectFtbQuestProgress(normWorld, requested, liveName, targetUuids, nameToUuid, uuidToName, ftbIndex, records);
        collectBetterQuestingProgress(normWorld, requested, liveName, targetUuids, uuidToName, bqIndex, records);
        collectHqmProgress(normWorld, requested, liveName, targetUuids, uuidToName, hqmIndex, records);

        // Sort so Better Questing appears first, keeping deterministic ordering
        records.sort(new Comparator<PlayerProgress>() {
            @Override
            public int compare(PlayerProgress a, PlayerProgress b) {
                return Integer.compare(sourceOrder(a.source), sourceOrder(b.source));
            }
        });

        if (records.isEmpty()) {
            boolean hasDir = Files.isDirectory(normWorld.resolve("betterquesting"))
                    || Files.isDirectory(normWorld.resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("data").resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("serverconfig").resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("HardcoreQuesting"));
            if (!hasDir) {
                return "No quest progress files found in this world (checked betterquesting/, ftbquests/, HardcoreQuesting/).";
            }
            if (!requested.isEmpty()) {
                String normReq = normalizeUuid(requested);
                String knownName = isHexUuid(normReq) ? uuidToName.get(normReq) : null;
                if ((knownName == null || knownName.isEmpty())
                        && !liveName.isEmpty() && !normLiveUuid.isEmpty() && normReq.equals(normLiveUuid)) {
                    knownName = liveName;
                }
                String display = (knownName != null && !knownName.isEmpty())
                        ? formatPlayerLabel(knownName, normReq) : requested;
                return "No quest progress matched player '" + display + "' in this world.";
            }
            return "Quest progress folders exist, but no player completion entries were found yet.";
        }

        StringBuilder sb = new StringBuilder();
        for (PlayerProgress rec : records) {
            QuestIndex index = "Better Questing".equals(rec.source) ? bqIndex
                    : ("FTB Quests".equals(rec.source) ? ftbIndex : hqmIndex);
            int totalDefs = index.defs.size();
            sb.append("=== ").append(rec.source).append(" Progress: ").append(rec.label).append(" ===\n");
            sb.append("Completed: ").append(rec.completedIds.size());
            if (totalDefs > 0) {
                double pct = (rec.completedIds.size() * 100.0) / totalDefs;
                sb.append(" / ").append(totalDefs).append(String.format(Locale.ROOT, " (%.1f%%)", pct));
            }
            sb.append(" | In Progress: ").append(rec.inProgressIds.size()).append("\n");
            if ("completed".equals(mode) || "all".equals(mode)) {
                appendProgressList(sb, "Completed Quests", rec.completedIds, index, q, cap);
            }
            if ("in_progress".equals(mode) || "all".equals(mode)) {
                appendProgressList(sb, "In-Progress Quests", rec.inProgressIds, index, q, cap);
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    private static int sourceOrder(String source) {
        if ("Better Questing".equals(source)) return 0;
        if ("FTB Quests".equals(source)) return 1;
        return 2;
    }

    private static final class QuestDef {
        final String primaryId;
        String title;
        String desc;
        String chapter;
        String reqItems;
        final Set<String> aliases = new LinkedHashSet<String>();

        QuestDef(String primaryId, String title, String desc, String chapter, String reqItems) {
            this.primaryId = primaryId;
            this.title = title == null ? "" : title;
            this.desc = desc == null ? "" : desc;
            this.chapter = chapter == null ? "" : chapter;
            this.reqItems = reqItems == null ? "" : reqItems;
        }
    }

    private static final class QuestIndex {
        final Map<String, QuestDef> defs = new LinkedHashMap<String, QuestDef>();
        final Map<String, QuestDef> byAlias = new LinkedHashMap<String, QuestDef>();

        void register(QuestDef def) {
            if (def == null || def.primaryId == null || def.primaryId.isEmpty()) return;
            QuestDef existing = defs.get(def.primaryId);
            if (existing == null) {
                for (String alias : def.aliases) {
                    QuestDef found = byAlias.get(alias);
                    if (found != null) {
                        existing = found;
                        break;
                    }
                }
            }
            if (existing != null) {
                if (!def.title.isEmpty()) existing.title = def.title;
                if (!def.desc.isEmpty()) existing.desc = def.desc;
                if (!def.chapter.isEmpty()) existing.chapter = def.chapter;
                if (!def.reqItems.isEmpty()) existing.reqItems = def.reqItems;
                existing.aliases.add(def.primaryId);
                existing.aliases.addAll(def.aliases);
                byAlias.put(def.primaryId, existing);
                for (String alias : def.aliases) {
                    byAlias.put(alias, existing);
                }
                return;
            }
            def.aliases.add(def.primaryId);
            defs.put(def.primaryId, def);
            for (String alias : def.aliases) {
                byAlias.put(alias, def);
            }
        }

        QuestDef lookup(String idOrAlias) {
            if (idOrAlias == null || idOrAlias.isEmpty()) return null;
            QuestDef d = defs.get(idOrAlias);
            if (d != null) return d;
            d = byAlias.get(idOrAlias);
            if (d != null) return d;
            return byAlias.get(idOrAlias.toLowerCase(Locale.ROOT));
        }

        String canonicalize(BqIdInfo info) {
            if (info == null) return "";
            for (String alias : info.aliases) {
                QuestDef d = byAlias.get(alias);
                if (d != null) return d.primaryId;
            }
            return info.displayId;
        }
    }

    private static final class BqIdInfo {
        final String displayId;
        final Set<String> aliases;
        final boolean unresolvedListEntry;

        BqIdInfo(String displayId, Set<String> aliases, boolean unresolvedListEntry) {
            this.displayId = displayId;
            this.aliases = aliases;
            this.unresolvedListEntry = unresolvedListEntry;
        }
    }

    private static final class PlayerProgress {
        final String source;
        final String label;
        final Set<String> completedIds;
        final Set<String> inProgressIds;

        PlayerProgress(String source, String label, Set<String> completedIds, Set<String> inProgressIds) {
            this.source = source;
            this.label = label;
            this.completedIds = completedIds;
            this.inProgressIds = inProgressIds;
        }
    }

    private static void appendProgressList(
            StringBuilder sb,
            String heading,
            Set<String> ids,
            QuestIndex index,
            String q,
            int cap
    ) {
        if (ids.isEmpty()) {
            sb.append(heading).append(": (none)\n");
            return;
        }
        List<String> rows = new ArrayList<String>();
        int matched = 0;
        for (String id : ids) {
            QuestDef def = index.lookup(id);
            boolean isUnresolvedEntry = id != null && id.startsWith(UNRESOLVED_ENTRY_PREFIX);
            String title;
            String chapter = (def != null && !def.chapter.isEmpty()) ? def.chapter : "";
            String items = (def != null && !def.reqItems.isEmpty()) ? def.reqItems : "";
            String displayId = (def != null) ? def.primaryId : id;
            if (def != null && !def.title.isEmpty()) {
                title = def.title;
            } else if (isUnresolvedEntry) {
                String entryIdx = id.substring(UNRESOLVED_ENTRY_PREFIX.length());
                title = "Quest entry at list index " + entryIdx + " (missing questID in progress file)";
            } else {
                title = "(Untitled Quest)";
            }
            String hay = (displayId + " " + title + " " + chapter + " " + items).toLowerCase(Locale.ROOT);
            if (!q.isEmpty() && !hay.contains(q)) continue;
            matched++;
            if (rows.size() < cap) {
                StringBuilder row = new StringBuilder();
                if (isUnresolvedEntry && def == null) {
                    row.append(" - [unresolved] ").append(title);
                } else {
                    row.append(" - [#").append(displayId).append("] ").append(title);
                }
                if (!chapter.isEmpty()) row.append(" (Chapter: ").append(chapter).append(")");
                if (!items.isEmpty()) row.append(" [").append(items).append("]");
                rows.add(row.toString());
            }
        }
        sb.append(heading).append(q.isEmpty() ? "" : " matching '" + q + "'")
                .append(" (showing ").append(rows.size()).append(" of ").append(matched).append("):\n");
        for (String r : rows) {
            sb.append(r).append("\n");
        }
        if (matched > rows.size()) {
            sb.append(" ... (+").append(matched - rows.size()).append(" more; pass query or raise limit up to 60)\n");
        }
    }

    // -------------------------------------------------------------------------
    // Better Questing / BQU indexing (DefaultQuests, QuestDatabase, QuestLines, .lang)
    // -------------------------------------------------------------------------

    private static QuestIndex loadBetterQuestingIndex(Path gameDir, Path worldDir) {
        QuestIndex index = new QuestIndex();
        Map<String, String> langMap = new LinkedHashMap<String, String>();
        Map<String, String> langMapLower = new LinkedHashMap<String, String>();
        if (gameDir != null) {
            loadQuestLangFiles(gameDir, langMap, langMapLower);
        }

        Map<String, String> questAliasToChapter = new LinkedHashMap<String, String>();
        Map<String, String> folderToChapter = new LinkedHashMap<String, String>();
        List<Map.Entry<QuestDef, String>> pendingDefs = new ArrayList<Map.Entry<QuestDef, String>>();

        if (gameDir != null) {
            Path bqRoot = gameDir.resolve("config").resolve("betterquesting");
            if (Files.isDirectory(bqRoot) && !Files.isSymbolicLink(bqRoot)) {
                loadBqDbFile(bqRoot.resolve("DefaultQuests.json"), gameDir, langMap, langMapLower,
                        questAliasToChapter, pendingDefs);
                loadBqDbFile(bqRoot.resolve("QuestDatabase.json"), gameDir, langMap, langMapLower,
                        questAliasToChapter, pendingDefs);
                loadBqDbFile(bqRoot.resolve("DefaultQuests").resolve("QuestDatabase.json"), gameDir, langMap, langMapLower,
                        questAliasToChapter, pendingDefs);
                loadBqQuestLinesDir(bqRoot.resolve("DefaultQuests").resolve("QuestLines"), gameDir,
                        langMap, langMapLower, questAliasToChapter, folderToChapter);
                loadBqQuestLinesDir(bqRoot.resolve("QuestLines"), gameDir,
                        langMap, langMapLower, questAliasToChapter, folderToChapter);
                loadBqSplitQuestsDir(bqRoot.resolve("DefaultQuests").resolve("Quests"), gameDir,
                        langMap, langMapLower, pendingDefs);
                loadBqSplitQuestsDir(bqRoot.resolve("Quests"), gameDir,
                        langMap, langMapLower, pendingDefs);
            }
        }

        if (worldDir != null) {
            Path worldBq = worldDir.resolve("betterquesting");
            if (Files.isDirectory(worldBq) && !Files.isSymbolicLink(worldBq)) {
                loadBqDbFile(worldBq.resolve("DefaultQuests.json"), worldDir, langMap, langMapLower,
                        questAliasToChapter, pendingDefs);
                loadBqDbFile(worldBq.resolve("QuestDatabase.json"), worldDir, langMap, langMapLower,
                        questAliasToChapter, pendingDefs);
                loadBqQuestLinesDir(worldBq.resolve("QuestLines"), worldDir,
                        langMap, langMapLower, questAliasToChapter, folderToChapter);
                loadBqSplitQuestsDir(worldBq.resolve("Quests"), worldDir,
                        langMap, langMapLower, pendingDefs);
            }
        }

        // Post-pass: attach chapter names from QuestLines ID mappings or matching split folder names
        for (Map.Entry<QuestDef, String> entry : pendingDefs) {
            QuestDef def = entry.getKey();
            String folderName = entry.getValue();
            if (def.chapter.isEmpty()) {
                for (String alias : def.aliases) {
                    String ch = questAliasToChapter.get(alias);
                    if (ch != null && !ch.isEmpty()) {
                        def.chapter = ch;
                        break;
                    }
                }
            }
            if (def.chapter.isEmpty() && folderName != null && !folderName.isEmpty()) {
                String ch = folderToChapter.get(folderName);
                if (ch != null && !ch.isEmpty()) {
                    def.chapter = ch;
                }
            }
            index.register(def);
        }
        return index;
    }

    private static void loadBqDbFile(
            Path file,
            Path sandboxRoot,
            Map<String, String> langMap,
            Map<String, String> langMapLower,
            Map<String, String> questAliasToChapter,
            List<Map.Entry<QuestDef, String>> pendingDefs
    ) {
        if (!isSafeRegularFile(file, sandboxRoot)) return;
        try {
            String raw = readUtf8(file);
            JsonElement el = new JsonParser().parse(raw);
            if (!el.isJsonObject()) return;
            JsonObject root = el.getAsJsonObject();

            for (Map.Entry<String, JsonObject> le : getChildObjects(root, "questLines:9", "questLines")) {
                parseBqQuestLineObj(le.getValue(), null, langMap, langMapLower, questAliasToChapter, null);
            }
            for (Map.Entry<String, JsonObject> le : getChildObjects(root, "questLineDatabase:9", "questLineDatabase")) {
                parseBqQuestLineObj(le.getValue(), null, langMap, langMapLower, questAliasToChapter, null);
            }
            for (Map.Entry<String, JsonObject> qe : getChildObjects(root, "questDatabase:9", "questDatabase")) {
                QuestDef def = buildBqQuestDef(qe.getKey(), qe.getValue(), langMap, langMapLower);
                if (def != null) {
                    pendingDefs.add(new AbstractMap.SimpleEntry<QuestDef, String>(def, ""));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void loadBqQuestLinesDir(
            Path linesDir,
            Path sandboxRoot,
            Map<String, String> langMap,
            Map<String, String> langMapLower,
            Map<String, String> questAliasToChapter,
            Map<String, String> folderToChapter
    ) {
        if (!isSafeDirectory(linesDir, sandboxRoot)) return;
        try (Stream<Path> walk = Files.walk(linesDir, 5)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(sandboxRoot))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted(new Comparator<Path>() {
                        @Override
                        public int compare(Path a, Path b) {
                            // Parse QuestLine.json first so sibling entry files can inherit folderToChapter
                            int pa = "questline.json".equalsIgnoreCase(a.getFileName().toString()) ? 0 : 1;
                            int pb = "questline.json".equalsIgnoreCase(b.getFileName().toString()) ? 0 : 1;
                            if (pa != pb) return Integer.compare(pa, pb);
                            return a.toString().compareTo(b.toString());
                        }
                    })
                    .collect(Collectors.<Path>toList());
            for (Path f : files) {
                try {
                    String raw = readUtf8(f);
                    JsonElement el = new JsonParser().parse(raw);
                    if (!el.isJsonObject()) continue;
                    Path parent = f.getParent();
                    String folderName = (parent != null && !parent.equals(linesDir))
                            ? parent.getFileName().toString() : "";
                    parseBqQuestLineObj(el.getAsJsonObject(), folderName, langMap, langMapLower,
                            questAliasToChapter, folderToChapter);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void parseBqQuestLineObj(
            JsonObject lineObj,
            String folderName,
            Map<String, String> langMap,
            Map<String, String> langMapLower,
            Map<String, String> questAliasToChapter,
            Map<String, String> folderToChapter
    ) {
        JsonObject props = getObject(lineObj, "properties:10", "properties");
        JsonObject bq = props != null ? getObject(props, "betterquesting:10", "betterquesting") : null;
        String rawName = bq != null ? getString(bq, "name:8", "name") : getString(lineObj, "name:8", "name");
        String chapterName = stripMcColors(resolveLang(rawName, langMap, langMapLower)).trim();
        if (chapterName.isEmpty() && folderToChapter != null && folderName != null && !folderName.isEmpty()) {
            // Sibling entry file inside QuestLines/<LineFolder>/ (e.g. { "idHigh:4": ..., "idLow:4": ... })
            String inherited = folderToChapter.get(folderName);
            if (inherited != null && !inherited.isEmpty()) {
                BqIdInfo ref = extractBqIdInfo(lineObj, "", false);
                for (String alias : ref.aliases) {
                    if (!questAliasToChapter.containsKey(alias)) {
                        questAliasToChapter.put(alias, inherited);
                    }
                }
            }
            return;
        }
        if (chapterName.isEmpty()) return;

        if (folderToChapter != null && folderName != null && !folderName.isEmpty()) {
            folderToChapter.put(folderName, chapterName);
        }

        for (Map.Entry<String, JsonObject> qe : getChildObjects(lineObj, "quests:9", "quests")) {
            BqIdInfo ref = extractBqIdInfo(qe.getValue(), qe.getKey(), false);
            for (String alias : ref.aliases) {
                if (!questAliasToChapter.containsKey(alias)) {
                    questAliasToChapter.put(alias, chapterName);
                }
            }
        }
    }

    private static void loadBqSplitQuestsDir(
            Path splitDir,
            Path sandboxRoot,
            Map<String, String> langMap,
            Map<String, String> langMapLower,
            List<Map.Entry<QuestDef, String>> pendingDefs
    ) {
        if (!isSafeDirectory(splitDir, sandboxRoot)) return;
        try (Stream<Path> walk = Files.walk(splitDir, 6)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(sandboxRoot))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted(Comparator.comparing(Path::toString))
                    .collect(Collectors.<Path>toList());
            for (Path f : files) {
                try {
                    String raw = readUtf8(f);
                    JsonElement el = new JsonParser().parse(raw);
                    if (!el.isJsonObject()) continue;
                    String stem = f.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                    Path rel = splitDir.relativize(f);
                    String folderName = rel.getNameCount() >= 2 ? rel.getName(0).toString() : "";
                    QuestDef def = buildBqQuestDef(stem, el.getAsJsonObject(), langMap, langMapLower);
                    if (def != null) {
                        pendingDefs.add(new AbstractMap.SimpleEntry<QuestDef, String>(def, folderName));
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static QuestDef buildBqQuestDef(
            String fallbackKey,
            JsonObject questObj,
            Map<String, String> langMap,
            Map<String, String> langMapLower
    ) {
        BqIdInfo idInfo = extractBqIdInfo(questObj, fallbackKey, false);
        if (idInfo.unresolvedListEntry || idInfo.displayId.isEmpty()) {
            return null;
        }
        JsonObject props = getObject(questObj, "properties:10", "properties");
        JsonObject bq = props != null ? getObject(props, "betterquesting:10", "betterquesting") : null;
        String rawName = bq != null ? getString(bq, "name:8", "name") : "";
        String rawDesc = bq != null ? getString(bq, "desc:8", "desc") : "";
        String title = stripMcColors(resolveLang(rawName, langMap, langMapLower)).trim();
        String desc = stripMcColors(resolveLang(rawDesc, langMap, langMapLower)).trim();
        if (title.isEmpty()) {
            for (String alias : idInfo.aliases) {
                String k = "betterquesting.quest." + alias + ".name";
                String resolved = resolveLang(k, langMap, langMapLower);
                if (!resolved.equals(k)) {
                    title = stripMcColors(resolved).trim();
                    break;
                }
            }
        }
        if (desc.isEmpty()) {
            for (String alias : idInfo.aliases) {
                String k = "betterquesting.quest." + alias + ".desc";
                String resolved = resolveLang(k, langMap, langMapLower);
                if (!resolved.equals(k)) {
                    desc = stripMcColors(resolved).trim();
                    break;
                }
            }
        }

        List<String> reqItems = new ArrayList<String>();
        for (Map.Entry<String, JsonObject> te : getChildObjects(questObj, "tasks:9", "tasks")) {
            for (Map.Entry<String, JsonObject> ie : getChildObjects(te.getValue(), "requiredItems:9", "requiredItems")) {
                JsonObject itemObj = ie.getValue();
                String itemId = getString(itemObj, "id:8", "id");
                if (!itemId.isEmpty() && reqItems.size() < 12) {
                    Long dmgLong = parseLongFieldAny(itemObj, "Damage:2", "Damage:3", "Damage");
                    int dmg = dmgLong != null ? dmgLong.intValue() : 0;
                    Long cntLong = parseLongFieldAny(itemObj, "Count:3", "Count:1", "Count");
                    String cnt = cntLong != null ? String.valueOf(cntLong.longValue()) : "";
                    JsonObject tagObj = getObject(itemObj, "tag:10", "tag");
                    reqItems.add(formatQuestItemEntry(itemId, dmg, cnt, tagObj));
                }
            }
            for (Map.Entry<String, JsonObject> fe : getChildObjects(te.getValue(), "requiredFluids:9", "requiredFluids")) {
                JsonObject fluidObj = fe.getValue();
                String fname = getString(fluidObj, "FluidName:8", "FluidName");
                if (!fname.isEmpty() && reqItems.size() < 12) {
                    Long amt = parseLongFieldAny(fluidObj, "Amount:3", "Amount:4", "Amount");
                    reqItems.add("fluid:" + fname + (amt != null && amt.longValue() > 0L ? " " + amt.longValue() + "mB" : ""));
                }
            }
        }

        if (title.isEmpty() && desc.isEmpty() && reqItems.isEmpty()) {
            return null;
        }
        QuestDef def = new QuestDef(idInfo.displayId, title, desc, "", String.join(", ", reqItems));
        def.aliases.addAll(idInfo.aliases);
        return def;
    }

    /**
     * Extracts canonical display ID and all equivalent Better Questing / BQU aliases from a quest,
     * quest-line ref, or quest-progress JSON object.
     * Supports:
     * - questID:3, integerID:3, id:3
     * - questIDHigh:4 + questIDLow:4, idHigh:4 + idLow:4 (128-bit UUID)
     * - questID:8, uuid:8, id:8 (UUID string, Base64/URL-safe Base64 16-byte UUID, integer string, or custom string ID)
     * - non-NBT filename stems (including GTNH `&lt;Name&gt;-&lt;Base64&gt;.json`)
     * NEVER treats an NBT list entry key such as `"2:10"` (index 2, tag type 10 Compound) as a quest ID!
     */
    private static BqIdInfo extractBqIdInfo(JsonObject obj, String fallbackKey, boolean allowUnresolvedMarker) {
        Set<String> aliases = new LinkedHashSet<String>();
        String preferredIntId = "";
        String preferredUuid = "";
        String preferredStr = "";

        // 1. High/Low 64-bit longs (GTNH BQU / modern BQ 1.7.10 & 1.12.2 UUID representation)
        Long qHigh = parseLongField(obj, "questIDHigh:4", "questIDHigh");
        Long qLow = parseLongField(obj, "questIDLow:4", "questIDLow");
        if (qHigh != null || qLow != null) {
            long hi = qHigh != null ? qHigh.longValue() : 0L;
            long lo = qLow != null ? qLow.longValue() : 0L;
            String uuid = addUuidAliases(hi, lo, aliases);
            if (hi == 0L && lo >= 0L && lo <= Integer.MAX_VALUE) {
                preferredIntId = String.valueOf(lo);
            } else if (preferredUuid.isEmpty()) {
                preferredUuid = uuid;
            }
        }
        Long idHigh = parseLongField(obj, "idHigh:4", "idHigh");
        Long idLow = parseLongField(obj, "idLow:4", "idLow");
        if (idHigh != null || idLow != null) {
            long hi = idHigh != null ? idHigh.longValue() : 0L;
            long lo = idLow != null ? idLow.longValue() : 0L;
            String uuid = addUuidAliases(hi, lo, aliases);
            if (preferredIntId.isEmpty() && hi == 0L && lo >= 0L && lo <= Integer.MAX_VALUE) {
                preferredIntId = String.valueOf(lo);
            } else if (preferredUuid.isEmpty()) {
                preferredUuid = uuid;
            }
        }

        // 2. Integer / string ID fields
        String[] intFields = { "questID:3", "integerID:3", "id:3" };
        for (String f : intFields) {
            String val = getString(obj, f, f);
            if (!val.isEmpty() && !isNbtListEntryKey(val)) {
                String res = addStringOrNumericIdAliases(val, aliases);
                if (preferredIntId.isEmpty() && DIGITS_PATTERN.matcher(res).matches()) preferredIntId = res;
                else if (preferredStr.isEmpty()) preferredStr = res;
            }
        }

        String[] strFields = { "questID:8", "questID", "integerID", "uuid:8", "id:8", "id", "uuid" };
        for (String f : strFields) {
            String val = getString(obj, f, f);
            if (!val.isEmpty() && !isNbtListEntryKey(val)) {
                String res = addStringOrNumericIdAliases(val, aliases);
                if (preferredIntId.isEmpty() && DIGITS_PATTERN.matcher(res).matches()) preferredIntId = res;
                else if (preferredUuid.isEmpty() && DASHED_UUID_PATTERN.matcher(res).matches()) preferredUuid = res.toLowerCase(Locale.ROOT);
                else if (preferredStr.isEmpty()) preferredStr = res;
            }
        }

        // 3. Fallback key / split filename stem (skip NBT list entry keys like "2:10"!)
        if (fallbackKey != null && !fallbackKey.trim().isEmpty()) {
            String fb = fallbackKey.trim();
            if (!isNbtListEntryKey(fb)) {
                // Check GTNH `<QuestName>-<Base64UUID>` suffix first
                Matcher bm = BASE64_SUFFIX_PATTERN.matcher(fb);
                if (bm.find()) {
                    String b64 = bm.group(1);
                    long[] hiLo = tryDecodeBase64Uuid(b64);
                    if (hiLo != null) {
                        String uuid = addUuidAliases(hiLo[0], hiLo[1], aliases);
                        if (preferredIntId.isEmpty() && hiLo[0] == 0L && hiLo[1] >= 0L && hiLo[1] <= Integer.MAX_VALUE) {
                            preferredIntId = String.valueOf(hiLo[1]);
                        } else if (preferredUuid.isEmpty()) {
                            preferredUuid = uuid;
                        }
                    }
                }
                if (aliases.isEmpty()) {
                    String res = addStringOrNumericIdAliases(fb, aliases);
                    if (preferredIntId.isEmpty() && DIGITS_PATTERN.matcher(res).matches()) preferredIntId = res;
                    else if (preferredUuid.isEmpty() && DASHED_UUID_PATTERN.matcher(res).matches()) preferredUuid = res.toLowerCase(Locale.ROOT);
                    else if (preferredStr.isEmpty()) preferredStr = res;
                } else if (tryDecodeBase64Uuid(fb) != null || isUuidLike(fb) || DIGITS_PATTERN.matcher(fb).matches()) {
                    addStringOrNumericIdAliases(fb, aliases);
                }
            }
        }

        String displayId = !preferredIntId.isEmpty() ? preferredIntId
                : (!preferredUuid.isEmpty() ? preferredUuid : preferredStr);

        if (displayId.isEmpty()) {
            if (allowUnresolvedMarker) {
                Matcher nm = fallbackKey != null ? NBT_LIST_KEY_PATTERN.matcher(fallbackKey.trim()) : null;
                String idx = (nm != null && nm.matches()) ? nm.group(1) : "unknown";
                return new BqIdInfo(UNRESOLVED_ENTRY_PREFIX + idx, Collections.<String>emptySet(), true);
            }
            return new BqIdInfo("", Collections.<String>emptySet(), true);
        }
        return new BqIdInfo(displayId, aliases, false);
    }

    private static String addStringOrNumericIdAliases(String raw, Set<String> aliases) {
        String val = raw.trim();
        if (val.isEmpty()) return "";
        aliases.add(val);
        aliases.add(val.toLowerCase(Locale.ROOT));
        if (DIGITS_PATTERN.matcher(val).matches()) {
            try {
                long n = Long.parseLong(val);
                if (n >= 0L) {
                    addUuidAliases(0L, n, aliases);
                    return String.valueOf(n);
                }
            } catch (NumberFormatException ignored) {
            }
            return val;
        }
        if (DASHED_UUID_PATTERN.matcher(val).matches()) {
            try {
                UUID u = UUID.fromString(val);
                return addUuidAliases(u.getMostSignificantBits(), u.getLeastSignificantBits(), aliases);
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (HEX_UUID_PATTERN.matcher(val).matches()) {
            String dashed = val.substring(0, 8) + "-" + val.substring(8, 12) + "-"
                    + val.substring(12, 16) + "-" + val.substring(16, 20) + "-" + val.substring(20);
            try {
                UUID u = UUID.fromString(dashed);
                return addUuidAliases(u.getMostSignificantBits(), u.getLeastSignificantBits(), aliases);
            } catch (IllegalArgumentException ignored) {
            }
        }
        long[] hiLo = tryDecodeBase64Uuid(val);
        if (hiLo != null) {
            return addUuidAliases(hiLo[0], hiLo[1], aliases);
        }
        return val;
    }

    private static String addUuidAliases(long high, long low, Set<String> aliases) {
        String uuidStr = new UUID(high, low).toString().toLowerCase(Locale.ROOT);
        aliases.add(uuidStr);
        aliases.add(uuidStr.replace("-", ""));
        aliases.add("hl:" + high + ":" + low);
        byte[] bytes = ByteBuffer.allocate(16).putLong(high).putLong(low).array();
        String stdB64 = Base64.getEncoder().encodeToString(bytes);
        String urlB64 = stdB64.replace('+', '-').replace('/', '_');
        String stdNoPad = stdB64.replace("=", "");
        String urlNoPad = urlB64.replace("=", "");
        aliases.add(stdB64);
        aliases.add(urlB64);
        aliases.add(stdNoPad);
        aliases.add(urlNoPad);
        if (high == 0L && low >= 0L && low <= Integer.MAX_VALUE) {
            aliases.add(String.valueOf(low));
        }
        return uuidStr;
    }

    private static long[] tryDecodeBase64Uuid(String raw) {
        if (raw == null || !BASE64_ID_PATTERN.matcher(raw).matches()) return null;
        try {
            String norm = raw.replace('-', '+').replace('_', '/');
            int mod = norm.length() % 4;
            if (mod == 2) norm += "==";
            else if (mod == 3) norm += "=";
            else if (mod == 1) return null;
            byte[] bytes = Base64.getDecoder().decode(norm);
            if (bytes.length != 16) return null;
            ByteBuffer bb = ByteBuffer.wrap(bytes);
            return new long[] { bb.getLong(), bb.getLong() };
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static boolean isNbtListEntryKey(String key) {
        return key != null && NBT_LIST_KEY_PATTERN.matcher(key.trim()).matches();
    }

    private static boolean isUuidLike(String s) {
        if (s == null) return false;
        String t = s.trim();
        return DASHED_UUID_PATTERN.matcher(t).matches() || HEX_UUID_PATTERN.matcher(t).matches();
    }

    private static boolean isHexUuid(String normalized) {
        return normalized != null && HEX_UUID_PATTERN.matcher(normalized).matches();
    }

    // -------------------------------------------------------------------------
    // Quest localization (.lang / en_us.json)
    // -------------------------------------------------------------------------

    private static void loadQuestLangFiles(Path gameDir, Map<String, String> langMap, Map<String, String> langMapLower) {
        List<Path> roots = Arrays.asList(
                gameDir.resolve("config").resolve("betterquesting"),
                gameDir.resolve("resources"),
                gameDir.resolve("resourcepacks")
        );
        for (Path root : roots) {
            if (!isSafeDirectory(root, gameDir)) continue;
            try (Stream<Path> walk = Files.walk(root, 6)) {
                List<Path> files = walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> p.toAbsolutePath().normalize().startsWith(gameDir))
                        .filter(p -> {
                            String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                            return n.equals("en_us.lang") || n.equals("en_gb.lang") || n.equals("en_us.json");
                        })
                        .sorted(new Comparator<Path>() {
                            @Override
                            public int compare(Path a, Path b) {
                                // Prefer en_us over en_gb, deterministic order otherwise
                                String na = a.getFileName().toString().toLowerCase(Locale.ROOT);
                                String nb = b.getFileName().toString().toLowerCase(Locale.ROOT);
                                int pa = na.startsWith("en_us") ? 0 : 1;
                                int pb = nb.startsWith("en_us") ? 0 : 1;
                                if (pa != pb) return Integer.compare(pa, pb);
                                return a.toString().compareTo(b.toString());
                            }
                        })
                        .collect(Collectors.<Path>toList());
                for (Path f : files) {
                    String n = f.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (n.endsWith(".lang")) {
                        loadDotLangFile(f, langMap, langMapLower);
                    } else if (n.endsWith(".json")) {
                        loadLangJsonFile(f, langMap, langMapLower);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void loadDotLangFile(Path file, Map<String, String> langMap, Map<String, String> langMapLower) {
        try {
            String raw = readUtf8(file);
            String[] lines = raw.split("\\r?\\n");
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (i == 0 && !line.isEmpty() && line.charAt(0) == '\uFEFF') {
                    line = line.substring(1);
                }
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq).trim();
                String val = line.substring(eq + 1).replace("\\n", " ").replace("\\r", "").replace("%n", " ").trim();
                if (!key.isEmpty() && !val.isEmpty()) {
                    if (!langMap.containsKey(key)) langMap.put(key, val);
                    String lk = key.toLowerCase(Locale.ROOT);
                    if (!langMapLower.containsKey(lk)) langMapLower.put(lk, val);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void loadLangJsonFile(Path file, Map<String, String> langMap, Map<String, String> langMapLower) {
        try {
            String raw = readUtf8(file);
            JsonElement el = new JsonParser().parse(raw);
            if (!el.isJsonObject()) return;
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                if (!e.getValue().isJsonPrimitive()) continue;
                String key = e.getKey().trim();
                String val = e.getValue().getAsString().replace("\\n", " ").replace("\n", " ").replace("%n", " ").trim();
                if (!key.isEmpty() && !val.isEmpty()) {
                    if (!langMap.containsKey(key)) langMap.put(key, val);
                    String lk = key.toLowerCase(Locale.ROOT);
                    if (!langMapLower.containsKey(lk)) langMapLower.put(lk, val);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static String resolveLang(String raw, Map<String, String> langMap, Map<String, String> langMapLower) {
        if (raw == null || raw.isEmpty()) return "";
        String exact = langMap.get(raw);
        if (exact != null) return exact;
        String lower = langMapLower.get(raw.toLowerCase(Locale.ROOT));
        if (lower != null) return lower;
        String trimmed = raw.trim();
        exact = langMap.get(trimmed);
        if (exact != null) return exact;
        lower = langMapLower.get(trimmed.toLowerCase(Locale.ROOT));
        return lower != null ? lower : raw;
    }

    // -------------------------------------------------------------------------
    // Better Questing player progress
    // -------------------------------------------------------------------------

    private static void collectBetterQuestingProgress(
            Path worldDir,
            String requested,
            String liveName,
            Set<String> targetUuids,
            Map<String, String> uuidToName,
            QuestIndex bqIndex,
            List<PlayerProgress> out
    ) {
        Path bqDir = worldDir.resolve("betterquesting");
        if (!isSafeDirectory(bqDir, worldDir)) return;
        List<Path> files = new ArrayList<Path>();
        Path main = bqDir.resolve("QuestProgress.json");
        if (isSafeRegularFile(main, worldDir)) files.add(main);
        Path split = bqDir.resolve("QuestProgress");
        if (isSafeDirectory(split, worldDir)) {
            try (Stream<Path> walk = Files.walk(split, 4)) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> p.toAbsolutePath().normalize().startsWith(worldDir))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                        .sorted(Comparator.comparing(Path::toString))
                        .forEach(files::add);
            } catch (Throwable ignored) {
            }
        }
        Map<String, Set<String>> completedByUuid = new LinkedHashMap<String, Set<String>>();
        Map<String, Set<String>> inProgByUuid = new LinkedHashMap<String, Set<String>>();
        for (Path f : files) {
            try {
                String raw = readUtf8(f);
                JsonElement el = new JsonParser().parse(raw);
                if (!el.isJsonObject()) continue;
                JsonObject root = el.getAsJsonObject();
                List<Map.Entry<String, JsonObject>> entries = getChildObjects(root, "questProgress:9", "questProgress");
                if (!entries.isEmpty()) {
                    for (Map.Entry<String, JsonObject> e : entries) {
                        parseBqProgressObj(e.getKey(), e.getValue(), bqIndex, completedByUuid, inProgByUuid);
                    }
                } else if (root.has("completed:9") || root.has("completed") || root.has("tasks:9") || root.has("tasks")
                        || root.has("progress:9") || root.has("progress") || root.has("questIDHigh:4") || root.has("questID:3")) {
                    String stem = f.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                    parseBqProgressObj(stem, root, bqIndex, completedByUuid, inProgByUuid);
                }
            } catch (Throwable ignored) {
            }
        }
        Set<String> allUuids = new LinkedHashSet<String>(completedByUuid.keySet());
        allUuids.addAll(inProgByUuid.keySet());
        for (String uuidKey : allUuids) {
            String displayName = uuidToName.containsKey(uuidKey) ? uuidToName.get(uuidKey) : "";
            if (!matchesRequestedPlayer(requested, liveName, uuidKey, displayName, targetUuids)) continue;
            Set<String> comp = completedByUuid.containsKey(uuidKey) ? completedByUuid.get(uuidKey) : Collections.<String>emptySet();
            Set<String> prog = new LinkedHashSet<String>();
            if (inProgByUuid.containsKey(uuidKey)) prog.addAll(inProgByUuid.get(uuidKey));
            prog.removeAll(comp);
            String label = formatPlayerLabel(displayName, uuidKey);
            out.add(new PlayerProgress("Better Questing", label, comp, prog));
        }
    }

    private static void parseBqProgressObj(
            String fallbackId,
            JsonObject obj,
            QuestIndex bqIndex,
            Map<String, Set<String>> completedByUuid,
            Map<String, Set<String>> inProgByUuid
    ) {
        BqIdInfo idInfo = extractBqIdInfo(obj, fallbackId, true);
        String qId = bqIndex.canonicalize(idInfo);
        if (qId.isEmpty()) return;

        for (String uuid : extractBqUuidEntries(obj, "completed:9", "completed")) {
            addToSetMap(completedByUuid, uuid, qId);
        }
        for (Map.Entry<String, JsonObject> pe : getChildObjects(obj, "progress:9", "progress")) {
            String uuid = normalizeUuid(pe.getKey());
            if (!isHexUuid(uuid)) uuid = normalizeUuid(getString(pe.getValue(), "uuid:8", "uuid"));
            if (uuid.isEmpty()) continue;
            String flag = getString(pe.getValue(), "completed:1", "completed");
            if ("1".equals(flag) || "true".equalsIgnoreCase(flag)) {
                addToSetMap(completedByUuid, uuid, qId);
            } else {
                addToSetMap(inProgByUuid, uuid, qId);
            }
        }
        for (Map.Entry<String, JsonObject> te : getChildObjects(obj, "tasks:9", "tasks")) {
            JsonObject tObj = te.getValue();
            for (String uuid : extractBqUuidPrimitivesOrObjects(tObj, "completeUsers:9", "completeUsers")) {
                addToSetMap(inProgByUuid, uuid, qId);
            }
            for (Map.Entry<String, JsonObject> up : getChildObjects(tObj, "userProgress:9", "userProgress")) {
                String uuid = normalizeUuid(getString(up.getValue(), "uuid:8", "uuid"));
                if (uuid.isEmpty()) uuid = normalizeUuid(up.getKey());
                if (isHexUuid(uuid)) addToSetMap(inProgByUuid, uuid, qId);
            }
        }
    }

    private static List<String> extractBqUuidEntries(JsonObject parent, String key1, String key2) {
        List<String> out = new ArrayList<String>();
        JsonElement el = getChildElement(parent, key1, key2);
        if (el == null) return out;
        if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                addUuidFromElement(e.getKey(), e.getValue(), out);
            }
        } else if (el.isJsonArray()) {
            for (JsonElement item : el.getAsJsonArray()) {
                addUuidFromElement("", item, out);
            }
        }
        return out;
    }

    private static List<String> extractBqUuidPrimitivesOrObjects(JsonObject parent, String key1, String key2) {
        return extractBqUuidEntries(parent, key1, key2);
    }

    private static void addUuidFromElement(String mapKey, JsonElement val, List<String> out) {
        if (val == null || val.isJsonNull()) return;
        if (val.isJsonObject()) {
            String uuid = normalizeUuid(getString(val.getAsJsonObject(), "uuid:8", "uuid"));
            if (!uuid.isEmpty()) {
                out.add(uuid);
                return;
            }
            String normKey = normalizeUuid(mapKey);
            if (isHexUuid(normKey)) out.add(normKey);
        } else if (val.isJsonPrimitive()) {
            String uuid = normalizeUuid(val.getAsString());
            if (!uuid.isEmpty()) out.add(uuid);
        }
    }

    // -------------------------------------------------------------------------
    // FTB Quests 1.12.2 indexing & progress
    // -------------------------------------------------------------------------

    private static QuestIndex loadFtbQuestsIndex(Path gameDir) {
        QuestIndex index = new QuestIndex();
        if (gameDir == null) return index;
        Path ftbDir = gameDir.resolve("config").resolve("ftbquests");
        if (!isSafeDirectory(ftbDir, gameDir)) return index;

        List<Path> chapterDirs = new ArrayList<Path>();
        try (Stream<Path> walk = Files.walk(ftbDir, 3)) {
            walk.filter(Files::isDirectory)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(gameDir))
                    .filter(p -> "chapters".equalsIgnoreCase(p.getFileName().toString()))
                    .sorted(Comparator.comparing(Path::toString))
                    .forEach(chapterDirs::add);
        } catch (Throwable ignored) {
        }

        if (chapterDirs.isEmpty()) {
            return index;
        }

        for (Path chRoot : chapterDirs) {
            try (Stream<Path> walk = Files.walk(chRoot, 4)) {
                List<Path> files = walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> p.toAbsolutePath().normalize().startsWith(gameDir))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
                        .sorted(Comparator.comparing(Path::toString))
                        .collect(Collectors.<Path>toList());

                Map<Path, String> dirToChapterTitle = new LinkedHashMap<Path, String>();
                // First pass: load chapter titles from chapter.snbt files (FTB Quests 1.12.2 folder layout)
                for (Path f : files) {
                    if ("chapter.snbt".equalsIgnoreCase(f.getFileName().toString())) {
                        String raw = readUtf8(f);
                        String title = stripMcColors(extractSnbtTopLevelString(raw, "title")).trim();
                        if (!title.isEmpty()) {
                            dirToChapterTitle.put(f.getParent(), title);
                        }
                    }
                }
                // Second pass: parse chapter files (inline quests: [...]) and standalone quest .snbt files
                for (Path f : files) {
                    String fn = f.getFileName().toString();
                    String raw = readUtf8(f);
                    if ("chapter.snbt".equalsIgnoreCase(fn)) {
                        String chTitle = dirToChapterTitle.containsKey(f.getParent())
                                ? dirToChapterTitle.get(f.getParent()) : f.getParent().getFileName().toString();
                        parseInlineFtbQuests(raw, chTitle, index);
                    } else if (f.getParent() != null && dirToChapterTitle.containsKey(f.getParent())) {
                        // Individual quest file inside chapters/<dir>/<hexId>.snbt
                        String stem = fn.replaceFirst("(?i)\\.snbt$", "");
                        String chTitle = dirToChapterTitle.get(f.getParent());
                        parseSingleFtbQuestObject(raw, stem, chTitle, index);
                    } else if (f.getParent() != null && f.getParent().equals(chRoot)) {
                        // Single-file chapter: chapters/<name>.snbt
                        String chTitle = stripMcColors(extractSnbtTopLevelString(raw, "title")).trim();
                        if (chTitle.isEmpty()) chTitle = fn.replaceFirst("(?i)\\.snbt$", "");
                        int parsed = parseInlineFtbQuests(raw, chTitle, index);
                        if (parsed == 0) {
                            String stem = fn.replaceFirst("(?i)\\.snbt$", "");
                            String id = extractSnbtTopLevelString(raw, "id");
                            if (id.isEmpty()) id = stem;
                            String desc = extractSnbtDesc(raw);
                            QuestDef def = new QuestDef(id, chTitle, desc, chTitle, String.join(", ", extractSnbtItems(raw)));
                            def.aliases.add(id.toLowerCase(Locale.ROOT));
                            def.aliases.add(stem);
                            index.register(def);
                        }
                    } else {
                        String stem = fn.replaceFirst("(?i)\\.snbt$", "");
                        String chTitle = f.getParent() != null ? f.getParent().getFileName().toString() : "";
                        parseSingleFtbQuestObject(raw, stem, chTitle, index);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return index;
    }

    private static int parseInlineFtbQuests(String chapterSnbt, String chapterTitle, QuestIndex index) {
        String questsArray = extractSnbtTopLevelBlock(chapterSnbt, "quests", '[', ']');
        if (questsArray.isEmpty()) return 0;
        List<String> objects = splitTopLevelBraceObjects(questsArray);
        int count = 0;
        for (String qRaw : objects) {
            if (parseSingleFtbQuestObject(qRaw, "", chapterTitle, index)) {
                count++;
            }
        }
        return count;
    }

    private static boolean parseSingleFtbQuestObject(String raw, String fallbackId, String chapterTitle, QuestIndex index) {
        String id = extractSnbtTopLevelString(raw, "id");
        if (id.isEmpty()) id = extractSnbtTopLevelString(raw, "uid");
        if (id.isEmpty()) id = fallbackId;
        String title = stripMcColors(extractSnbtTopLevelString(raw, "title")).trim();
        String desc = stripMcColors(extractSnbtDesc(raw)).trim();
        List<String> items = extractSnbtItems(raw);
        if (id.isEmpty() || (title.isEmpty() && desc.isEmpty() && items.isEmpty())) {
            return false;
        }
        QuestDef def = new QuestDef(id, title, desc, chapterTitle, String.join(", ", items));
        def.aliases.add(id.toLowerCase(Locale.ROOT));
        if (!fallbackId.isEmpty()) {
            def.aliases.add(fallbackId);
            def.aliases.add(fallbackId.toLowerCase(Locale.ROOT));
        }
        // Also index task UIDs if a progress file references task UIDs
        String tasksBlock = extractSnbtTopLevelBlock(raw, "tasks", '[', ']');
        if (!tasksBlock.isEmpty()) {
            for (String taskObj : splitTopLevelBraceObjects(tasksBlock)) {
                String uid = extractSnbtTopLevelString(taskObj, "uid");
                if (!uid.isEmpty()) {
                    def.aliases.add(uid);
                    def.aliases.add(uid.toLowerCase(Locale.ROOT));
                }
            }
        }
        index.register(def);
        return true;
    }

    private static void collectFtbQuestProgress(
            Path worldDir,
            String requested,
            String liveName,
            Set<String> targetUuids,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName,
            QuestIndex ftbIndex,
            List<PlayerProgress> out
    ) {
        List<Path> dirs = Arrays.asList(
                worldDir.resolve("ftbquests"),
                worldDir.resolve("data").resolve("ftbquests"),
                worldDir.resolve("serverconfig").resolve("ftbquests")
        );
        Set<Path> seen = new LinkedHashSet<Path>();
        for (Path dir : dirs) {
            if (!isSafeDirectory(dir, worldDir)) continue;
            try (Stream<Path> walk = Files.walk(dir, 3)) {
                List<Path> files = walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> p.toAbsolutePath().normalize().startsWith(worldDir))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                        .collect(Collectors.<Path>toList());
                for (Path f : files) {
                    Path norm = f.toAbsolutePath().normalize();
                    if (!seen.add(norm)) continue;
                    String raw = readUtf8(norm);
                    String stem = norm.getFileName().toString().replaceFirst("(?i)\\.snbt$", "");
                    String uuid = extractSnbtTopLevelString(raw, "uuid");
                    if (uuid.isEmpty()) uuid = stem;
                    String name = extractSnbtTopLevelString(raw, "name");
                    String normUuid = normalizeUuid(uuid);
                    if (!name.isEmpty() && isHexUuid(normUuid)) {
                        if (!uuidToName.containsKey(normUuid)) uuidToName.put(normUuid, name);
                        if (!nameToUuid.containsKey(name.toLowerCase(Locale.ROOT))) {
                            nameToUuid.put(name.toLowerCase(Locale.ROOT), normUuid);
                        }
                    }
                    if (name.isEmpty() && uuidToName.containsKey(normUuid)) name = uuidToName.get(normUuid);
                    if (!matchesRequestedPlayer(requested, liveName, normUuid, name, targetUuids)
                            && (requested.isEmpty() || !stem.equalsIgnoreCase(requested))) {
                        continue;
                    }
                    Pattern keyPat = Pattern.compile("(?:^|[,{\\s])(?:\"([^\"]+)\"|([A-Za-z0-9_-]+))\\s*:");
                    Set<String> completed = new LinkedHashSet<String>();
                    for (String k : extractSnbtSectionKeys(raw, "completed", keyPat)) {
                        QuestDef d = ftbIndex.lookup(k);
                        completed.add(d != null ? d.primaryId : k);
                    }
                    Set<String> started = new LinkedHashSet<String>();
                    for (String k : extractSnbtSectionKeys(raw, "started", keyPat)) {
                        QuestDef d = ftbIndex.lookup(k);
                        started.add(d != null ? d.primaryId : k);
                    }
                    started.removeAll(completed);
                    if (!requested.isEmpty() || !completed.isEmpty() || !started.isEmpty()) {
                        String label = formatPlayerLabel(name, normUuid.isEmpty() ? uuid : normUuid);
                        out.add(new PlayerProgress("FTB Quests", label, completed, started));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void loadFtbTeamNames(Path worldDir, Map<String, String> nameToUuid, Map<String, String> uuidToName) {
        List<Path> dirs = Arrays.asList(
                worldDir.resolve("ftbteams"),
                worldDir.resolve("data").resolve("ftbteams")
        );
        for (Path teamsDir : dirs) {
            if (!isSafeDirectory(teamsDir, worldDir)) continue;
            try (Stream<Path> walk = Files.walk(teamsDir, 4)) {
                List<Path> files = walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> p.toAbsolutePath().normalize().startsWith(worldDir))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
                        .collect(Collectors.<Path>toList());
                for (Path f : files) {
                    try {
                        String raw = readUtf8(f);
                        String id = normalizeUuid(extractSnbtTopLevelString(raw, "id"));
                        if (!isHexUuid(id)) {
                            String stem = f.getFileName().toString().replaceFirst("(?i)\\.snbt$", "");
                            if (isHexUuid(normalizeUuid(stem))) id = normalizeUuid(stem);
                        }
                        String name = extractSnbtTopLevelString(raw, "ftbteams:display_name");
                        if (name.isEmpty()) {
                            String props = extractSnbtTopLevelBlock(raw, "properties", '{', '}');
                            if (!props.isEmpty()) {
                                name = extractSnbtTopLevelString(props, "ftbteams:display_name");
                                if (name.isEmpty()) name = extractSnbtTopLevelString(props, "name");
                            }
                        }
                        if (name.isEmpty()) {
                            String extra = extractSnbtTopLevelBlock(raw, "extra", '{', '}');
                            if (!extra.isEmpty()) {
                                name = extractSnbtTopLevelString(extra, "ftbteams:display_name");
                                if (name.isEmpty()) name = extractSnbtTopLevelString(extra, "name");
                            }
                        }
                        if (name.isEmpty()) name = extractSnbtTopLevelString(raw, "player_name");
                        if (name.isEmpty()) name = extractSnbtTopLevelString(raw, "name");
                        if (isHexUuid(id) && !name.isEmpty()) {
                            if (!uuidToName.containsKey(id)) uuidToName.put(id, name);
                            if (!nameToUuid.containsKey(name.toLowerCase(Locale.ROOT))) {
                                nameToUuid.put(name.toLowerCase(Locale.ROOT), id);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    // -------------------------------------------------------------------------
    // HQM 1.12.2 indexing & progress
    // -------------------------------------------------------------------------

    private static QuestIndex loadHqmIndex(Path gameDir) {
        QuestIndex index = new QuestIndex();
        if (gameDir == null) return index;
        Path hqmDir = gameDir.resolve("config").resolve("hqm");
        if (!isSafeDirectory(hqmDir, gameDir)) return index;
        try (Stream<Path> walk = Files.walk(hqmDir, 5)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(gameDir))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted(Comparator.comparing(Path::toString))
                    .collect(Collectors.<Path>toList());
            for (Path f : files) {
                try {
                    String raw = readUtf8(f);
                    JsonElement el = new JsonParser().parse(raw);
                    if (!el.isJsonObject()) continue;
                    JsonObject root = el.getAsJsonObject();
                    if (root.has("sets") && root.get("sets").isJsonArray()) {
                        for (JsonElement se : root.getAsJsonArray("sets")) {
                            if (se.isJsonObject()) parseHqmSetObj(se.getAsJsonObject(), index);
                        }
                    } else if (root.has("quests") && root.get("quests").isJsonArray()) {
                        parseHqmSetObj(root, index);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return index;
    }

    private static void parseHqmSetObj(JsonObject setObj, QuestIndex index) {
        String setName = stripMcColors(getString(setObj, "name", "name")).trim();
        if (!setObj.has("quests") || !setObj.get("quests").isJsonArray()) return;
        for (JsonElement qe : setObj.getAsJsonArray("quests")) {
            if (!qe.isJsonObject()) continue;
            JsonObject qObj = qe.getAsJsonObject();
            String uuid = getString(qObj, "uuid", "uuid");
            String intId = getString(qObj, "id", "id");
            String name = stripMcColors(getString(qObj, "name", "name")).trim();
            String desc = stripMcColors(getString(qObj, "description", "desc")).trim();
            String primaryId = !uuid.isEmpty() ? uuid : (!intId.isEmpty() ? intId : name);
            if (primaryId.isEmpty()) continue;

            List<String> reqItems = new ArrayList<String>();
            if (qObj.has("tasks") && qObj.get("tasks").isJsonArray()) {
                for (JsonElement te : qObj.getAsJsonArray("tasks")) {
                    if (!te.isJsonObject()) continue;
                    JsonObject tObj = te.getAsJsonObject();
                    if (tObj.has("items") && tObj.get("items").isJsonArray()) {
                        for (JsonElement ie : tObj.getAsJsonArray("items")) {
                            if (!ie.isJsonObject()) continue;
                            JsonObject iObj = ie.getAsJsonObject();
                            JsonObject inner = getObject(iObj, "item", "item");
                            String id = inner != null ? getString(inner, "id", "id") : getString(iObj, "id", "id");
                            if (!id.isEmpty() && reqItems.size() < 6) {
                                JsonObject src = inner != null ? inner : iObj;
                                Long dmgLong = parseLongFieldAny(src, "damage", "Damage", "Damage:2");
                                int dmg = dmgLong != null ? dmgLong.intValue() : 0;
                                Long cntLong = parseLongFieldAny(iObj, "required", "amount", "Count");
                                if (cntLong == null) cntLong = parseLongFieldAny(src, "amount", "Count", "Count:3");
                                String cnt = cntLong != null ? String.valueOf(cntLong.longValue()) : "";
                                JsonObject tagObj = getObject(src, "nbt", "tag");
                                if (tagObj == null) tagObj = getObject(src, "tag:10", "nbt");
                                reqItems.add(formatQuestItemEntry(id, dmg, cnt, tagObj));
                            }
                        }
                    }
                }
            }
            QuestDef def = new QuestDef(primaryId, name, desc, setName, String.join(", ", reqItems));
            if (!uuid.isEmpty()) {
                def.aliases.add(uuid);
                def.aliases.add(uuid.toLowerCase(Locale.ROOT));
                def.aliases.add(normalizeUuid(uuid));
            }
            if (!intId.isEmpty()) def.aliases.add(intId);
            if (!name.isEmpty()) {
                def.aliases.add(name);
                def.aliases.add(name.toLowerCase(Locale.ROOT));
            }
            index.register(def);
        }
    }

    private static void collectHqmProgress(
            Path worldDir,
            String requested,
            String liveName,
            Set<String> targetUuids,
            Map<String, String> uuidToName,
            QuestIndex hqmIndex,
            List<PlayerProgress> out
    ) {
        Path hqmPlayers = worldDir.resolve("HardcoreQuesting").resolve("players");
        if (!isSafeDirectory(hqmPlayers, worldDir)) return;
        try (Stream<Path> walk = Files.walk(hqmPlayers, 2)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.toAbsolutePath().normalize().startsWith(worldDir))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted(Comparator.comparing(Path::toString))
                    .collect(Collectors.<Path>toList());
            for (Path f : files) {
                try {
                    String stem = f.getFileName().toString().replaceFirst("(?i)\\.json$", "");
                    String normStem = normalizeUuid(stem);
                    String name = uuidToName.containsKey(normStem) ? uuidToName.get(normStem) : "";
                    if (!matchesRequestedPlayer(requested, liveName, normStem, name, targetUuids)
                            && (requested.isEmpty() || !stem.equalsIgnoreCase(requested))) {
                        continue;
                    }
                    String raw = readUtf8(f);
                    JsonElement el = new JsonParser().parse(raw);
                    if (!el.isJsonObject()) continue;
                    Set<String> comp = new LinkedHashSet<String>();
                    Set<String> prog = new LinkedHashSet<String>();
                    JsonObject root = el.getAsJsonObject();
                    if (root.has("completedQuests") && root.get("completedQuests").isJsonArray()) {
                        for (JsonElement ce : root.getAsJsonArray("completedQuests")) {
                            if (ce.isJsonPrimitive()) {
                                String rawId = ce.getAsString();
                                QuestDef d = hqmIndex.lookup(rawId);
                                if (d == null) d = hqmIndex.lookup(normalizeUuid(rawId));
                                comp.add(d != null ? d.primaryId : rawId);
                            }
                        }
                    }
                    if (!comp.isEmpty() || !requested.isEmpty()) {
                        String label = formatPlayerLabel(name, normStem.isEmpty() ? stem : normStem);
                        out.add(new PlayerProgress("HQM", label, comp, prog));
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // -------------------------------------------------------------------------
    // searchQuests (read_quest_books) sharing the exact same loaders
    // -------------------------------------------------------------------------

    private static void readBetterQuesting(Path gameDir, Path worldDir, String q, int cap, List<String> out) {
        QuestIndex index = loadBetterQuestingIndex(gameDir, worldDir);
        for (QuestDef def : index.defs.values()) {
            if (out.size() >= cap) return;
            String searchable = (def.primaryId + " " + def.title + " " + def.desc + " " + def.chapter + " " + def.reqItems
                    + " " + String.join(" ", def.aliases)).toLowerCase(Locale.ROOT);
            if (!q.isEmpty() && !searchable.contains(q)) continue;
            if (def.title.isEmpty() && def.desc.isEmpty() && def.reqItems.isEmpty()) continue;

            StringBuilder sb = new StringBuilder();
            sb.append("• [BQ #").append(def.primaryId);
            if (!def.chapter.isEmpty()) sb.append(" | ").append(def.chapter);
            sb.append("] ").append(def.title.isEmpty() ? "(Untitled Quest)" : def.title);
            if (!def.reqItems.isEmpty()) sb.append(" | Requires: ").append(def.reqItems);
            if (!def.desc.isEmpty()) {
                String cleanDesc = def.desc.replaceAll("\\s+", " ").trim();
                if (cleanDesc.length() > 180) cleanDesc = cleanDesc.substring(0, 180) + "...";
                sb.append("\n  ").append(cleanDesc);
            }
            out.add(sb.toString());
        }
    }

    private static void readFtbQuests112(Path gameDir, String q, int cap, List<String> out) {
        QuestIndex index = loadFtbQuestsIndex(gameDir);
        for (QuestDef def : index.defs.values()) {
            if (out.size() >= cap) return;
            String searchable = (def.primaryId + " " + def.title + " " + def.desc + " " + def.chapter + " " + def.reqItems)
                    .toLowerCase(Locale.ROOT);
            if (!q.isEmpty() && !searchable.contains(q)) continue;
            StringBuilder sb = new StringBuilder();
            sb.append("• [FTBQuests #").append(def.primaryId);
            if (!def.chapter.isEmpty()) sb.append(" | ").append(def.chapter);
            sb.append("] ").append(def.title.isEmpty() ? "(Untitled Quest)" : def.title);
            if (!def.reqItems.isEmpty()) sb.append(" | Requires: ").append(def.reqItems);
            if (!def.desc.isEmpty()) {
                String cleanDesc = def.desc.replaceAll("\\s+", " ").trim();
                if (cleanDesc.length() > 160) cleanDesc = cleanDesc.substring(0, 160) + "...";
                sb.append("\n  ").append(cleanDesc);
            }
            out.add(sb.toString());
        }
    }

    private static void readHqmQuests(Path gameDir, String q, int cap, List<String> out) {
        QuestIndex index = loadHqmIndex(gameDir);
        for (QuestDef def : index.defs.values()) {
            if (out.size() >= cap) return;
            String searchable = (def.primaryId + " " + def.title + " " + def.desc + " " + def.chapter + " " + def.reqItems)
                    .toLowerCase(Locale.ROOT);
            if (!q.isEmpty() && !searchable.contains(q)) continue;
            StringBuilder sb = new StringBuilder();
            sb.append("• [HQM");
            if (!def.chapter.isEmpty()) sb.append(" | ").append(def.chapter);
            sb.append("] ").append(def.title.isEmpty() ? def.primaryId : def.title);
            if (!def.reqItems.isEmpty()) sb.append(" | Requires: ").append(def.reqItems);
            if (!def.desc.isEmpty()) {
                String cleanDesc = def.desc.replaceAll("\\s+", " ").trim();
                if (cleanDesc.length() > 160) cleanDesc = cleanDesc.substring(0, 160) + "...";
                sb.append("\n  ").append(cleanDesc);
            }
            out.add(sb.toString());
        }
    }

    // -------------------------------------------------------------------------
    // Player name <-> UUID caches
    // -------------------------------------------------------------------------

    private static void loadBqNameCache(
            Path file,
            Path sandboxRoot,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        if (!isSafeRegularFile(file, sandboxRoot)) return;
        try {
            String raw = readUtf8(file);
            JsonElement el = new JsonParser().parse(raw);
            if (!el.isJsonObject()) return;
            JsonObject root = el.getAsJsonObject();
            List<Map.Entry<String, JsonObject>> entries = getChildObjects(root, "nameCache:9", "nameCache");
            if (!entries.isEmpty()) {
                for (Map.Entry<String, JsonObject> e : entries) {
                    String uuid = normalizeUuid(getString(e.getValue(), "uuid:8", "uuid"));
                    String name = getString(e.getValue(), "name:8", "name").trim();
                    putCachePair(uuid, name, nameToUuid, uuidToName);
                }
            } else {
                // Fallback for plain { "<uuid>": "<name>" } map
                for (Map.Entry<String, JsonElement> e : root.entrySet()) {
                    if (!e.getValue().isJsonPrimitive()) continue;
                    String uuid = normalizeUuid(e.getKey());
                    if (!isHexUuid(uuid)) continue;
                    putCachePair(uuid, e.getValue().getAsString().trim(), nameToUuid, uuidToName);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void loadUserCache(
            Path file,
            Path sandboxRoot,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        if (!isSafeRegularFile(file, sandboxRoot)) return;
        try {
            String raw = readUtf8(file);
            JsonElement el = new JsonParser().parse(raw);
            if (!el.isJsonArray()) return;
            for (JsonElement entry : el.getAsJsonArray()) {
                if (!entry.isJsonObject()) continue;
                JsonObject o = entry.getAsJsonObject();
                String name = getString(o, "name", "name").trim();
                String uuid = normalizeUuid(getString(o, "uuid", "uuid"));
                putCachePair(uuid, name, nameToUuid, uuidToName);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void loadForgeUsernameCache(
            Path file,
            Path sandboxRoot,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        if (!isSafeRegularFile(file, sandboxRoot)) return;
        try {
            String raw = readUtf8(file);
            JsonElement el = new JsonParser().parse(raw);
            if (!el.isJsonObject()) return;
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                if (!e.getValue().isJsonPrimitive()) continue;
                String uuid = normalizeUuid(e.getKey());
                if (!isHexUuid(uuid)) continue;
                putCachePair(uuid, e.getValue().getAsString().trim(), nameToUuid, uuidToName);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void putCachePair(
            String uuid,
            String name,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName
    ) {
        if (uuid.isEmpty() || name.isEmpty()) return;
        if (!uuidToName.containsKey(uuid)) uuidToName.put(uuid, name);
        String key = name.toLowerCase(Locale.ROOT);
        if (!nameToUuid.containsKey(key)) nameToUuid.put(key, uuid);
    }

    private static Set<String> resolveTargetUuidKeys(
            String requested,
            Map<String, String> nameToUuid,
            String liveName,
            String normLiveUuid
    ) {
        Set<String> out = new LinkedHashSet<String>();
        if (requested == null || requested.trim().isEmpty()) return out;
        String norm = normalizeUuid(requested);
        if (isHexUuid(norm)) out.add(norm);
        String mapped = nameToUuid.get(requested.trim().toLowerCase(Locale.ROOT));
        if (mapped != null && !mapped.isEmpty()) out.add(mapped);
        if (!liveName.isEmpty() && !normLiveUuid.isEmpty() && requested.trim().equalsIgnoreCase(liveName)) {
            out.add(normLiveUuid);
        }
        return out;
    }

    private static boolean matchesRequestedPlayer(
            String requested,
            String liveName,
            String uuidKey,
            String displayName,
            Set<String> targetUuids
    ) {
        if (requested.isEmpty()) return true;
        if (targetUuids.contains(uuidKey)) return true;
        if (!displayName.isEmpty()) {
            if (displayName.equalsIgnoreCase(requested)) return true;
            if (displayName.toLowerCase(Locale.ROOT).contains(requested.toLowerCase(Locale.ROOT))) return true;
            if (!liveName.isEmpty() && displayName.equalsIgnoreCase(liveName)) return true;
        }
        return false;
    }

    private static String formatPlayerLabel(String displayName, String uuidKey) {
        if (displayName != null && !displayName.isEmpty()) {
            return uuidKey == null || uuidKey.isEmpty() ? displayName : (displayName + " [" + uuidKey + "]");
        }
        return uuidKey == null || uuidKey.isEmpty() ? "Unknown Player" : uuidKey;
    }

    // -------------------------------------------------------------------------
    // SNBT parsing helpers (brace/quote/comment safe, pure Java 8)
    // -------------------------------------------------------------------------

    private static String extractSnbtTopLevelString(String text, String field) {
        int valStart = findSnbtTopLevelFieldValueStart(text, field);
        if (valStart < 0) return "";
        char c = text.charAt(valStart);
        if (c == '"' || c == '\'') {
            return readQuotedString(text, valStart, new int[1]);
        }
        int end = valStart;
        while (end < text.length()) {
            char ch = text.charAt(end);
            if (ch == ',' || ch == '}' || ch == ']' || ch == '\r' || ch == '\n') break;
            end++;
        }
        return text.substring(valStart, end).trim();
    }

    private static String extractSnbtTopLevelBlock(String text, String field, char openChar, char closeChar) {
        int valStart = findSnbtTopLevelFieldValueStart(text, field);
        if (valStart < 0 || text.charAt(valStart) != openChar) return "";
        int close = findMatchingDelimiter(text, valStart, openChar, closeChar);
        return close > valStart ? text.substring(valStart + 1, close) : "";
    }

    private static int findSnbtTopLevelFieldValueStart(String text, String field) {
        if (text == null || field == null || field.isEmpty()) return -1;
        int start = 0;
        int n = text.length();
        while (start < n && Character.isWhitespace(text.charAt(start))) start++;
        int depth = 0;
        int i = start;
        if (i < n && text.charAt(i) == '{') {
            i++;
        }
        while (i < n) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') {
                int[] next = new int[1];
                String maybeKey = readQuotedString(text, i, next);
                if (depth == 0 && field.equals(maybeKey)) {
                    int col = skipWs(text, next[0]);
                    if (col < n && text.charAt(col) == ':') {
                        return skipWs(text, col + 1);
                    }
                }
                i = next[0];
                continue;
            }
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                int nl = text.indexOf('\n', i + 2);
                i = nl < 0 ? n : nl + 1;
                continue;
            }
            if (c == '#') {
                int nl = text.indexOf('\n', i + 1);
                i = nl < 0 ? n : nl + 1;
                continue;
            }
            if (c == '{' || c == '[') {
                depth++;
                i++;
                continue;
            }
            if (c == '}' || c == ']') {
                depth--;
                if (depth < 0) return -1;
                i++;
                continue;
            }
            if (depth == 0 && isSnbtKeyChar(c)) {
                int kStart = i;
                while (i < n && isSnbtKeyChar(text.charAt(i))) i++;
                String key = text.substring(kStart, i);
                int col;
                if (key.endsWith(":")) {
                    key = key.substring(0, key.length() - 1);
                    col = i - 1;
                } else {
                    col = skipWs(text, i);
                }
                if (col < n && text.charAt(col) == ':' && field.equals(key)) {
                    return skipWs(text, col + 1);
                }
                continue;
            }
            i++;
        }
        return -1;
    }

    private static List<String> splitTopLevelBraceObjects(String arrayBody) {
        List<String> out = new ArrayList<String>();
        int n = arrayBody.length();
        int i = 0;
        while (i < n) {
            char c = arrayBody.charAt(i);
            if (c == '"' || c == '\'') {
                int[] next = new int[1];
                readQuotedString(arrayBody, i, next);
                i = next[0];
                continue;
            }
            if (c == '{') {
                int close = findMatchingDelimiter(arrayBody, i, '{', '}');
                if (close < 0) break;
                out.add(arrayBody.substring(i, close + 1));
                i = close + 1;
                continue;
            }
            i++;
        }
        return out;
    }

    private static String extractSnbtDesc(String raw) {
        String arr = extractSnbtTopLevelBlock(raw, "description", '[', ']');
        if (!arr.isEmpty()) {
            List<String> lines = new ArrayList<String>();
            int i = 0;
            while (i < arr.length()) {
                char c = arr.charAt(i);
                if (c == '"' || c == '\'') {
                    int[] next = new int[1];
                    String s = readQuotedString(arr, i, next);
                    if (!s.trim().isEmpty()) lines.add(s.trim());
                    i = next[0];
                } else {
                    i++;
                }
            }
            if (!lines.isEmpty()) return String.join(" ", lines);
        }
        String single = extractSnbtTopLevelString(raw, "description");
        if (!single.isEmpty()) return single;
        return extractSnbtTopLevelString(raw, "subtitle");
    }

    private static List<String> extractSnbtItems(String raw) {
        List<String> items = new ArrayList<String>();
        String tasks = extractSnbtTopLevelBlock(raw, "tasks", '[', ']');
        if (tasks.isEmpty()) return items;
        for (String taskObj : splitTopLevelBraceObjects(tasks)) {
            if (items.size() >= 6) break;
            String taskCount = stripSnbtNumSuffix(extractSnbtTopLevelString(taskObj, "count"));
            String inlineItemObj = extractSnbtTopLevelBlock(taskObj, "item", '{', '}');
            if (!inlineItemObj.isEmpty()) {
                addSnbtItemObj(inlineItemObj, taskCount, items);
                continue;
            }
            String itemsArr = extractSnbtTopLevelBlock(taskObj, "items", '[', ']');
            if (!itemsArr.isEmpty()) {
                for (String entryObj : splitTopLevelBraceObjects(itemsArr)) {
                    if (items.size() >= 6) break;
                    String nestedItem = extractSnbtTopLevelBlock(entryObj, "item", '{', '}');
                    String entryCount = stripSnbtNumSuffix(extractSnbtTopLevelString(entryObj, "count"));
                    String effCount = !entryCount.isEmpty() ? entryCount : taskCount;
                    if (!nestedItem.isEmpty()) {
                        addSnbtItemObj(nestedItem, effCount, items);
                    } else {
                        String strItem = extractSnbtTopLevelString(entryObj, "item");
                        if (!strItem.isEmpty()) {
                            String entry = formatSnbtSimpleItem(strItem, effCount);
                            if (!items.contains(entry)) items.add(entry);
                        } else {
                            addSnbtItemObj(entryObj, effCount, items);
                        }
                    }
                }
                continue;
            }
            String strItem = extractSnbtTopLevelString(taskObj, "item");
            if (!strItem.isEmpty()) {
                String entry = formatSnbtSimpleItem(strItem, taskCount);
                if (!items.contains(entry)) items.add(entry);
            }
        }
        return items;
    }

    private static void addSnbtItemObj(String itemSnbt, String fallbackCount, List<String> out) {
        String id = extractSnbtTopLevelString(itemSnbt, "id");
        if (id.isEmpty()) return;
        String dmgStr = stripSnbtNumSuffix(extractSnbtTopLevelString(itemSnbt, "Damage"));
        int dmg = 0;
        if (!dmgStr.isEmpty()) {
            try { dmg = Integer.parseInt(dmgStr); } catch (NumberFormatException ignored) {}
        }
        String cntStr = stripSnbtNumSuffix(extractSnbtTopLevelString(itemSnbt, "Count"));
        if (cntStr.isEmpty()) cntStr = stripSnbtNumSuffix(extractSnbtTopLevelString(itemSnbt, "count"));
        if (cntStr.isEmpty()) cntStr = fallbackCount;
        String tagBlock = extractSnbtTopLevelBlock(itemSnbt, "tag", '{', '}');
        String nbtSuffix = formatCompactSnbtTag(tagBlock);
        boolean isGt = GregTechMetaItemSupport.isGregTechOrAddonId(id)
                || tagBlock.contains("GT.Tool") || tagBlock.contains("GT.Behaviours")
                || tagBlock.contains("MetaTileEntity") || tagBlock.contains("mMetaTileEntity");
        String key;
        if (isGt) {
            key = id + (dmg == 32767 || dmg < 0 ? "@*" : ("@" + dmg)) + nbtSuffix;
        } else if (dmg > 0 && dmg != 32767) {
            key = id + "@" + dmg + nbtSuffix;
        } else {
            key = id + nbtSuffix;
        }
        if (!cntStr.isEmpty() && !"1".equals(cntStr)) key += " x" + cntStr;
        if (!out.contains(key)) out.add(key);
    }

    private static String formatSnbtSimpleItem(String id, String count) {
        String base = GregTechMetaItemSupport.normalizeQueryToItemKey(id);
        if (base.isEmpty()) base = id.trim();
        if (count != null && !count.isEmpty() && !"1".equals(count)) {
            return base + " x" + count;
        }
        return base;
    }

    private static String formatCompactSnbtTag(String body) {
        if (body == null || body.trim().isEmpty()) return "";
        String compact = body.trim().replaceAll("\\s+", "");
        if (compact.length() > 160) compact = compact.substring(0, 160) + "...";
        return "{" + compact + "}";
    }

    private static String stripSnbtNumSuffix(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.length() > 1) {
            char c = s.charAt(s.length() - 1);
            if (c == 'b' || c == 'B' || c == 's' || c == 'S' || c == 'l' || c == 'L' || c == 'f' || c == 'F' || c == 'd' || c == 'D') {
                String head = s.substring(0, s.length() - 1);
                try {
                    Double.parseDouble(head);
                    return head;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return s;
    }

    private static String formatQuestItemEntry(String itemId, int damage, String countStr, JsonObject tagObj) {
        String key = GregTechMetaItemSupport.formatItemKeyFromJson(itemId, damage, tagObj);
        String displayName = "";
        if (tagObj != null) {
            JsonObject disp = getObject(tagObj, "display:10", "display");
            if (disp != null) {
                displayName = stripMcColors(getString(disp, "Name:8", "Name")).trim();
            }
        }
        if (displayName.isEmpty()) {
            String resolved = GregTechMetaItemSupport.resolveDisplayName(key);
            if (resolved != null && !resolved.isEmpty() && !resolved.equals(key)) {
                displayName = stripMcColors(resolved).trim();
            }
        }
        StringBuilder sb = new StringBuilder(key);
        if (!countStr.isEmpty() && !"1".equals(countStr)) {
            sb.append(" x").append(countStr);
        }
        if (!displayName.isEmpty() && !key.contains(displayName)) {
            sb.append(" (").append(displayName).append(")");
        }
        return sb.toString();
    }

    private static Long parseLongFieldAny(JsonObject parent, String... keys) {
        if (parent == null || keys == null) return null;
        for (String k : keys) {
            Long val = parseLongField(parent, k, k);
            if (val != null) return val;
        }
        return null;
    }

    private static Set<String> extractSnbtSectionKeys(String text, String section, Pattern keyPat) {
        Set<String> out = new LinkedHashSet<String>();
        String body = extractSnbtTopLevelBlock(text, section, '{', '}');
        if (body.isEmpty()) return out;
        Matcher km = keyPat.matcher(body);
        while (km.find()) {
            String key = km.group(1) != null ? km.group(1) : km.group(2);
            if (key != null && !key.isEmpty()) out.add(key);
        }
        return out;
    }

    private static int findMatchingDelimiter(String text, int openIdx, char openChar, char closeChar) {
        int depth = 0;
        int n = text.length();
        for (int i = openIdx; i < n; i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') {
                int[] next = new int[1];
                readQuotedString(text, i, next);
                i = next[0] - 1;
                continue;
            }
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                int nl = text.indexOf('\n', i + 2);
                if (nl < 0) return -1;
                i = nl;
                continue;
            }
            if (c == openChar) depth++;
            else if (c == closeChar) {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static String readQuotedString(String text, int startQuote, int[] nextOut) {
        char quote = text.charAt(startQuote);
        StringBuilder sb = new StringBuilder();
        boolean esc = false;
        int i = startQuote + 1;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (esc) {
                if (c == 'n') sb.append(' ');
                else if (c == 'r') { /* ignore */ }
                else if (c == 't') sb.append(' ');
                else sb.append(c);
                esc = false;
            } else if (c == '\\') {
                esc = true;
            } else if (c == quote) {
                if (nextOut != null) nextOut[0] = i + 1;
                return sb.toString();
            } else {
                sb.append(c);
            }
            i++;
        }
        if (nextOut != null) nextOut[0] = text.length();
        return sb.toString();
    }

    private static boolean isSnbtKeyChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '.' || c == ':';
    }

    private static int skipWs(String text, int idx) {
        int i = idx;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) i++;
        return i;
    }

    // -------------------------------------------------------------------------
    // Generic JSON & filesystem helpers
    // -------------------------------------------------------------------------

    private static JsonElement getChildElement(JsonObject parent, String key1, String key2) {
        if (parent == null) return null;
        if (parent.has(key1) && !parent.get(key1).isJsonNull()) return parent.get(key1);
        if (parent.has(key2) && !parent.get(key2).isJsonNull()) return parent.get(key2);
        return null;
    }

    private static List<Map.Entry<String, JsonObject>> getChildObjects(JsonObject parent, String key1, String key2) {
        List<Map.Entry<String, JsonObject>> out = new ArrayList<Map.Entry<String, JsonObject>>();
        JsonElement el = getChildElement(parent, key1, key2);
        if (el == null) return out;
        if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                if (e.getValue().isJsonObject()) {
                    out.add(new AbstractMap.SimpleEntry<String, JsonObject>(e.getKey(), e.getValue().getAsJsonObject()));
                }
            }
        } else if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                JsonElement item = arr.get(i);
                if (item.isJsonObject()) {
                    out.add(new AbstractMap.SimpleEntry<String, JsonObject>(i + ":10", item.getAsJsonObject()));
                }
            }
        }
        return out;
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

    private static Long parseLongField(JsonObject parent, String key1, String key2) {
        JsonElement el = getChildElement(parent, key1, key2);
        if (el == null || !el.isJsonPrimitive()) return null;
        try {
            if (el.getAsJsonPrimitive().isNumber()) {
                return Long.valueOf(el.getAsLong());
            }
            String s = el.getAsString().trim();
            if (s.endsWith("L") || s.endsWith("l")) s = s.substring(0, s.length() - 1).trim();
            if (s.isEmpty()) return null;
            return Long.valueOf(Long.parseLong(s));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isSafeRegularFile(Path file, Path sandboxRoot) {
        if (file == null || sandboxRoot == null) return false;
        if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) return false;
        return file.toAbsolutePath().normalize().startsWith(sandboxRoot);
    }

    private static boolean isSafeDirectory(Path dir, Path sandboxRoot) {
        if (dir == null || sandboxRoot == null) return false;
        if (!Files.isDirectory(dir) || Files.isSymbolicLink(dir)) return false;
        return dir.toAbsolutePath().normalize().startsWith(sandboxRoot);
    }

    private static String readUtf8(Path file) throws Exception {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    private static String normalizeUuid(String raw) {
        if (raw == null) return "";
        return raw.trim().toLowerCase(Locale.ROOT).replace("-", "");
    }

    private static void addToSetMap(Map<String, Set<String>> map, String key, String value) {
        Set<String> set = map.get(key);
        if (set == null) {
            set = new LinkedHashSet<String>();
            map.put(key, set);
        }
        set.add(value);
    }

    private static String stripMcColors(String s) {
        return s == null ? "" : s.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
    }
}
