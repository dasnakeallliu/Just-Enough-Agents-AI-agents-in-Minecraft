package com.justenoughagents.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import com.justenoughagents.compat.GregTech5MetaItemSupport;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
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
 * Pure Java 8 reader for Minecraft 1.7.10 quest books (Gson 2.2.4 compatible):
 * - Better Questing / GTNH Better Questing (DefaultQuests.json, QuestDatabase.json,
 *   split DefaultQuests/Quests/**, QuestLines/**, .lang / TxLoader localization,
 *   QuestProgress.json & split QuestProgress/**, NameCache.json)
 * - FTB Quests (config/ftbquests/**.snbt + lang/en_us.snbt if present)
 * - HQM (config/hqm/**.json, HardcoreQuesting/players/**.json)
 */
public final class QuestBookReader {
    /** Matches Better Questing NBT TAG_List entry keys like "0:10", "2:10", "14:8" (index:tagType 1..12). */
    private static final Pattern NBT_LIST_ENTRY_KEY = Pattern.compile("^\\d+:(?:1[0-2]|[1-9])$");
    private static final Pattern HEX_UUID_COMPACT = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final Pattern HEX_UUID_HYPHEN = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern SIGNED_LONG_PAIR = Pattern.compile("^-?\\d+:-?\\d+$");
    private static final Pattern DECIMAL_INT = Pattern.compile("^-?\\d+$");
    private static final Pattern TRANSLATION_KEY_LIKE = Pattern.compile("^[A-Za-z0-9_.-]+\\.(?:name|title|desc|subtitle)$");
    private static final Pattern FOLDER_B64_SUFFIX = Pattern.compile("-[A-Za-z0-9_+/-]{22}(?:==)?$");
    private static final Pattern RELEVANT_LANG_KEY = Pattern.compile("^(?:betterquesting|bq_|bq\\.|gtnh\\.quest|gtnh\\.questline|quest\\.|questline\\.)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SNBT_TOP_KEY = Pattern.compile("(?m)^\\s*(?:\"([^\"]+)\"|([A-Za-z0-9_-]+))\\s*:");
    private static final Pattern SNBT_UUID_OR_HEX_ID = Pattern.compile("^[0-9A-Fa-f]{8,32}$");

    private static final String[][] BQ_HIGH_LOW_KEYS = new String[][] {
            { "questIDHigh:4", "questIDLow:4" },
            { "questIDHigh", "questIDLow" },
            { "idHigh:4", "idLow:4" },
            { "idHigh", "idLow" },
            { "lineIDHigh:4", "lineIDLow:4" },
            { "lineIDHigh", "lineIDLow" }
    };

    private static final String[] BQ_SINGLE_ID_KEYS = new String[] {
            "questID:8", "questID:4", "questID:3", "questID",
            "integerID:3", "integerID:4", "integerID",
            "id:8", "id:4", "id:3", "id"
    };

    private QuestBookReader() {
    }

    public static String searchQuests(Path gameDir, String query, int limit) {
        if (gameDir == null) return "Game directory unavailable.";
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(limit <= 0 ? 12 : limit, 25));

        List<String> results = new ArrayList<String>();
        QuestIndex index = buildQuestIndex(gameDir, null);
        searchIndexedBqQuests(index, q, cap, results);
        if (results.size() < cap) {
            readFtbQuests(gameDir, index, q, cap - results.size(), results);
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

    /**
     * Backward-compatible 6-arg overload.
     */
    public static String inspectCompletedQuests(
            Path gameDir,
            Path worldDir,
            String playerNameOrUuid,
            String query,
            String status,
            int limit
    ) {
        return inspectCompletedQuests(gameDir, worldDir, playerNameOrUuid, null, null, query, status, limit);
    }

    /**
     * 7-arg overload accepting a live player username hint (e.g. from {@code EntityPlayer#getCommandSenderName()}).
     */
    public static String inspectCompletedQuests(
            Path gameDir,
            Path worldDir,
            String playerNameOrUuid,
            String livePlayerName,
            String query,
            String status,
            int limit
    ) {
        return inspectCompletedQuests(gameDir, worldDir, playerNameOrUuid, livePlayerName, null, query, status, limit);
    }

    /**
     * Pure Java 8 reader for completed (and optionally in-progress) player quests:
     * - Better Questing / GTNH BQU ({@code <world>/betterquesting/QuestProgress.json} and split {@code QuestProgress/**.json})
     * - FTB Quests ({@code <world>/ftbquests/*.snbt}, {@code data/ftbquests/*.snbt}, {@code serverconfig/ftbquests/*.snbt})
     * - HQM ({@code <world>/HardcoreQuesting/players/*.json})
     * Cross-references quest IDs with titles, chapters, descriptions, and items across
     * {@code DefaultQuests.json}, {@code QuestDatabase.json}, split {@code DefaultQuests/Quests/**},
     * {@code QuestLines/**}, and {@code .lang} localization files, and resolves player usernames via
     * live player hint, {@code NameCache.json}, {@code usercache.json}, FTB Teams/FTB Quests, and HQM.
     */
    public static String inspectCompletedQuests(
            Path gameDir,
            Path worldDir,
            String playerNameOrUuid,
            String livePlayerName,
            String livePlayerUuid,
            String query,
            String status,
            int limit
    ) {
        if (worldDir == null) {
            return "Quest completion data unavailable: no local world save directory is accessible in this context "
                    + "(e.g. you may be connected to a remote multiplayer server).";
        }
        Path normWorld = worldDir.toAbsolutePath().normalize();
        if (!Files.isDirectory(normWorld)) {
            return "Quest completion data unavailable: world directory not found.";
        }
        String requested = playerNameOrUuid == null ? "" : playerNameOrUuid.trim();
        if (requested.contains("..") || requested.contains("/") || requested.contains("\\")) {
            return "Error: invalid player name or UUID.";
        }
        String hintName = livePlayerName == null ? "" : livePlayerName.trim();
        String hintUuid = normalizeUuid(livePlayerUuid);
        String mode = (status == null || status.trim().isEmpty()) ? "completed" : status.trim().toLowerCase(Locale.ROOT);
        if (!"completed".equals(mode) && !"in_progress".equals(mode) && !"all".equals(mode)) {
            mode = "completed";
        }
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(limit <= 0 ? 25 : limit, 60));

        // 1. Build unified quest index (BQ/BQU + QuestLines + .lang + FTB Quests + HQM)
        QuestIndex index = buildQuestIndex(gameDir, normWorld);

        // 2. Load player name <-> UUID caches (live hint -> NameCache.json -> usercache.json -> FTB Teams/Quests -> HQM)
        Map<String, String> nameToUuid = new LinkedHashMap<String, String>();
        Map<String, String> uuidToName = new LinkedHashMap<String, String>();

        if (!hintName.isEmpty()) {
            if (!hintUuid.isEmpty()) {
                registerPlayerMapping(hintUuid, hintName, nameToUuid, uuidToName, true);
            } else if (isUuidLike(requested)) {
                registerPlayerMapping(normalizeUuid(requested), hintName, nameToUuid, uuidToName, true);
            }
        }

        // Better Questing NameCache.json (authoritative per-world BQ cache)
        loadBqNameCache(normWorld.resolve("betterquesting").resolve("NameCache.json"), nameToUuid, uuidToName);
        if (gameDir != null) {
            loadBqNameCache(gameDir.resolve("config").resolve("betterquesting").resolve("NameCache.json"), nameToUuid, uuidToName);
        }

        // Vanilla usercache.json
        if (gameDir != null) loadUserCache(gameDir.resolve("usercache.json"), nameToUuid, uuidToName);
        if (normWorld.getParent() != null) loadUserCache(normWorld.getParent().resolve("usercache.json"), nameToUuid, uuidToName);
        if (normWorld.getParent() != null && normWorld.getParent().getParent() != null) {
            loadUserCache(normWorld.getParent().getParent().resolve("usercache.json"), nameToUuid, uuidToName);
        }

        // FTB Teams & FTB Quests player names
        preloadFtbPlayerNames(normWorld, nameToUuid, uuidToName);

        // HQM player names
        preloadHqmPlayerNames(normWorld, nameToUuid, uuidToName);

        List<PlayerProgress> records = new ArrayList<PlayerProgress>();
        collectBetterQuestingProgress(normWorld, requested, index, nameToUuid, uuidToName, records);
        collectFtbQuestProgress(normWorld, requested, nameToUuid, uuidToName, records);
        collectHqmProgress(normWorld, requested, nameToUuid, uuidToName, records);

        if (records.isEmpty()) {
            boolean hasDir = Files.isDirectory(normWorld.resolve("betterquesting"))
                    || Files.isDirectory(normWorld.resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("data").resolve("ftbquests"))
                    || Files.isDirectory(normWorld.resolve("HardcoreQuesting"));
            if (!hasDir) {
                return "No quest progress files found in this world (checked betterquesting/, ftbquests/, HardcoreQuesting/).";
            }
            if (!requested.isEmpty()) {
                String reqNorm = normalizeUuid(requested);
                String reqName = uuidToName.get(reqNorm);
                String displayReq = (reqName != null && !reqName.isEmpty() && !reqName.equalsIgnoreCase(requested))
                        ? (reqName + " [" + requested + "]") : requested;
                return "No quest progress matched player '" + displayReq + "' in this world.";
            }
            return "Quest progress folders exist, but no player completion entries were found yet.";
        }

        StringBuilder sb = new StringBuilder();
        for (PlayerProgress rec : records) {
            sb.append("=== ").append(rec.source).append(" Progress: ").append(rec.label).append(" ===\n");
            sb.append("Completed: ").append(rec.completedIds.size());
            int totalForSource = "Better Questing".equals(rec.source) ? index.bqUniqueQuests.size()
                    : ("FTB Quests".equals(rec.source) ? index.ftbUniqueCount : index.hqmUniqueCount);
            if (totalForSource > 0) {
                double pct = (rec.completedIds.size() * 100.0) / totalForSource;
                sb.append(" / ").append(totalForSource).append(String.format(Locale.ROOT, " (%.1f%%)", pct));
            }
            sb.append(" | In Progress: ").append(rec.inProgressIds.size()).append("\n");
            if (rec.skippedUnidentifiedEntries > 0) {
                sb.append("Note: ").append(rec.skippedUnidentifiedEntries)
                        .append(" progress entry/entries lacked a quest ID field (NBT list keys like 2:10 were ignored).\n");
            }
            Map<String, QuestDef> lookupMap = "FTB Quests".equals(rec.source) ? index.ftbById
                    : ("HQM".equals(rec.source) ? index.hqmById : null);
            if ("completed".equals(mode) || "all".equals(mode)) {
                appendProgressList(sb, "Completed Quests", rec.completedIds, index, lookupMap, q, cap);
            }
            if ("in_progress".equals(mode) || "all".equals(mode)) {
                appendProgressList(sb, "In-Progress Quests", rec.inProgressIds, index, lookupMap, q, cap);
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    private static final class QuestDef {
        final String canonicalId;
        String displayId;
        String title = "";
        String desc = "";
        String chapter = "";
        String folderChapter = "";
        String items = "";
        final Set<String> aliases = new LinkedHashSet<String>();

        QuestDef(String canonicalId, String displayId) {
            this.canonicalId = canonicalId;
            this.displayId = displayId;
        }
    }

    private static final class QuestIndex {
        final Map<String, String> langMap = new HashMap<String, String>();
        final Map<String, String> langMapLower = new HashMap<String, String>();
        final List<QuestDef> bqUniqueQuests = new ArrayList<QuestDef>();
        final Map<String, QuestDef> bqById = new HashMap<String, QuestDef>();
        final Map<String, QuestDef> bqByIdLower = new HashMap<String, QuestDef>();
        final Map<String, String> bqChapterById = new HashMap<String, String>();
        final Map<String, String> bqChapterByIdLower = new HashMap<String, String>();
        final Map<String, QuestDef> ftbById = new HashMap<String, QuestDef>();
        final Map<String, QuestDef> hqmById = new HashMap<String, QuestDef>();
        int ftbUniqueCount = 0;
        int hqmUniqueCount = 0;

        void putLang(String key, String value, boolean overwrite) {
            if (key == null || value == null) return;
            String k = key.trim();
            if (k.isEmpty()) return;
            if (overwrite || !langMap.containsKey(k)) {
                langMap.put(k, value);
            }
            String kl = k.toLowerCase(Locale.ROOT);
            if (overwrite || !langMapLower.containsKey(kl)) {
                langMapLower.put(kl, value);
            }
        }

        String lookupLang(String key) {
            if (key == null || key.isEmpty()) return null;
            String v = langMap.get(key);
            if (v != null) return v;
            return langMapLower.get(key.toLowerCase(Locale.ROOT));
        }

        QuestDef findBq(String id) {
            if (id == null || id.isEmpty()) return null;
            QuestDef d = bqById.get(id);
            if (d != null) return d;
            return bqByIdLower.get(id.toLowerCase(Locale.ROOT));
        }

        String findBqChapter(String id) {
            if (id == null || id.isEmpty()) return "";
            String c = bqChapterById.get(id);
            if (c != null && !c.isEmpty()) return c;
            String cl = bqChapterByIdLower.get(id.toLowerCase(Locale.ROOT));
            return cl != null ? cl : "";
        }

        void registerBqAliases(QuestDef def, Set<String> aliases) {
            for (String a : aliases) {
                if (a == null || a.isEmpty() || isNbtListEntryKey(a)) continue;
                def.aliases.add(a);
                if (!bqById.containsKey(a)) bqById.put(a, def);
                String al = a.toLowerCase(Locale.ROOT);
                if (!bqByIdLower.containsKey(al)) bqByIdLower.put(al, def);
            }
        }

        void registerChapterAlias(String alias, String chapterName) {
            if (alias == null || alias.isEmpty() || chapterName == null || chapterName.isEmpty() || isNbtListEntryKey(alias)) {
                return;
            }
            if (!bqChapterById.containsKey(alias)) bqChapterById.put(alias, chapterName);
            String al = alias.toLowerCase(Locale.ROOT);
            if (!bqChapterByIdLower.containsKey(al)) bqChapterByIdLower.put(al, chapterName);
            QuestDef d = findBq(alias);
            if (d != null && d.chapter.isEmpty()) {
                d.chapter = chapterName;
            }
        }
    }

    private static final class IdInfo {
        final String canonicalId;
        final String displayId;
        final Set<String> aliases;

        IdInfo(String canonicalId, String displayId, Set<String> aliases) {
            this.canonicalId = canonicalId;
            this.displayId = displayId;
            this.aliases = aliases;
        }
    }

    private static final class PlayerProgress {
        final String source;
        final String label;
        final Set<String> completedIds;
        final Set<String> inProgressIds;
        final int skippedUnidentifiedEntries;

        PlayerProgress(String source, String label, Set<String> completedIds, Set<String> inProgressIds, int skippedUnidentifiedEntries) {
            this.source = source;
            this.label = label;
            this.completedIds = completedIds;
            this.inProgressIds = inProgressIds;
            this.skippedUnidentifiedEntries = skippedUnidentifiedEntries;
        }
    }

    private static QuestIndex buildQuestIndex(Path gameDir, Path worldDir) {
        QuestIndex index = new QuestIndex();
        if (gameDir != null) {
            Path normGame = gameDir.toAbsolutePath().normalize();
            loadLocalizationFiles(normGame, index);
            indexBetterQuesting(normGame, worldDir, index);
            indexFtbQuestDefs(normGame, index);
            indexHqmQuestDefs(normGame, index);
        } else if (worldDir != null) {
            indexBetterQuesting(null, worldDir, index);
        }
        return index;
    }

    private static void loadLocalizationFiles(Path gameDir, QuestIndex index) {
        // 1. General lang/ and resources/betterquesting/lang/ (lower priority)
        loadLangDir(gameDir.resolve("lang"), index, false, false);
        loadLangDir(gameDir.resolve("resources").resolve("betterquesting").resolve("lang"), index, false, true);

        // 2. General resources/*/lang/ filtered strictly to quest keys to stay fast & lightweight
        Path resourcesDir = gameDir.resolve("resources");
        if (isSafeDirectory(resourcesDir, gameDir)) {
            try (Stream<Path> children = Files.list(resourcesDir)) {
                List<Path> dirs = children.filter(p -> isSafeDirectory(p, gameDir))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                        .collect(Collectors.<Path>toList());
                for (Path child : dirs) {
                    String name = child.getFileName().toString().toLowerCase(Locale.ROOT);
                    if ("betterquesting".equals(name)) continue;
                    loadLangDir(child.resolve("lang"), index, true, true);
                }
            } catch (Throwable ignored) {
            }
        }

        // 3. GTNH TxLoader paths
        loadLangDir(gameDir.resolve("config").resolve("txloader").resolve("load").resolve("betterquesting").resolve("lang"), index, false, true);
        loadLangDir(gameDir.resolve("config").resolve("txloader").resolve("forceload").resolve("betterquesting").resolve("lang"), index, false, true);

        // 4. config/betterquesting/lang/ and config/betterquesting/resources/*/lang/ (highest priority)
        Path bqRoot = gameDir.resolve("config").resolve("betterquesting");
        loadLangDir(bqRoot.resolve("lang"), index, false, true);
        Path bqRes = bqRoot.resolve("resources");
        if (isSafeDirectory(bqRes, gameDir)) {
            try (Stream<Path> walk = Files.walk(bqRes, 4)) {
                List<Path> files = walk.filter(p -> isSafeRegularFile(p, gameDir))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".lang"))
                        .sorted(new Comparator<Path>() {
                            @Override
                            public int compare(Path a, Path b) {
                                boolean aEn = a.getFileName().toString().equalsIgnoreCase("en_US.lang");
                                boolean bEn = b.getFileName().toString().equalsIgnoreCase("en_US.lang");
                                if (aEn != bEn) return aEn ? 1 : -1; // en_US last so overwrite=true prefers it
                                return a.toString().compareTo(b.toString());
                            }
                        })
                        .collect(Collectors.<Path>toList());
                for (Path f : files) {
                    parseLangFile(f, index, false, f.getFileName().toString().equalsIgnoreCase("en_US.lang"));
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void loadLangDir(Path dir, QuestIndex index, boolean filterRelevantKeys, boolean overwriteEnUs) {
        if (dir == null || !Files.isDirectory(dir) || Files.isSymbolicLink(dir)) return;
        Path normDir = dir.toAbsolutePath().normalize();
        try (Stream<Path> children = Files.list(normDir)) {
            List<Path> files = children.filter(p -> isSafeRegularFile(p, normDir))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".lang"))
                    .sorted(new Comparator<Path>() {
                        @Override
                        public int compare(Path a, Path b) {
                            boolean aEn = a.getFileName().toString().equalsIgnoreCase("en_US.lang");
                            boolean bEn = b.getFileName().toString().equalsIgnoreCase("en_US.lang");
                            if (aEn != bEn) return aEn ? 1 : -1;
                            return a.getFileName().toString().compareTo(b.getFileName().toString());
                        }
                    })
                    .collect(Collectors.<Path>toList());
            for (Path f : files) {
                boolean isEnUs = f.getFileName().toString().equalsIgnoreCase("en_US.lang");
                parseLangFile(f, index, filterRelevantKeys, overwriteEnUs && isEnUs);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void parseLangFile(Path file, QuestIndex index, boolean filterRelevantKeys, boolean overwrite) {
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String rawLine = lines.get(i);
                if (rawLine == null) continue;
                if (i == 0 && rawLine.startsWith("\uFEFF")) {
                    rawLine = rawLine.substring(1);
                }
                String line = rawLine.trim();
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq).trim();
                if (key.isEmpty()) continue;
                if (filterRelevantKeys && !RELEVANT_LANG_KEY.matcher(key).find()) continue;
                String val = line.substring(eq + 1).replace("\\n", "\n").replace("%n", " ").trim();
                if (!val.isEmpty()) {
                    index.putLang(key, val, overwrite);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void indexBetterQuesting(Path gameDir, Path worldDir, QuestIndex index) {
        List<JsonObject> questLineRoots = new ArrayList<JsonObject>();

        // 1. config/betterquesting/
        if (gameDir != null) {
            Path bqRoot = gameDir.resolve("config").resolve("betterquesting");
            if (isSafeDirectory(bqRoot, gameDir)) {
                readBqDbFile(bqRoot.resolve("DefaultQuests.json"), bqRoot, index, questLineRoots);
                readBqDbFile(bqRoot.resolve("QuestDatabase.json"), bqRoot, index, questLineRoots);
                readBqDbFile(bqRoot.resolve("QuestLines.json"), bqRoot, index, questLineRoots);

                Path splitQuests = bqRoot.resolve("DefaultQuests").resolve("Quests");
                if (isSafeDirectory(splitQuests, gameDir)) {
                    try (Stream<Path> walk = Files.walk(splitQuests, 6)) {
                        List<Path> files = walk.filter(p -> isSafeRegularFile(p, gameDir))
                                .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                                .sorted(Comparator.comparing(Path::toString))
                                .collect(Collectors.<Path>toList());
                        for (Path f : files) {
                            try {
                                String raw = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                                JsonElement el = new JsonParser().parse(raw);
                                if (!el.isJsonObject()) continue;
                                JsonObject obj = el.getAsJsonObject();
                                JsonObject db = getObjectOrNull(obj, "questDatabase:9", "questDatabase");
                                if (db != null) {
                                    indexBqDatabaseEntries(db, index);
                                } else if (obj.has("questDatabase:9") && obj.get("questDatabase:9").isJsonArray()) {
                                    indexBqDatabaseArray(obj.getAsJsonArray("questDatabase:9"), index);
                                } else {
                                    String folderChapter = inferFolderChapterName(splitQuests, f);
                                    String fileStem = stripJsonExt(f.getFileName().toString());
                                    putBqDef(obj, fileStem, folderChapter, index);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }

                Path splitLines = bqRoot.resolve("DefaultQuests").resolve("QuestLines");
                if (isSafeDirectory(splitLines, gameDir)) {
                    Map<Path, List<JsonObject>> linesByFolder = new LinkedHashMap<Path, List<JsonObject>>();
                    try (Stream<Path> walk = Files.walk(splitLines, 6)) {
                        List<Path> files = walk.filter(p -> isSafeRegularFile(p, gameDir))
                                .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                                .sorted(Comparator.comparing(Path::toString))
                                .collect(Collectors.<Path>toList());
                        for (Path f : files) {
                            try {
                                String raw = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                                JsonElement el = new JsonParser().parse(raw);
                                if (el.isJsonObject()) {
                                    JsonObject obj = el.getAsJsonObject();
                                    questLineRoots.add(obj);
                                    Path parent = f.getParent();
                                    if (parent != null) {
                                        List<JsonObject> group = linesByFolder.get(parent);
                                        if (group == null) {
                                            group = new ArrayList<JsonObject>();
                                            linesByFolder.put(parent, group);
                                        }
                                        group.add(obj);
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    // Handle BQU split QuestLines/<LineFolder>/QuestLine.json + sibling entry files without properties:10
                    for (List<JsonObject> group : linesByFolder.values()) {
                        String folderLineName = "";
                        for (JsonObject obj : group) {
                            String candidate = extractBqQuestLineName(obj, "", index);
                            if (!candidate.isEmpty()) {
                                folderLineName = candidate;
                                break;
                            }
                        }
                        if (folderLineName.isEmpty()) continue;
                        for (JsonObject obj : group) {
                            if (getObjectOrNull(obj, "properties:10", "properties") != null) continue;
                            if (obj.has("quests:9") || obj.has("quests")) continue;
                            IdInfo qId = extractBqIdInfo(obj, "", true);
                            if (qId == null) continue;
                            for (String a : qId.aliases) {
                                index.registerChapterAlias(a, folderLineName);
                            }
                        }
                    }
                }
            }
        }

        // 2. <worldDir>/betterquesting/QuestDatabase.json & QuestLines.json (optional per-world override/supplement)
        if (worldDir != null) {
            Path worldBq = worldDir.resolve("betterquesting");
            if (isSafeDirectory(worldBq, worldDir)) {
                readBqDbFile(worldBq.resolve("QuestDatabase.json"), worldDir, index, questLineRoots);
                readBqDbFile(worldBq.resolve("QuestLines.json"), worldDir, index, questLineRoots);
            }
        }

        // 3. Apply authoritative QuestLines -> chapter names after all quests are indexed
        for (JsonObject root : questLineRoots) {
            JsonElement linesEl = getAny(root, "questLines:9", "questLines");
            if (linesEl != null && linesEl.isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : linesEl.getAsJsonObject().entrySet()) {
                    if (e.getValue().isJsonObject()) {
                        indexBqQuestLine(e.getValue().getAsJsonObject(), e.getKey(), index);
                    }
                }
            } else if (linesEl != null && linesEl.isJsonArray()) {
                for (JsonElement le : linesEl.getAsJsonArray()) {
                    if (le.isJsonObject()) {
                        indexBqQuestLine(le.getAsJsonObject(), "", index);
                    }
                }
            } else {
                indexBqQuestLine(root, "", index);
            }
        }

        // 4. Final pass: apply folderChapter fallback only when no QuestLine named the chapter, and resolve .lang keys
        for (QuestDef def : index.bqUniqueQuests) {
            if (def.chapter.isEmpty() && !def.folderChapter.isEmpty()) {
                def.chapter = def.folderChapter;
            }
            if (def.title.isEmpty() || looksLikeUnresolvedLangKey(def.title)) {
                String resolved = resolveBqLangText(def.title, def.aliases, "quest", "name", index);
                if (!resolved.isEmpty()) def.title = stripMcColors(resolved);
            }
            if (def.desc.isEmpty() || looksLikeUnresolvedLangKey(def.desc)) {
                String resolved = resolveBqLangText(def.desc, def.aliases, "quest", "desc", index);
                if (!resolved.isEmpty()) def.desc = stripMcColors(resolved);
            }
        }
    }

    private static void readBqDbFile(Path file, Path allowedRoot, QuestIndex index, List<JsonObject> questLineRoots) {
        if (!isSafeRegularFile(file, allowedRoot)) return;
        try {
            String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            JsonElement el = new JsonParser().parse(raw);
            if (!el.isJsonObject()) return;
            JsonObject root = el.getAsJsonObject();
            JsonElement dbEl = getAny(root, "questDatabase:9", "questDatabase");
            if (dbEl != null && dbEl.isJsonObject()) {
                indexBqDatabaseEntries(dbEl.getAsJsonObject(), index);
            } else if (dbEl != null && dbEl.isJsonArray()) {
                indexBqDatabaseArray(dbEl.getAsJsonArray(), index);
            }
            if (root.has("questLines:9") || root.has("questLines")) {
                questLineRoots.add(root);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void indexBqDatabaseEntries(JsonObject db, QuestIndex index) {
        for (Map.Entry<String, JsonElement> e : db.entrySet()) {
            if (e.getValue().isJsonObject()) {
                String mapKey = e.getKey();
                putBqDef(e.getValue().getAsJsonObject(), isNbtListEntryKey(mapKey) ? "" : mapKey, "", index);
            }
        }
    }

    private static void indexBqDatabaseArray(JsonArray arr, QuestIndex index) {
        for (JsonElement el : arr) {
            if (el.isJsonObject()) {
                putBqDef(el.getAsJsonObject(), "", "", index);
            }
        }
    }

    private static void putBqDef(JsonObject questObj, String fallbackId, String folderChapter, QuestIndex index) {
        IdInfo idInfo = extractBqIdInfo(questObj, fallbackId, false);
        if (idInfo == null) return;

        // Reuse existing QuestDef if any alias already registered
        QuestDef def = null;
        for (String a : idInfo.aliases) {
            QuestDef existing = index.findBq(a);
            if (existing != null) {
                def = existing;
                break;
            }
        }
        if (def == null) {
            def = new QuestDef(idInfo.canonicalId, idInfo.displayId);
            index.bqUniqueQuests.add(def);
        } else if (isUuidLike(def.displayId) && !isUuidLike(idInfo.displayId) && DECIMAL_INT.matcher(idInfo.displayId).matches()) {
            def.displayId = idInfo.displayId;
        }
        index.registerBqAliases(def, idInfo.aliases);

        JsonObject props = getObjectOrNull(questObj, "properties:10", "properties");
        JsonObject bq = props != null ? getObjectOrNull(props, "betterquesting:10", "betterquesting") : null;
        String rawName = bq != null ? getString(bq, "name:8", "name") : "";
        String rawDesc = bq != null ? getString(bq, "desc:8", "desc") : "";

        String resolvedName = resolveBqLangText(rawName, def.aliases, "quest", "name", index);
        if (!resolvedName.isEmpty() && (def.title.isEmpty() || looksLikeUnresolvedLangKey(def.title))) {
            def.title = stripMcColors(resolvedName);
        }
        String resolvedDesc = resolveBqLangText(rawDesc, def.aliases, "quest", "desc", index);
        if (!resolvedDesc.isEmpty() && (def.desc.isEmpty() || looksLikeUnresolvedLangKey(def.desc))) {
            def.desc = stripMcColors(resolvedDesc);
        }

        if (def.chapter.isEmpty()) {
            String mappedChapter = "";
            for (String a : def.aliases) {
                mappedChapter = index.findBqChapter(a);
                if (!mappedChapter.isEmpty()) break;
            }
            if (!mappedChapter.isEmpty()) {
                def.chapter = mappedChapter;
            }
        }
        if (def.folderChapter.isEmpty() && folderChapter != null && !folderChapter.isEmpty()) {
            def.folderChapter = folderChapter;
        }

        if (def.items.isEmpty()) {
            List<String> reqItems = extractBqRequiredItems(questObj, 12);
            if (!reqItems.isEmpty()) {
                def.items = String.join(", ", reqItems);
            }
        }
    }

    private static List<String> extractBqRequiredItems(JsonObject questObj, int maxItems) {
        List<String> reqItems = new ArrayList<String>();
        JsonElement tasksEl = getAny(questObj, "tasks:9", "tasks");
        if (tasksEl == null) return reqItems;
        List<JsonObject> taskObjs = collectChildObjects(tasksEl);
        for (JsonObject tObj : taskObjs) {
            JsonElement reqsEl = getAny(tObj, "requiredItems:9", "requiredItems");
            if (reqsEl != null) {
                for (JsonObject itemObj : collectChildObjects(reqsEl)) {
                    if (reqItems.size() >= maxItems) break;
                    String formatted = formatBqItemEntry(itemObj);
                    if (!formatted.isEmpty()) reqItems.add(formatted);
                }
            }
            // GTNH fluid tasks (bq_standard:fluid): requiredFluids:9 / targetFluid:10
            JsonElement reqFluidsEl = getAny(tObj, "requiredFluids:9", "requiredFluids");
            if (reqFluidsEl != null) {
                for (JsonObject fluidObj : collectChildObjects(reqFluidsEl)) {
                    if (reqItems.size() >= maxItems) break;
                    String formatted = formatBqFluidEntry(fluidObj);
                    if (!formatted.isEmpty()) reqItems.add(formatted);
                }
            }
            JsonObject targetFluid = getObjectOrNull(tObj, "targetFluid:10", "targetFluid");
            if (targetFluid != null && reqItems.size() < maxItems) {
                String formatted = formatBqFluidEntry(targetFluid);
                if (!formatted.isEmpty()) reqItems.add(formatted);
            }
        }
        return reqItems;
    }

    private static String formatBqItemEntry(JsonObject itemObj) {
        String itemId = getString(itemObj, "id:8", "id");
        if (itemId.isEmpty()) return "";
        String dmg = getFirstPrimitive(itemObj, "Damage:2", "Damage:3", "Damage:1", "Damage:4", "Damage");
        String cnt = getFirstPrimitive(itemObj, "Count:3", "Count:1", "Count:2", "Count:4", "Count");
        boolean isGt = GregTech5MetaItemSupport.isGregTechOrAddonKey(itemId);

        boolean hasDmg = !dmg.isEmpty();
        int dmgVal = 0;
        boolean isWildcard = false;
        if (hasDmg) {
            try {
                dmgVal = Integer.parseInt(dmg.trim());
                if (dmgVal == 32767 || dmgVal < 0) isWildcard = true;
            } catch (NumberFormatException ignored) {
                hasDmg = false;
            }
        }

        // Flatten NBT tag:10 compound (stripping Better Questing :type suffixes)
        Map<String, String> flatTag = new LinkedHashMap<String, String>();
        JsonObject tagObj = getObjectOrNull(itemObj, "tag:10", "tag");
        if (tagObj != null) {
            flattenBqTagJson(tagObj, "", 0, flatTag);
        }
        Map<String, String> identityNbt = isGt ? GregTech5MetaItemSupport.filterGtIdentityNbt(flatTag)
                : extractNonGtQuestNbtHints(flatTag);

        String itemKey;
        if (isGt) {
            if (isWildcard) {
                itemKey = GregTech5MetaItemSupport.formatItemKey(itemId, 32767, true, identityNbt);
            } else if (hasDmg) {
                itemKey = GregTech5MetaItemSupport.formatItemKey(itemId, dmgVal, false, identityNbt);
            } else {
                itemKey = itemId + GregTech5MetaItemSupport.formatCanonicalNbt(identityNbt);
            }
        } else {
            String metaPart = (!isWildcard && hasDmg && dmgVal > 0) ? ("@" + dmgVal) : "";
            itemKey = itemId + metaPart + GregTech5MetaItemSupport.formatCanonicalNbt(identityNbt);
        }

        String displayName = GregTech5MetaItemSupport.resolveDisplayName(itemKey);
        StringBuilder sb = new StringBuilder();
        if (!displayName.isEmpty() && !displayName.equals(itemKey)) {
            sb.append(displayName).append(" (").append(itemKey).append(")");
        } else {
            sb.append(itemKey);
        }
        String fluidAmt = flatTag.containsKey("Fluid.Amount") ? flatTag.get("Fluid.Amount") : flatTag.get("Amount");
        if (fluidAmt != null && !fluidAmt.isEmpty()
                && (flatTag.containsKey("FluidName") || flatTag.containsKey("Fluid.FluidName"))) {
            sb.append(" [").append(fluidAmt).append("mB]");
        }
        if (!cnt.isEmpty() && !"1".equals(cnt.trim())) {
            sb.append(" x").append(cnt.trim());
        }
        return sb.toString();
    }

    private static String formatBqFluidEntry(JsonObject fluidObj) {
        String name = getString(fluidObj, "FluidName:8", "FluidName");
        if (name.isEmpty()) return "";
        String amt = getFirstPrimitive(fluidObj, "Amount:3", "Amount:4", "Amount:2", "Amount");
        StringBuilder sb = new StringBuilder("fluid:").append(name);
        if (!amt.isEmpty()) sb.append(" ").append(amt.trim()).append("mB");
        return sb.toString();
    }

    private static Map<String, String> extractNonGtQuestNbtHints(Map<String, String> flatTag) {
        if (flatTag.isEmpty()) return Collections.emptyMap();
        Map<String, String> hints = new LinkedHashMap<String, String>();
        String[] keys = new String[] { "FluidName", "Fluid.FluidName", "display.Name", "Configuration", "mID" };
        for (String k : keys) {
            if (flatTag.containsKey(k)) {
                hints.put(k, flatTag.get(k));
            }
        }
        return hints;
    }

    private static void flattenBqTagJson(JsonObject obj, String prefix, int depth, Map<String, String> out) {
        if (obj == null || depth > 3 || out.size() >= 32) return;
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            if (out.size() >= 32) break;
            String rawKey = e.getKey();
            if (rawKey == null || rawKey.isEmpty() || isNbtListEntryKey(rawKey)) continue;
            String cleanKey = rawKey.replaceFirst(":(?:1[0-2]|[1-9])$", "");
            if (cleanKey.isEmpty()) continue;
            String fullKey = prefix.isEmpty() ? cleanKey : (prefix + "." + cleanKey);
            JsonElement val = e.getValue();
            if (val.isJsonObject()) {
                flattenBqTagJson(val.getAsJsonObject(), fullKey, depth + 1, out);
            } else if (val.isJsonPrimitive()) {
                String str = stripMcColors(val.getAsString());
                if (!str.isEmpty()) out.put(fullKey, str);
            }
        }
    }

    private static String getFirstPrimitive(JsonObject parent, String... keys) {
        if (parent == null || keys == null) return "";
        for (String k : keys) {
            if (parent.has(k) && parent.get(k).isJsonPrimitive()) {
                return parent.get(k).getAsString();
            }
        }
        return "";
    }

    private static String extractBqQuestLineName(JsonObject lineObj, String fallbackKey, QuestIndex index) {
        IdInfo lineId = extractBqIdInfo(lineObj, isNbtListEntryKey(fallbackKey) ? "" : fallbackKey, false);
        JsonObject props = getObjectOrNull(lineObj, "properties:10", "properties");
        JsonObject bq = props != null ? getObjectOrNull(props, "betterquesting:10", "betterquesting") : null;
        String rawName = bq != null ? getString(bq, "name:8", "name") : "";
        Set<String> lineAliases = lineId != null ? lineId.aliases : Collections.<String>emptySet();
        return stripMcColors(resolveBqLangText(rawName, lineAliases, "questline", "name", index)).trim();
    }

    private static void indexBqQuestLine(JsonObject lineObj, String fallbackKey, QuestIndex index) {
        String lineName = extractBqQuestLineName(lineObj, fallbackKey, index);
        if (lineName.isEmpty()) return;

        JsonElement questsEl = getAny(lineObj, "quests:9", "quests");
        if (questsEl == null) return;
        if (questsEl.isJsonObject()) {
            for (Map.Entry<String, JsonElement> qe : questsEl.getAsJsonObject().entrySet()) {
                if (!qe.getValue().isJsonObject()) continue;
                IdInfo qId = extractBqIdInfo(qe.getValue().getAsJsonObject(),
                        isNbtListEntryKey(qe.getKey()) ? "" : qe.getKey(), true);
                if (qId == null) continue;
                for (String a : qId.aliases) {
                    index.registerChapterAlias(a, lineName);
                }
            }
        } else if (questsEl.isJsonArray()) {
            for (JsonElement qe : questsEl.getAsJsonArray()) {
                if (!qe.isJsonObject()) continue;
                IdInfo qId = extractBqIdInfo(qe.getAsJsonObject(), "", true);
                if (qId == null) continue;
                for (String a : qId.aliases) {
                    index.registerChapterAlias(a, lineName);
                }
            }
        }
    }

    private static String inferFolderChapterName(Path splitQuestsRoot, Path questFile) {
        try {
            Path rel = splitQuestsRoot.relativize(questFile);
            if (rel.getNameCount() < 2) return "";
            String folder = rel.getName(0).toString();
            folder = FOLDER_B64_SUFFIX.matcher(folder).replaceFirst("");
            folder = folder.replace('_', ' ').trim();
            return folder;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String resolveBqLangText(
            String raw,
            Set<String> aliases,
            String kind,
            String field,
            QuestIndex index
    ) {
        String trimmed = raw == null ? "" : raw.trim();
        if (!trimmed.isEmpty()) {
            String direct = index.lookupLang(trimmed);
            if (direct != null && !direct.isEmpty()) {
                return direct;
            }
            if (!looksLikeUnresolvedLangKey(trimmed)) {
                return trimmed;
            }
        }
        // Fallback: lookup betterquesting.<kind>.<alias>.<field> etc.
        if (aliases != null && !aliases.isEmpty()) {
            String[] prefixes = "questline".equals(kind)
                    ? new String[] { "betterquesting.questline.", "gtnh.questline.", "bq.questline." }
                    : new String[] { "betterquesting.quest.", "gtnh.quest.", "bq.quest." };
            for (String prefix : prefixes) {
                for (String a : aliases) {
                    String candidate = prefix + a + "." + field;
                    String found = index.lookupLang(candidate);
                    if (found != null && !found.isEmpty()) return found;
                    if (DECIMAL_INT.matcher(a).matches()) {
                        String foundAlt = index.lookupLang("gtnh." + kind + a + "." + field);
                        if (foundAlt != null && !foundAlt.isEmpty()) return foundAlt;
                    }
                }
            }
        }
        return trimmed.isEmpty() ? "" : (looksLikeUnresolvedLangKey(trimmed) ? "" : trimmed);
    }

    private static boolean looksLikeUnresolvedLangKey(String text) {
        if (text == null || text.isEmpty()) return false;
        if (text.indexOf(' ') >= 0) return false;
        return TRANSLATION_KEY_LIKE.matcher(text).matches();
    }

    private static IdInfo extractBqIdInfo(JsonObject obj, String fallbackId, boolean isMapEntryKey) {
        if (obj == null) return null;
        Set<String> aliases = new LinkedHashSet<String>();
        String preferredDisplay = "";
        String canonical = "";

        // 1. Check 128-bit split UUID (questIDHigh:4 + questIDLow:4, idHigh:4 + idLow:4, lineIDHigh:4 + lineIDLow:4)
        for (String[] pair : BQ_HIGH_LOW_KEYS) {
            Long high = parseLongOptional(obj, pair[0]);
            Long low = parseLongOptional(obj, pair[1]);
            if (high != null || low != null) {
                long h = high != null ? high.longValue() : 0L;
                long l = low != null ? low.longValue() : 0L;
                UUID uuid = new UUID(h, l);
                addUuidAliases(uuid, h, l, aliases);
                if (canonical.isEmpty()) canonical = uuid.toString();
                if (preferredDisplay.isEmpty()) preferredDisplay = uuid.toString();
            }
        }

        // 2. Check single ID keys (questID:8, questID:3, questID:4, integerID:3, id:8, id:3, ...)
        for (String key : BQ_SINGLE_ID_KEYS) {
            if (!obj.has(key) || !obj.get(key).isJsonPrimitive()) continue;
            String val = obj.get(key).getAsString().trim();
            if (val.isEmpty()) continue;
            if (isNbtListEntryKey(val) && !key.startsWith("questID") && !key.startsWith("integerID")) {
                continue;
            }
            addParsedIdAliases(val, aliases);
            if (canonical.isEmpty()) {
                canonical = canonicalizeSingleId(val);
            }
            if (DECIMAL_INT.matcher(val).matches()) {
                preferredDisplay = val;
            } else if (preferredDisplay.isEmpty()) {
                preferredDisplay = canonicalizeSingleId(val);
            }
        }

        // 3. Fallback ID (filename stem or map key ONLY if it is NOT an NBT list entry key like "2:10")
        if (aliases.isEmpty() && fallbackId != null) {
            String fb = fallbackId.trim();
            if (!fb.isEmpty() && !isNbtListEntryKey(fb)) {
                UUID fromFb = tryParseUuidOrBase64(fb);
                if (fromFb != null) {
                    addUuidAliases(fromFb, fromFb.getMostSignificantBits(), fromFb.getLeastSignificantBits(), aliases);
                    canonical = fromFb.toString();
                    preferredDisplay = fromFb.toString();
                } else if (!isMapEntryKey) {
                    // Split file stem: check trailing -<base64> (GTNH filenames like "SteamAge-AAAAAAAAAAAAAAAAAAAAAA==")
                    Matcher m = FOLDER_B64_SUFFIX.matcher(fb);
                    if (m.find()) {
                        String tail = m.group().substring(1);
                        UUID tailUuid = tryParseUuidOrBase64(tail);
                        if (tailUuid != null) {
                            addUuidAliases(tailUuid, tailUuid.getMostSignificantBits(), tailUuid.getLeastSignificantBits(), aliases);
                            canonical = tailUuid.toString();
                            preferredDisplay = tailUuid.toString();
                        }
                    }
                    if (aliases.isEmpty() && DECIMAL_INT.matcher(fb).matches()) {
                        aliases.add(fb);
                        canonical = fb;
                        preferredDisplay = fb;
                    }
                }
            }
        }

        if (aliases.isEmpty() || canonical.isEmpty()) return null;
        return new IdInfo(canonical, preferredDisplay.isEmpty() ? canonical : preferredDisplay, aliases);
    }

    private static void addParsedIdAliases(String val, Set<String> aliases) {
        if (val == null) return;
        String trimmed = val.trim();
        if (trimmed.isEmpty()) return;
        UUID uuid = tryParseUuidOrBase64(trimmed);
        if (uuid != null) {
            addUuidAliases(uuid, uuid.getMostSignificantBits(), uuid.getLeastSignificantBits(), aliases);
            return;
        }
        if (SIGNED_LONG_PAIR.matcher(trimmed).matches() && !isNbtListEntryKey(trimmed)) {
            int colon = trimmed.indexOf(':');
            try {
                long h = Long.parseLong(trimmed.substring(0, colon));
                long l = Long.parseLong(trimmed.substring(colon + 1));
                UUID pairUuid = new UUID(h, l);
                addUuidAliases(pairUuid, h, l, aliases);
                return;
            } catch (NumberFormatException ignored) {
            }
        }
        if (!isNbtListEntryKey(trimmed)) {
            aliases.add(trimmed);
            // Only strip trailing :10 when the prefix is NOT purely numeric (so "2:10" is never mutated into "2")
            if (trimmed.endsWith(":10")) {
                String stripped = trimmed.substring(0, trimmed.length() - 3);
                if (!stripped.isEmpty() && !DECIMAL_INT.matcher(stripped).matches()) {
                    aliases.add(stripped);
                }
            }
        }
    }

    private static String canonicalizeSingleId(String val) {
        UUID uuid = tryParseUuidOrBase64(val);
        if (uuid != null) return uuid.toString();
        if (SIGNED_LONG_PAIR.matcher(val).matches() && !isNbtListEntryKey(val)) {
            int colon = val.indexOf(':');
            try {
                long h = Long.parseLong(val.substring(0, colon));
                long l = Long.parseLong(val.substring(colon + 1));
                return new UUID(h, l).toString();
            } catch (NumberFormatException ignored) {
            }
        }
        return val;
    }

    private static void addUuidAliases(UUID uuid, long high, long low, Set<String> aliases) {
        String hyphen = uuid.toString().toLowerCase(Locale.ROOT);
        String compact = hyphen.replace("-", "");
        byte[] bytes = uuidToBytes(high, low);
        String b64Std = Base64.getEncoder().encodeToString(bytes);
        String b64UrlNoPad = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String b64UrlPad = Base64.getUrlEncoder().encodeToString(bytes);
        aliases.add(hyphen);
        aliases.add(compact);
        aliases.add(b64Std);
        aliases.add(b64UrlNoPad);
        aliases.add(b64UrlPad);
        aliases.add(high + ":" + low);
        if (high == 0L && low >= 0L && low <= Integer.MAX_VALUE) {
            aliases.add(String.valueOf(low));
        }
    }

    private static byte[] uuidToBytes(long msb, long lsb) {
        byte[] b = new byte[16];
        for (int i = 7; i >= 0; i--) {
            b[i] = (byte) (msb & 0xFFL);
            msb >>>= 8;
        }
        for (int i = 15; i >= 8; i--) {
            b[i] = (byte) (lsb & 0xFFL);
            lsb >>>= 8;
        }
        return b;
    }

    private static UUID bytesToUuid(byte[] b) {
        long msb = 0L;
        long lsb = 0L;
        for (int i = 0; i < 8; i++) {
            msb = (msb << 8) | (b[i] & 0xFFL);
        }
        for (int i = 8; i < 16; i++) {
            lsb = (lsb << 8) | (b[i] & 0xFFL);
        }
        return new UUID(msb, lsb);
    }

    private static UUID tryParseUuidOrBase64(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (HEX_UUID_HYPHEN.matcher(t).matches()) {
            try {
                return UUID.fromString(t);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        if (HEX_UUID_COMPACT.matcher(t).matches()) {
            try {
                String hyp = t.substring(0, 8) + "-" + t.substring(8, 12) + "-"
                        + t.substring(12, 16) + "-" + t.substring(16, 20) + "-" + t.substring(20, 32);
                return UUID.fromString(hyp);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        if (t.length() >= 22 && t.length() <= 24) {
            byte[] decoded = null;
            try {
                decoded = Base64.getUrlDecoder().decode(t);
            } catch (IllegalArgumentException ignored) {
            }
            if (decoded == null || decoded.length != 16) {
                try {
                    decoded = Base64.getDecoder().decode(t);
                } catch (IllegalArgumentException ignored) {
                }
            }
            if ((decoded == null || decoded.length != 16) && t.length() == 22) {
                try {
                    decoded = Base64.getUrlDecoder().decode(t + "==");
                } catch (IllegalArgumentException ignored) {
                }
            }
            if ((decoded == null || decoded.length != 16) && t.length() == 22) {
                try {
                    decoded = Base64.getDecoder().decode(t + "==");
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (decoded != null && decoded.length == 16) {
                return bytesToUuid(decoded);
            }
        }
        return null;
    }

    private static boolean isNbtListEntryKey(String s) {
        return s != null && NBT_LIST_ENTRY_KEY.matcher(s.trim()).matches();
    }

    private static boolean isUuidLike(String s) {
        if (s == null) return false;
        String t = s.trim();
        return HEX_UUID_HYPHEN.matcher(t).matches() || HEX_UUID_COMPACT.matcher(t).matches();
    }

    private static Long parseLongOptional(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return null;
        try {
            return Long.valueOf(obj.get(key).getAsString().trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static void searchIndexedBqQuests(QuestIndex index, String q, int cap, List<String> out) {
        for (QuestDef def : index.bqUniqueQuests) {
            if (out.size() >= cap) return;
            String hay = (def.displayId + " " + def.chapter + " " + def.title + " " + def.desc + " " + def.items)
                    .toLowerCase(Locale.ROOT);
            if (!q.isEmpty() && !hay.contains(q)) continue;
            if (def.title.isEmpty() && def.desc.isEmpty() && def.items.isEmpty()) continue;

            StringBuilder sb = new StringBuilder();
            sb.append("• [BQ");
            if (!def.chapter.isEmpty()) sb.append(" | ").append(def.chapter);
            if (!def.displayId.isEmpty() && !isNbtListEntryKey(def.displayId)) {
                sb.append(" #").append(shortenDisplayId(def.displayId));
            }
            sb.append("] ").append(def.title.isEmpty() ? "(Untitled Quest)" : def.title);
            if (!def.items.isEmpty()) {
                sb.append(" | Requires: ").append(def.items);
            }
            if (!def.desc.isEmpty()) {
                String cleanDesc = def.desc.replaceAll("\\s+", " ").trim();
                if (cleanDesc.length() > 180) cleanDesc = cleanDesc.substring(0, 180) + "...";
                sb.append("\n  ").append(cleanDesc);
            }
            out.add(sb.toString());
        }
    }

    private static void indexFtbQuestDefs(Path gameDir, QuestIndex index) {
        Path ftbDir = gameDir.resolve("config").resolve("ftbquests");
        if (!isSafeDirectory(ftbDir, gameDir)) return;

        // Load FTB Quests lang/*.snbt (e.g. lang/en_us.snbt) if present
        Map<String, String> ftbLang = new HashMap<String, String>();
        Path langDir = ftbDir.resolve("quests").resolve("lang");
        if (isSafeDirectory(langDir, gameDir)) {
            loadFtbSnbtLang(langDir.resolve("en_us.snbt"), gameDir, ftbLang);
        }

        // Index chapter names and quest titles
        try (Stream<Path> walk = Files.walk(ftbDir, 6)) {
            List<Path> files = walk.filter(p -> isSafeRegularFile(p, gameDir))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
                    .filter(p -> !p.toString().replace('\\', '/').toLowerCase(Locale.ROOT).contains("/lang/"))
                    .sorted(Comparator.comparing(Path::toString))
                    .collect(Collectors.<Path>toList());
            for (Path f : files) {
                try {
                    String raw = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                    String chapId = extractSnbtField(raw, "id");
                    String chapTitle = extractSnbtField(raw, "title");
                    if (chapTitle.isEmpty() && !chapId.isEmpty()) {
                        String lt = ftbLang.get("chapter." + chapId + ".title");
                        if (lt != null) chapTitle = lt;
                    }
                    chapTitle = stripMcColors(chapTitle);
                    String rel = ftbDir.relativize(f).toString().replace('\\', '/');
                    if (rel.contains("chapters/")) {
                        // Parse quest blocks with id: "..." and optional title: "..."
                        Matcher qm = Pattern.compile("(?m)^\\s*id\\s*:\\s*\"([0-9A-Fa-f]{8,32})\"").matcher(raw);
                        while (qm.find()) {
                            String qid = qm.group(1);
                            if (qid.equalsIgnoreCase(chapId)) continue;
                            String title = "";
                            String lt = ftbLang.get("quest." + qid + ".title");
                            if (lt != null && !lt.isEmpty()) {
                                title = lt;
                            } else {
                                int end = Math.min(raw.length(), qm.end() + 400);
                                title = extractSnbtField(raw.substring(qm.start(), end), "title");
                            }
                            if (!title.isEmpty() || !chapTitle.isEmpty()) {
                                QuestDef def = index.ftbById.get(qid.toLowerCase(Locale.ROOT));
                                if (def == null) {
                                    def = new QuestDef(qid, qid);
                                    index.ftbById.put(qid.toLowerCase(Locale.ROOT), def);
                                    index.ftbById.put(qid, def);
                                    index.ftbUniqueCount++;
                                }
                                if (!title.isEmpty()) def.title = stripMcColors(title);
                                if (!chapTitle.isEmpty()) def.chapter = chapTitle;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void loadFtbSnbtLang(Path file, Path allowedRoot, Map<String, String> out) {
        if (!isSafeRegularFile(file, allowedRoot)) return;
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            Pattern p = Pattern.compile("^\\s*(?:\"([^\"]+)\"|([A-Za-z0-9_.-]+))\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
            for (String line : lines) {
                Matcher m = p.matcher(line);
                if (m.find()) {
                    String k = m.group(1) != null ? m.group(1) : m.group(2);
                    String v = unescapeSnbt(m.group(3));
                    if (k != null && !k.isEmpty() && !v.isEmpty()) {
                        out.put(k, v);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void indexHqmQuestDefs(Path gameDir, QuestIndex index) {
        Path hqmDir = gameDir.resolve("config").resolve("hqm");
        if (!isSafeDirectory(hqmDir, gameDir)) return;
        try (Stream<Path> walk = Files.walk(hqmDir, 5)) {
            List<Path> files = walk.filter(p -> isSafeRegularFile(p, gameDir))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted(Comparator.comparing(Path::toString))
                    .collect(Collectors.<Path>toList());
            for (Path f : files) {
                try {
                    String raw = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                    JsonElement el = new JsonParser().parse(raw);
                    if (!el.isJsonObject()) continue;
                    JsonObject root = el.getAsJsonObject();
                    String setName = stripMcColors(getString(root, "name", "name"));
                    if (root.has("quests") && root.get("quests").isJsonArray()) {
                        for (JsonElement qe : root.getAsJsonArray("quests")) {
                            if (!qe.isJsonObject()) continue;
                            JsonObject qo = qe.getAsJsonObject();
                            String id = getString(qo, "uuid", "uuid");
                            if (id.isEmpty()) id = getString(qo, "id", "id");
                            String name = stripMcColors(getString(qo, "name", "name"));
                            if (!id.isEmpty()) {
                                QuestDef def = index.hqmById.get(id);
                                if (def == null) {
                                    def = new QuestDef(id, id);
                                    index.hqmById.put(id, def);
                                    index.hqmById.put(id.toLowerCase(Locale.ROOT), def);
                                    index.hqmUniqueCount++;
                                }
                                if (!name.isEmpty()) def.title = name;
                                if (!setName.isEmpty()) def.chapter = setName;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void appendProgressList(
            StringBuilder sb,
            String heading,
            Set<String> ids,
            QuestIndex index,
            Map<String, QuestDef> sourceOverrideMap,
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
            if (isNbtListEntryKey(id)) continue;
            QuestDef def = sourceOverrideMap != null
                    ? lookupOverride(sourceOverrideMap, id)
                    : index.findBq(id);
            String title = (def != null && !def.title.isEmpty())
                    ? def.title : "";
            String chapter = (def != null && !def.chapter.isEmpty())
                    ? def.chapter : (sourceOverrideMap == null ? index.findBqChapter(id) : "");
            String items = (def != null && !def.items.isEmpty()) ? def.items : "";
            String shownId = (def != null && !def.displayId.isEmpty()) ? def.displayId : id;
            String shortId = shortenDisplayId(shownId);

            String labelTitle = title.isEmpty()
                    ? ("(unresolved title, ID " + shortId + ")")
                    : title;
            String hay = (id + " " + shownId + " " + chapter + " " + title + " " + items).toLowerCase(Locale.ROOT);
            if (!q.isEmpty() && !hay.contains(q)) continue;
            matched++;
            if (rows.size() < cap) {
                StringBuilder row = new StringBuilder();
                row.append(" - ");
                if (!chapter.isEmpty()) {
                    row.append("[").append(chapter).append("] ");
                }
                row.append(labelTitle);
                if (!title.isEmpty() && !shortId.isEmpty() && !isNbtListEntryKey(shortId)) {
                    row.append(" (ID ").append(shortId).append(")");
                }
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

    private static QuestDef lookupOverride(Map<String, QuestDef> map, String id) {
        QuestDef d = map.get(id);
        if (d != null) return d;
        return map.get(id.toLowerCase(Locale.ROOT));
    }

    private static String shortenDisplayId(String id) {
        if (id == null) return "";
        if (id.length() > 14 && isUuidLike(id)) {
            if (id.startsWith("00000000-")) {
                return id;
            }
            return id.substring(0, 8) + "...";
        }
        return id;
    }

    private static void collectBetterQuestingProgress(
            Path worldDir,
            String requested,
            QuestIndex index,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName,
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
                walk.filter(p -> isSafeRegularFile(p, worldDir))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                        .sorted(Comparator.comparing(Path::toString))
                        .forEach(files::add);
            } catch (Throwable ignored) {
            }
        }
        Map<String, Set<String>> completedByUuid = new LinkedHashMap<String, Set<String>>();
        Map<String, Set<String>> inProgByUuid = new LinkedHashMap<String, Set<String>>();
        Map<String, Integer> skippedByUuid = new LinkedHashMap<String, Integer>();

        for (Path f : files) {
            try {
                String raw = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                JsonElement el = new JsonParser().parse(raw);
                if (!el.isJsonObject()) continue;
                JsonObject root = el.getAsJsonObject();
                JsonElement qpEl = getAny(root, "questProgress:9", "questProgress");
                if (qpEl != null && qpEl.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> e : qpEl.getAsJsonObject().entrySet()) {
                        if (e.getValue().isJsonObject()) {
                            parseBqProgressObj(e.getKey(), true, e.getValue().getAsJsonObject(),
                                    index, completedByUuid, inProgByUuid, skippedByUuid);
                        }
                    }
                } else if (qpEl != null && qpEl.isJsonArray()) {
                    for (JsonElement qe : qpEl.getAsJsonArray()) {
                        if (qe.isJsonObject()) {
                            parseBqProgressObj("", true, qe.getAsJsonObject(),
                                    index, completedByUuid, inProgByUuid, skippedByUuid);
                        }
                    }
                } else {
                    String stem = stripJsonExt(f.getFileName().toString());
                    parseBqProgressObj(stem, false, root,
                            index, completedByUuid, inProgByUuid, skippedByUuid);
                }
            } catch (Throwable ignored) {
            }
        }

        Set<String> targetUuids = resolveTargetUuidKeys(requested, nameToUuid);
        Set<String> allUuids = new LinkedHashSet<String>(completedByUuid.keySet());
        allUuids.addAll(inProgByUuid.keySet());
        allUuids.addAll(skippedByUuid.keySet());
        for (String uuidKey : allUuids) {
            String displayName = uuidToName.containsKey(uuidKey) ? uuidToName.get(uuidKey) : "";
            if (!requested.isEmpty()) {
                boolean hit = targetUuids.contains(uuidKey)
                        || (!displayName.isEmpty() && displayName.equalsIgnoreCase(requested))
                        || (!displayName.isEmpty() && displayName.toLowerCase(Locale.ROOT).contains(requested.toLowerCase(Locale.ROOT)));
                if (!hit) continue;
            }
            Set<String> comp = completedByUuid.containsKey(uuidKey) ? completedByUuid.get(uuidKey) : Collections.<String>emptySet();
            Set<String> prog = new LinkedHashSet<String>();
            if (inProgByUuid.containsKey(uuidKey)) prog.addAll(inProgByUuid.get(uuidKey));
            prog.removeAll(comp);
            int skipped = skippedByUuid.containsKey(uuidKey) ? skippedByUuid.get(uuidKey).intValue() : 0;
            String label = displayName.isEmpty() ? uuidKey : (displayName + " [" + uuidKey + "]");
            out.add(new PlayerProgress("Better Questing", label, comp, prog, skipped));
        }
    }

    private static void parseBqProgressObj(
            String fallbackId,
            boolean isMapEntryKey,
            JsonObject obj,
            QuestIndex index,
            Map<String, Set<String>> completedByUuid,
            Map<String, Set<String>> inProgByUuid,
            Map<String, Integer> skippedByUuid
    ) {
        IdInfo idInfo = extractBqIdInfo(obj, fallbackId, isMapEntryKey);
        String canonicalQuestId = "";
        if (idInfo != null) {
            QuestDef matched = null;
            for (String a : idInfo.aliases) {
                matched = index.findBq(a);
                if (matched != null) break;
            }
            canonicalQuestId = matched != null ? matched.canonicalId : idInfo.canonicalId;
        }

        // Gather completed and in-progress UUIDs for this entry
        Set<String> compUuids = new LinkedHashSet<String>();
        Set<String> progUuids = new LinkedHashSet<String>();

        JsonElement completedEl = getAny(obj, "completed:9", "completed");
        if (completedEl != null) {
            if (completedEl.isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : completedEl.getAsJsonObject().entrySet()) {
                    JsonElement v = e.getValue();
                    String uuid = "";
                    if (v.isJsonObject()) {
                        uuid = normalizeUuid(getString(v.getAsJsonObject(), "uuid:8", "uuid"));
                        if (uuid.isEmpty() && isUuidLike(e.getKey())) uuid = normalizeUuid(e.getKey());
                    } else if (v.isJsonPrimitive()) {
                        uuid = normalizeUuid(v.getAsString());
                    }
                    if (!uuid.isEmpty() && isUuidLike(uuid)) compUuids.add(uuid);
                }
            } else if (completedEl.isJsonArray()) {
                for (JsonElement ce : completedEl.getAsJsonArray()) {
                    String uuid = "";
                    if (ce.isJsonObject()) {
                        uuid = normalizeUuid(getString(ce.getAsJsonObject(), "uuid:8", "uuid"));
                    } else if (ce.isJsonPrimitive()) {
                        uuid = normalizeUuid(ce.getAsString());
                    }
                    if (!uuid.isEmpty() && isUuidLike(uuid)) compUuids.add(uuid);
                }
            }
        }

        JsonElement progressEl = getAny(obj, "progress:9", "progress");
        if (progressEl != null && progressEl.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : progressEl.getAsJsonObject().entrySet()) {
                if (!e.getValue().isJsonObject()) continue;
                String uuid = normalizeUuid(e.getKey());
                if (!isUuidLike(uuid)) continue;
                String flag = getString(e.getValue().getAsJsonObject(), "completed:1", "completed");
                if ("1".equals(flag) || "true".equalsIgnoreCase(flag)) {
                    compUuids.add(uuid);
                } else {
                    progUuids.add(uuid);
                }
            }
        }

        JsonElement tasksEl = getAny(obj, "tasks:9", "tasks");
        if (tasksEl != null) {
            for (JsonObject tObj : collectChildObjects(tasksEl)) {
                JsonElement completeUsersEl = getAny(tObj, "completeUsers:9", "completeUsers");
                if (completeUsersEl != null) {
                    if (completeUsersEl.isJsonObject()) {
                        for (Map.Entry<String, JsonElement> ue : completeUsersEl.getAsJsonObject().entrySet()) {
                            if (ue.getValue().isJsonPrimitive()) {
                                String uuid = normalizeUuid(ue.getValue().getAsString());
                                if (isUuidLike(uuid)) progUuids.add(uuid);
                            }
                        }
                    } else if (completeUsersEl.isJsonArray()) {
                        for (JsonElement ue : completeUsersEl.getAsJsonArray()) {
                            if (ue.isJsonPrimitive()) {
                                String uuid = normalizeUuid(ue.getAsString());
                                if (isUuidLike(uuid)) progUuids.add(uuid);
                            }
                        }
                    }
                }
                JsonElement userProgEl = getAny(tObj, "userProgress:9", "userProgress");
                if (userProgEl != null) {
                    for (JsonObject upObj : collectChildObjects(userProgEl)) {
                        String uuid = normalizeUuid(getString(upObj, "uuid:8", "uuid"));
                        if (isUuidLike(uuid)) progUuids.add(uuid);
                    }
                }
            }
        }

        if (canonicalQuestId.isEmpty() || isNbtListEntryKey(canonicalQuestId)) {
            // Never fabricate "#2:10" from an NBT list entry key; record transparent count instead
            Set<String> all = new LinkedHashSet<String>(compUuids);
            all.addAll(progUuids);
            for (String u : all) {
                Integer prev = skippedByUuid.get(u);
                skippedByUuid.put(u, prev == null ? 1 : prev + 1);
            }
            return;
        }

        for (String u : compUuids) addToSetMap(completedByUuid, u, canonicalQuestId);
        for (String u : progUuids) addToSetMap(inProgByUuid, u, canonicalQuestId);
    }

    private static void collectFtbQuestProgress(
            Path worldDir,
            String requested,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName,
            List<PlayerProgress> out
    ) {
        List<Path> dirs = Arrays.asList(
                worldDir.resolve("ftbquests"),
                worldDir.resolve("data").resolve("ftbquests"),
                worldDir.resolve("serverconfig").resolve("ftbquests")
        );
        Set<String> targetUuids = resolveTargetUuidKeys(requested, nameToUuid);
        Set<Path> seen = new LinkedHashSet<Path>();
        for (Path dir : dirs) {
            if (!isSafeDirectory(dir, worldDir)) continue;
            try (Stream<Path> walk = Files.walk(dir, 3)) {
                List<Path> files = walk.filter(p -> isSafeRegularFile(p, worldDir))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                        .collect(Collectors.<Path>toList());
                for (Path f : files) {
                    Path norm = f.toAbsolutePath().normalize();
                    if (!seen.add(norm)) continue;
                    String raw = new String(Files.readAllBytes(norm), StandardCharsets.UTF_8);
                    String stem = norm.getFileName().toString().replaceFirst("(?i)\\.snbt$", "");
                    String uuid = extractSnbtField(raw, "uuid");
                    if (uuid.isEmpty()) uuid = stem;
                    String name = extractSnbtField(raw, "name");
                    String normUuid = normalizeUuid(uuid);
                    if (name.isEmpty() && uuidToName.containsKey(normUuid)) name = uuidToName.get(normUuid);
                    if (!requested.isEmpty()) {
                        boolean hit = targetUuids.contains(normUuid)
                                || (!name.isEmpty() && name.equalsIgnoreCase(requested))
                                || stem.equalsIgnoreCase(requested)
                                || (!name.isEmpty() && name.toLowerCase(Locale.ROOT).contains(requested.toLowerCase(Locale.ROOT)));
                        if (!hit) continue;
                    }
                    Set<String> completed = extractSnbtSectionKeys(raw, "completed", SNBT_TOP_KEY);
                    Set<String> started = extractSnbtSectionKeys(raw, "started", SNBT_TOP_KEY);
                    started.removeAll(completed);
                    if (!requested.isEmpty() || !completed.isEmpty() || !started.isEmpty()) {
                        String label = name.isEmpty() ? uuid : (name + " [" + uuid + "]");
                        out.add(new PlayerProgress("FTB Quests", label, completed, started, 0));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void collectHqmProgress(
            Path worldDir,
            String requested,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName,
            List<PlayerProgress> out
    ) {
        Path hqmPlayers = worldDir.resolve("HardcoreQuesting").resolve("players");
        if (!isSafeDirectory(hqmPlayers, worldDir)) return;
        Set<String> targetUuids = resolveTargetUuidKeys(requested, nameToUuid);
        try (Stream<Path> walk = Files.walk(hqmPlayers, 2)) {
            List<Path> files = walk.filter(p -> isSafeRegularFile(p, worldDir))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted(Comparator.comparing(Path::toString))
                    .collect(Collectors.<Path>toList());
            for (Path f : files) {
                try {
                    String raw = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                    JsonElement el = new JsonParser().parse(raw);
                    if (!el.isJsonObject()) continue;
                    JsonObject root = el.getAsJsonObject();
                    String stem = stripJsonExt(f.getFileName().toString());
                    String normStem = normalizeUuid(stem);
                    String name = getString(root, "name", "playerName");
                    if (name.isEmpty() && uuidToName.containsKey(normStem)) name = uuidToName.get(normStem);
                    if (name.isEmpty() && !isUuidLike(stem)) name = stem;
                    if (!requested.isEmpty()) {
                        boolean hit = targetUuids.contains(normStem) || stem.equalsIgnoreCase(requested)
                                || (!name.isEmpty() && name.equalsIgnoreCase(requested));
                        if (!hit) continue;
                    }
                    Set<String> comp = new LinkedHashSet<String>();
                    Set<String> prog = new LinkedHashSet<String>();
                    if (root.has("completedQuests") && root.get("completedQuests").isJsonArray()) {
                        JsonArray arr = root.getAsJsonArray("completedQuests");
                        for (JsonElement ce : arr) {
                            if (ce.isJsonPrimitive()) comp.add(ce.getAsString());
                        }
                    }
                    if (!comp.isEmpty() || !requested.isEmpty()) {
                        String label = name.isEmpty() ? stem : (name + " [" + stem + "]");
                        out.add(new PlayerProgress("HQM", label, comp, prog, 0));
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Set<String> extractSnbtSectionKeys(String text, String section, Pattern keyPat) {
        Set<String> out = new LinkedHashSet<String>();
        Pattern p = Pattern.compile("(?m)^\\s*" + Pattern.quote(section) + "\\s*:\\s*\\{");
        Matcher m = p.matcher(text);
        if (!m.find()) return out;
        int open = text.indexOf('{', m.start());
        if (open < 0) return out;
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        int close = -1;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (esc) { esc = false; continue; }
            if (c == '\\' && inStr) { esc = true; continue; }
            if (c == '"') { inStr = !inStr; continue; }
            if (inStr) continue;
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) { close = i; break; }
            }
        }
        if (close <= open) return out;
        String body = text.substring(open + 1, close);
        Matcher km = keyPat.matcher(body);
        while (km.find()) {
            String key = km.group(1) != null ? km.group(1) : km.group(2);
            if (key != null && !key.isEmpty()) out.add(key);
        }
        return out;
    }

    private static void loadBqNameCache(Path file, Map<String, String> nameToUuid, Map<String, String> uuidToName) {
        if (file == null || !Files.isRegularFile(file) || Files.isSymbolicLink(file)) return;
        try {
            String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            JsonElement el = new JsonParser().parse(raw);
            if (!el.isJsonObject()) return;
            JsonObject root = el.getAsJsonObject();
            JsonElement nc = getAny(root, "nameCache:9", "nameCache");
            if (nc == null) return;
            if (nc.isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : nc.getAsJsonObject().entrySet()) {
                    JsonElement val = e.getValue();
                    if (val.isJsonObject()) {
                        JsonObject o = val.getAsJsonObject();
                        String uuid = normalizeUuid(getString(o, "uuid:8", "uuid"));
                        if (uuid.isEmpty() && isUuidLike(e.getKey())) uuid = normalizeUuid(e.getKey());
                        String name = getString(o, "name:8", "name");
                        registerPlayerMapping(uuid, name, nameToUuid, uuidToName, false);
                    } else if (val.isJsonPrimitive() && isUuidLike(e.getKey())) {
                        registerPlayerMapping(normalizeUuid(e.getKey()), val.getAsString(), nameToUuid, uuidToName, false);
                    }
                }
            } else if (nc.isJsonArray()) {
                for (JsonElement entry : nc.getAsJsonArray()) {
                    if (!entry.isJsonObject()) continue;
                    JsonObject o = entry.getAsJsonObject();
                    String uuid = normalizeUuid(getString(o, "uuid:8", "uuid"));
                    String name = getString(o, "name:8", "name");
                    registerPlayerMapping(uuid, name, nameToUuid, uuidToName, false);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void loadUserCache(Path file, Map<String, String> nameToUuid, Map<String, String> uuidToName) {
        if (file == null || !Files.isRegularFile(file) || Files.isSymbolicLink(file)) return;
        try {
            String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            JsonElement el = new JsonParser().parse(raw);
            if (!el.isJsonArray()) return;
            for (JsonElement entry : el.getAsJsonArray()) {
                if (!entry.isJsonObject()) continue;
                JsonObject o = entry.getAsJsonObject();
                String name = getString(o, "name", "name");
                String uuid = normalizeUuid(getString(o, "uuid", "uuid"));
                registerPlayerMapping(uuid, name, nameToUuid, uuidToName, false);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void preloadFtbPlayerNames(Path worldDir, Map<String, String> nameToUuid, Map<String, String> uuidToName) {
        List<Path> dirs = Arrays.asList(
                worldDir.resolve("ftbteams"),
                worldDir.resolve("ftbquests"),
                worldDir.resolve("data").resolve("ftbquests"),
                worldDir.resolve("serverconfig").resolve("ftbquests")
        );
        for (Path dir : dirs) {
            if (!isSafeDirectory(dir, worldDir)) continue;
            try (Stream<Path> walk = Files.walk(dir, 3)) {
                List<Path> files = walk.filter(p -> isSafeRegularFile(p, worldDir))
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
                        .collect(Collectors.<Path>toList());
                for (Path f : files) {
                    try {
                        String raw = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                        String stem = f.getFileName().toString().replaceFirst("(?i)\\.snbt$", "");
                        String uuid = normalizeUuid(extractSnbtField(raw, "id"));
                        if (!isUuidLike(uuid)) uuid = normalizeUuid(extractSnbtField(raw, "uuid"));
                        if (!isUuidLike(uuid)) uuid = normalizeUuid(stem);
                        String name = extractSnbtField(raw, "name");
                        if (name.isEmpty()) name = extractSnbtField(raw, "ftbteams:display_name");
                        if (isUuidLike(uuid) && !name.isEmpty()) {
                            registerPlayerMapping(uuid, name, nameToUuid, uuidToName, false);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void preloadHqmPlayerNames(Path worldDir, Map<String, String> nameToUuid, Map<String, String> uuidToName) {
        Path hqmPlayers = worldDir.resolve("HardcoreQuesting").resolve("players");
        if (!isSafeDirectory(hqmPlayers, worldDir)) return;
        try (Stream<Path> walk = Files.walk(hqmPlayers, 2)) {
            List<Path> files = walk.filter(p -> isSafeRegularFile(p, worldDir))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .collect(Collectors.<Path>toList());
            for (Path f : files) {
                try {
                    String stem = stripJsonExt(f.getFileName().toString());
                    if (!isUuidLike(stem)) continue;
                    String raw = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                    JsonElement el = new JsonParser().parse(raw);
                    if (!el.isJsonObject()) continue;
                    String name = getString(el.getAsJsonObject(), "name", "playerName");
                    if (!name.isEmpty()) {
                        registerPlayerMapping(normalizeUuid(stem), name, nameToUuid, uuidToName, false);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void registerPlayerMapping(
            String normUuid,
            String name,
            Map<String, String> nameToUuid,
            Map<String, String> uuidToName,
            boolean overwrite
    ) {
        if (normUuid == null || normUuid.isEmpty() || name == null) return;
        String cleanName = name.trim();
        if (cleanName.isEmpty()) return;
        String lowerName = cleanName.toLowerCase(Locale.ROOT);
        if (overwrite || !nameToUuid.containsKey(lowerName)) {
            nameToUuid.put(lowerName, normUuid);
        }
        if (overwrite || !uuidToName.containsKey(normUuid)) {
            uuidToName.put(normUuid, cleanName);
        }
    }

    private static Set<String> resolveTargetUuidKeys(String requested, Map<String, String> nameToUuid) {
        Set<String> out = new LinkedHashSet<String>();
        if (requested == null || requested.trim().isEmpty()) return out;
        String norm = normalizeUuid(requested);
        if (!norm.isEmpty()) out.add(norm);
        String mapped = nameToUuid.get(requested.trim().toLowerCase(Locale.ROOT));
        if (mapped != null && !mapped.isEmpty()) out.add(mapped);
        return out;
    }

    static String normalizeUuid(String raw) {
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

    private static void readFtbQuests(Path gameDir, QuestIndex index, String q, int cap, List<String> out) {
        Path ftbDir = gameDir.resolve("config").resolve("ftbquests");
        if (!isSafeDirectory(ftbDir, gameDir)) return;
        for (QuestDef def : index.ftbById.values()) {
            if (out.size() >= cap) return;
            String hay = (def.displayId + " " + def.chapter + " " + def.title).toLowerCase(Locale.ROOT);
            if (!q.isEmpty() && !hay.contains(q)) continue;
            String line = "• [FTBQuests" + (def.chapter.isEmpty() ? "" : " | " + def.chapter) + " #" + def.displayId + "] "
                    + (def.title.isEmpty() ? "(Untitled Quest)" : def.title);
            if (!out.contains(line)) out.add(line);
        }
        if (out.size() >= cap) return;
        try (Stream<Path> walk = Files.walk(ftbDir, 6)) {
            List<Path> files = walk.filter(p -> isSafeRegularFile(p, gameDir))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".snbt"))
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
        if (!isSafeDirectory(hqmDir, gameDir)) return;
        try (Stream<Path> walk = Files.walk(hqmDir, 5)) {
            List<Path> files = walk.filter(p -> isSafeRegularFile(p, gameDir))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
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

    private static List<JsonObject> collectChildObjects(JsonElement container) {
        List<JsonObject> out = new ArrayList<JsonObject>();
        if (container == null) return out;
        if (container.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : container.getAsJsonObject().entrySet()) {
                if (e.getValue().isJsonObject()) out.add(e.getValue().getAsJsonObject());
            }
        } else if (container.isJsonArray()) {
            for (JsonElement e : container.getAsJsonArray()) {
                if (e.isJsonObject()) out.add(e.getAsJsonObject());
            }
        }
        return out;
    }

    private static JsonElement getAny(JsonObject parent, String key1, String key2) {
        if (parent == null) return null;
        if (parent.has(key1)) return parent.get(key1);
        if (parent.has(key2)) return parent.get(key2);
        return null;
    }

    private static JsonObject getObjectOrNull(JsonObject parent, String key1, String key2) {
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
        if (raw == null || field == null || field.isEmpty()) return "";
        Pattern p = Pattern.compile("(?<![A-Za-z0-9_:])" + Pattern.quote(field) + "\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
        Matcher m = p.matcher(raw);
        if (m.find()) {
            return unescapeSnbt(m.group(1));
        }
        return "";
    }

    private static String unescapeSnbt(String s) {
        if (s == null) return "";
        return s.replace("\\\"", "\"").replace("\\n", "\n").replace("\\\\", "\\");
    }

    private static String stripJsonExt(String name) {
        return name.replaceFirst("(?i)\\.json$", "");
    }

    private static boolean isSafeDirectory(Path path, Path allowedRoot) {
        if (path == null || allowedRoot == null) return false;
        if (!Files.isDirectory(path) || Files.isSymbolicLink(path)) return false;
        return path.toAbsolutePath().normalize().startsWith(allowedRoot.toAbsolutePath().normalize());
    }

    private static boolean isSafeRegularFile(Path path, Path allowedRoot) {
        if (path == null || allowedRoot == null) return false;
        if (!Files.isRegularFile(path) || Files.isSymbolicLink(path)) return false;
        return path.toAbsolutePath().normalize().startsWith(allowedRoot.toAbsolutePath().normalize());
    }

    private static String stripMcColors(String s) {
        return s == null ? "" : s.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
    }
}
