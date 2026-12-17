package com.justenoughagents.client.gui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Java 8 Markdown, safe 1.7.10 emoji sanitization, and inline item ID parser.
 * Zero OpenGL / Minecraft client dependencies so it can be unit-tested headlessly.
 */
public final class RichTextFormatter {
    private static final Pattern BOLD_PATTERN = Pattern.compile("\\*\\*([^*]+)\\*\\*");
    private static final Pattern ITALIC_PATTERN = Pattern.compile("(?<!\\*)\\*([^*\\n]+)\\*(?!\\*)");
    private static final Pattern CODE_PATTERN = Pattern.compile("`([^`\\n]+)`");
    private static final Pattern ITEM_TAG_AT_CURSOR = Pattern.compile(
            "\\[item:([a-z][a-z0-9_.-]{1,31}:[A-Za-z0-9_./-]+(?:@[0-9]{1,6})?)\\]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ENTITY_TAG_AT_CURSOR = Pattern.compile(
            "\\[(?:mob|entity):([A-Za-z][A-Za-z0-9_.-]{0,63}(?::[A-Za-z0-9_./-]+)?)\\]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BARE_ITEM_AT_CURSOR = Pattern.compile(
            "([a-z][a-z0-9_.-]{1,31}:[A-Za-z0-9_./-]+(?:@[0-9]{1,6})?)(?![A-Za-z0-9_@:])");

    private static final Map<String, String> VANILLA_1710_ENTITY_ALIASES = new LinkedHashMap<String, String>();

    static {
        VANILLA_1710_ENTITY_ALIASES.put("zombie_pigman", "PigZombie");
        VANILLA_1710_ENTITY_ALIASES.put("zombified_piglin", "PigZombie");
        VANILLA_1710_ENTITY_ALIASES.put("pig_zombie", "PigZombie");
        VANILLA_1710_ENTITY_ALIASES.put("magma_cube", "LavaSlime");
        VANILLA_1710_ENTITY_ALIASES.put("lava_slime", "LavaSlime");
        VANILLA_1710_ENTITY_ALIASES.put("wither", "WitherBoss");
        VANILLA_1710_ENTITY_ALIASES.put("wither_boss", "WitherBoss");
        VANILLA_1710_ENTITY_ALIASES.put("mooshroom", "MushroomCow");
        VANILLA_1710_ENTITY_ALIASES.put("mushroom_cow", "MushroomCow");
        VANILLA_1710_ENTITY_ALIASES.put("snow_golem", "SnowMan");
        VANILLA_1710_ENTITY_ALIASES.put("snowman", "SnowMan");
        VANILLA_1710_ENTITY_ALIASES.put("ocelot", "Ozelot");
        VANILLA_1710_ENTITY_ALIASES.put("ozelot", "Ozelot");
        VANILLA_1710_ENTITY_ALIASES.put("iron_golem", "VillagerGolem");
        VANILLA_1710_ENTITY_ALIASES.put("villager_golem", "VillagerGolem");
        VANILLA_1710_ENTITY_ALIASES.put("horse", "EntityHorse");
        VANILLA_1710_ENTITY_ALIASES.put("entity_horse", "EntityHorse");
        VANILLA_1710_ENTITY_ALIASES.put("ender_dragon", "EnderDragon");
        VANILLA_1710_ENTITY_ALIASES.put("cave_spider", "CaveSpider");
    }

    private static final Set<String> NON_ITEM_SCHEMES = new HashSet<String>(
            Arrays.asList("http", "https", "ftp", "file", "mailto", "ws", "wss", "data"));

    private static final Map<String, String> EMOJI_MAP = new LinkedHashMap<String, String>();

    static {
        EMOJI_MAP.put("\u2705", "\u00A7a[OK]\u00A7r");       // ✅
        EMOJI_MAP.put("\u274C", "\u00A7c[X]\u00A7r");        // ❌
        EMOJI_MAP.put("\u26A0\uFE0F", "\u00A7e[!]\u00A7r");  // ⚠️
        EMOJI_MAP.put("\u26A0", "\u00A7e[!]\u00A7r");        // ⚠
        EMOJI_MAP.put("\uD83D\uDD25", "\u00A76*\u00A7r");    // 🔥
        EMOJI_MAP.put("\u2B50", "\u00A7e*\u00A7r");          // ⭐
        EMOJI_MAP.put("\u2728", "\u00A7e*\u00A7r");          // ✨
        EMOJI_MAP.put("\uD83D\uDCA1", "\u00A7e[i]\u00A7r");  // 💡
        EMOJI_MAP.put("\u26CF\uFE0F", "\u00A7b[Mine]\u00A7r"); // ⛏️
        EMOJI_MAP.put("\u26CF", "\u00A7b[Mine]\u00A7r");     // ⛏
        EMOJI_MAP.put("\u2699\uFE0F", "\u00A77[*]\u00A7r");  // ⚙️
        EMOJI_MAP.put("\u2699", "\u00A77[*]\u00A7r");        // ⚙
        EMOJI_MAP.put("\uD83D\uDCE6", "\u00A76[Box]\u00A7r");// 📦
        EMOJI_MAP.put("\uD83E\uDDE0", "\u00A7d[Think]\u00A7r"); // 🧠
        EMOJI_MAP.put("\u26A1", "\u00A7e[!]\u00A7r");        // ⚡
        EMOJI_MAP.put("\u2764\uFE0F", "\u00A7c<3\u00A7r");   // ❤️
        EMOJI_MAP.put("\u2764", "\u00A7c<3\u00A7r");         // ❤
        EMOJI_MAP.put("\uD83D\uDC4D", "\u00A7a+1\u00A7r");   // 👍
        EMOJI_MAP.put("\uD83D\uDC4E", "\u00A7c-1\u00A7r");   // 👎
        EMOJI_MAP.put("\uD83D\uDC49", "->");                 // 👉
        EMOJI_MAP.put("\u27A1\uFE0F", "->");                 // ➡️
        EMOJI_MAP.put("\u27A1", "->");                       // ➡
        EMOJI_MAP.put("\uD83D\uDEE0\uFE0F", "\u00A7b[Tool]\u00A7r"); // 🛠️
        EMOJI_MAP.put("\uD83D\uDEE0", "\u00A7b[Tool]\u00A7r"); // 🛠
        EMOJI_MAP.put("\uD83D\uDD0D", "\u00A7b[?]\u00A7r");  // 🔍
        EMOJI_MAP.put("\uD83D\uDCCC", "\u00A7c[*]\u00A7r");  // 📌
        EMOJI_MAP.put("\uD83C\uDFAF", "\u00A7a[*]\u00A7r");  // 🎯
        EMOJI_MAP.put("\uD83D\uDE80", "\u00A7b[^]\u00A7r");  // 🚀
        EMOJI_MAP.put("\u2714\uFE0F", "\u00A7a[v]\u00A7r");  // ✔️
        EMOJI_MAP.put("\u2714", "\u00A7a[v]\u00A7r");        // ✔
    }

    public static final class Segment {
        private final String text;
        private final String itemId;
        private final String entityId;

        public Segment(String text, String itemId) {
            this(text, itemId, null);
        }

        public Segment(String text, String itemId, String entityId) {
            this.text = text == null ? "" : text;
            this.itemId = itemId;
            this.entityId = entityId;
        }

        public String text() { return text; }
        public String itemId() { return itemId; }
        public String entityId() { return entityId; }
        public boolean isItem() { return itemId != null && !itemId.isEmpty(); }
        public boolean isEntity() { return entityId != null && !entityId.isEmpty(); }
    }

    /**
     * Resolves a candidate item ID (e.g. "minecraft:piston" or "gregtech:gt.metaitem.01@17305")
     * to its localized display name if it is a real registered item, or null otherwise.
     */
    public interface ItemNameResolver {
        String resolveDisplayName(String itemId);
    }

    /**
     * Resolves a candidate mob/entity ID (e.g. "minecraft:zombie", "TwilightForest.Naga",
     * or "twilightforest:naga") to its localized display name if it is a real registered entity,
     * or null otherwise.
     */
    public interface EntityNameResolver {
        String resolveEntityName(String entityId);
    }

    /**
     * Measures pixel width of a formatted text string (e.g. Minecraft FontRenderer#getStringWidth).
     */
    public interface TextWidthMeasurer {
        int measureWidth(String text);
    }

    private RichTextFormatter() {
    }

    /**
     * Replaces common Unicode emojis with Minecraft 1.7.10-safe colored/ASCII tokens
     * and strips unrenderable UTF-16 surrogate pairs / variation selectors so no tofu boxes appear.
     */
    public static String sanitizeEmojis(String input) {
        if (input == null || input.isEmpty()) return "";
        String s = input;
        for (Map.Entry<String, String> e : EMOJI_MAP.entrySet()) {
            if (s.indexOf(e.getKey()) >= 0) {
                s = s.replace(e.getKey(), e.getValue());
            }
        }
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\uFE0F' || c == '\uFE0E' || c == '\u200D') {
                continue;
            }
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                    i++; // skip full surrogate pair (unrenderable in 1.7.10 bitmap font)
                }
                continue;
            }
            if (Character.isLowSurrogate(c)) {
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    /**
     * Converts a single raw Markdown line into Minecraft 1.7.10 §-formatted text:
     * supports `# headings`, `- / * bullets`, `` `code` ``, `**bold**`, `*italic*`, and safe emojis.
     */
    public static String formatMarkdownLine(String rawLine) {
        if (rawLine == null) return "";
        String line = sanitizeEmojis(rawLine);
        String trimmed = line.trim();
        if (trimmed.isEmpty()) return "";
        if (trimmed.startsWith("```")) {
            String lang = trimmed.substring(3).trim();
            return lang.isEmpty() ? "\u00A78---" : "\u00A78--- " + lang + " ---";
        }

        // Headings: # / ## / ###
        if (trimmed.startsWith("### ")) {
            return "\u00A73\u00A7l" + formatInlineMarkdown(trimmed.substring(4).trim(), "\u00A73\u00A7l");
        }
        if (trimmed.startsWith("## ")) {
            return "\u00A79\u00A7l" + formatInlineMarkdown(trimmed.substring(3).trim(), "\u00A79\u00A7l");
        }
        if (trimmed.startsWith("# ")) {
            return "\u00A7b\u00A7l" + formatInlineMarkdown(trimmed.substring(2).trim(), "\u00A7b\u00A7l");
        }

        // Bullets: "- text" or "* text" (with optional leading indent)
        int leadSpaces = 0;
        while (leadSpaces < line.length() && line.charAt(leadSpaces) == ' ') leadSpaces++;
        String rest = line.substring(leadSpaces);
        if ((rest.startsWith("- ") || rest.startsWith("* ")) && rest.length() > 2) {
            String indent = leadSpaces >= 2 ? "   " : " ";
            return indent + "\u00A77\u2022 \u00A7r" + formatInlineMarkdown(rest.substring(2), "\u00A7r");
        }

        return formatInlineMarkdown(line, "\u00A7r");
    }

    public static String formatInlineMarkdown(String text, String baseReset) {
        if (text == null || text.isEmpty()) return "";
        String reset = (baseReset == null || baseReset.isEmpty()) ? "\u00A7r" : baseReset;
        String out = replaceRegex(text, CODE_PATTERN, "\u00A7b", reset);
        out = replaceRegex(out, BOLD_PATTERN, "\u00A7f\u00A7l", reset);
        out = replaceRegex(out, ITALIC_PATTERN, "\u00A7e\u00A7o", reset);
        return out;
    }

    private static String replaceRegex(String input, Pattern pattern, String openCode, String closeCode) {
        Matcher m = pattern.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String inner = m.group(1);
            m.appendReplacement(sb, Matcher.quoteReplacement(openCode + inner + closeCode));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * Splits a formatted line into ordered text and item-ID segments so the renderer can draw
     * inline item icons next to recognized `modid:item`, `modid:item@meta`, or `[item:modid:item(@meta)]` tokens.
     * Safely skips Minecraft §-formatting codes so codes like §b or §l are never swallowed into modid.
     */
    public static List<Segment> splitIntoSegments(String line) {
        if (line == null || line.isEmpty()) return Collections.emptyList();
        List<Segment> segments = new ArrayList<Segment>();
        StringBuilder textBuf = new StringBuilder();
        int len = line.length();
        Matcher tagMatcher = ITEM_TAG_AT_CURSOR.matcher(line);
        Matcher entityTagMatcher = ENTITY_TAG_AT_CURSOR.matcher(line);
        Matcher bareMatcher = BARE_ITEM_AT_CURSOR.matcher(line);

        boolean boundaryBefore = true;
        int i = 0;
        while (i < len) {
            char c = line.charAt(i);
            // Preserve Minecraft § format codes intact; they do not break word/item boundaries.
            if (c == '\u00A7' && i + 1 < len && isFormatCodeChar(line.charAt(i + 1))) {
                textBuf.append(c).append(line.charAt(i + 1));
                i += 2;
                continue;
            }

            // Explicit [item:modid:item(@meta)] or [mob:...] / [entity:...] tag
            if (c == '[') {
                tagMatcher.region(i, len);
                if (tagMatcher.lookingAt()) {
                    String rawToken = tagMatcher.group(0);
                    String candidate = tagMatcher.group(1);
                    if (isPlausibleItemId(candidate)) {
                        if (textBuf.length() > 0) {
                            segments.add(new Segment(textBuf.toString(), null, null));
                            textBuf.setLength(0);
                        }
                        // Keep original rawToken as text so unresolved mentions stay untouched
                        segments.add(new Segment(rawToken, candidate, null));
                        i = tagMatcher.end();
                        boundaryBefore = true;
                        continue;
                    }
                }
                entityTagMatcher.region(i, len);
                if (entityTagMatcher.lookingAt()) {
                    String rawToken = entityTagMatcher.group(0);
                    String candidate = entityTagMatcher.group(1);
                    if (isPlausibleEntityId(candidate)) {
                        if (textBuf.length() > 0) {
                            segments.add(new Segment(textBuf.toString(), null, null));
                            textBuf.setLength(0);
                        }
                        segments.add(new Segment(rawToken, null, candidate));
                        i = entityTagMatcher.end();
                        boundaryBefore = true;
                        continue;
                    }
                }
            }

            // Bare modid:item(@meta) or modid:mob_id token starting at a clean boundary (including right after §<code>)
            if (boundaryBefore && c >= 'a' && c <= 'z') {
                bareMatcher.region(i, len);
                if (bareMatcher.lookingAt()) {
                    String candidate = bareMatcher.group(1);
                    if (isPlausibleItemId(candidate)) {
                        if (textBuf.length() > 0) {
                            segments.add(new Segment(textBuf.toString(), null, null));
                            textBuf.setLength(0);
                        }
                        String entityCandidate = candidate.indexOf('@') < 0 ? candidate : null;
                        segments.add(new Segment(candidate, candidate, entityCandidate));
                        i = bareMatcher.end();
                        boundaryBefore = false;
                        continue;
                    }
                }
            }

            textBuf.append(c);
            boundaryBefore = !isItemIdPrevChar(c);
            i++;
        }
        if (textBuf.length() > 0) {
            segments.add(new Segment(textBuf.toString(), null, null));
        }
        return segments;
    }

    private static boolean isFormatCodeChar(char c) {
        char lc = Character.toLowerCase(c);
        return (lc >= '0' && lc <= '9') || (lc >= 'a' && lc <= 'f')
                || lc == 'k' || lc == 'l' || lc == 'm' || lc == 'n' || lc == 'o' || lc == 'r';
    }

    private static boolean isItemIdPrevChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || c == '_' || c == '/' || c == '.' || c == ':';
    }

    public static List<String> extractItemIds(String text) {
        if (text == null || text.isEmpty()) return Collections.emptyList();
        List<String> ids = new ArrayList<String>();
        for (Segment seg : splitIntoSegments(text)) {
            if (seg.isItem() && !ids.contains(seg.itemId())) {
                ids.add(seg.itemId());
            }
        }
        return ids;
    }

    public static boolean isPlausibleItemId(String candidate) {
        if (candidate == null || candidate.isEmpty()) return false;
        int colon = candidate.indexOf(':');
        if (colon <= 0 || colon >= candidate.length() - 1) return false;
        String ns = candidate.substring(0, colon).toLowerCase(Locale.ROOT);
        if (NON_ITEM_SCHEMES.contains(ns)) return false;
        String path = candidate.substring(colon + 1);
        if (path.startsWith("//") || path.isEmpty()) return false;
        // Exclude pure numbers after colon unless it has a real mod namespace (e.g., avoid "12:30")
        return Character.isLetter(ns.charAt(0));
    }

    public static boolean isPlausibleEntityId(String candidate) {
        if (candidate == null || candidate.isEmpty()) return false;
        int colon = candidate.indexOf(':');
        if (colon >= 0) {
            if (colon == 0 || colon >= candidate.length() - 1) return false;
            String ns = candidate.substring(0, colon).toLowerCase(Locale.ROOT);
            if (NON_ITEM_SCHEMES.contains(ns)) return false;
            String path = candidate.substring(colon + 1);
            if (path.startsWith("//") || path.isEmpty() || path.indexOf('@') >= 0) return false;
            return Character.isLetter(ns.charAt(0));
        }
        return Character.isLetter(candidate.charAt(0));
    }

    /**
     * Matches a candidate mob/entity ID (e.g. "minecraft:zombie", "minecraft:cave_spider",
     * "twilightforest:naga", "TwilightForest.Naga", or "Zombie") against Minecraft 1.7.10
     * {@code EntityList.stringToClassMapping} keys. Returns the exact registered key or null.
     */
    public static String matchRegisteredEntityKey(String entityId, Set<String> registeredKeys) {
        if (entityId == null || entityId.isEmpty() || registeredKeys == null || registeredKeys.isEmpty()) {
            return null;
        }
        if (registeredKeys.contains(entityId)) {
            return entityId;
        }

        String ns = "";
        String path = entityId;
        int colon = entityId.indexOf(':');
        if (colon > 0 && colon < entityId.length() - 1) {
            ns = entityId.substring(0, colon).toLowerCase(Locale.ROOT);
            path = entityId.substring(colon + 1);
        } else {
            int dot = entityId.indexOf('.');
            if (dot > 0 && dot < entityId.length() - 1) {
                ns = entityId.substring(0, dot).toLowerCase(Locale.ROOT);
                path = entityId.substring(dot + 1);
            }
        }

        boolean isVanillaNs = ns.isEmpty() || "minecraft".equals(ns);
        if (isVanillaNs) {
            String alias = VANILLA_1710_ENTITY_ALIASES.get(path.toLowerCase(Locale.ROOT));
            if (alias != null && registeredKeys.contains(alias)) {
                return alias;
            }
        }

        String normNs = normalizeEntityToken(ns);
        String normPath = normalizeEntityToken(path);
        if (normPath.isEmpty()) return null;

        for (String key : registeredKeys) {
            if (key == null || key.isEmpty()) continue;
            String regNs = "";
            String regPath = key;
            int regColon = key.indexOf(':');
            if (regColon > 0 && regColon < key.length() - 1) {
                regNs = key.substring(0, regColon);
                regPath = key.substring(regColon + 1);
            } else {
                int regDot = key.indexOf('.');
                if (regDot > 0 && regDot < key.length() - 1) {
                    regNs = key.substring(0, regDot);
                    regPath = key.substring(regDot + 1);
                }
            }
            if (!normalizeEntityToken(regPath).equals(normPath)) {
                continue;
            }
            if (isVanillaNs) {
                if (regNs.isEmpty() || "minecraft".equalsIgnoreCase(regNs)) {
                    return key;
                }
            } else {
                if (!regNs.isEmpty() && normalizeEntityToken(regNs).equals(normNs)) {
                    return key;
                }
            }
        }
        return null;
    }

    /**
     * Produces a clean human-readable fallback name from a 1.7.10 registered entity key
     * (e.g. "TwilightForest.BrainyZombie" -> "Brainy Zombie", "CaveSpider" -> "Cave Spider")
     * when no {@code entity.<name>.name} translation entry is available.
     */
    public static String humanizeEntityKey(String registeredKey) {
        if (registeredKey == null || registeredKey.isEmpty()) return null;
        String base = registeredKey;
        int sep = Math.max(base.lastIndexOf(':'), base.lastIndexOf('.'));
        if (sep >= 0 && sep + 1 < base.length()) {
            base = base.substring(sep + 1);
        }
        base = base.replace('_', ' ').replace('-', ' ').trim();
        if (base.isEmpty()) return registeredKey;
        StringBuilder out = new StringBuilder(base.length() + 4);
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (i > 0 && Character.isUpperCase(c) && Character.isLowerCase(base.charAt(i - 1))) {
                out.append(' ');
            }
            if (out.length() == 0 || out.charAt(out.length() - 1) == ' ') {
                out.append(Character.toUpperCase(c));
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String normalizeEntityToken(String token) {
        if (token == null || token.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(token.length());
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c == '_' || c == '-' || c == ' ') continue;
            sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    /**
     * Tracks active Minecraft § color & style codes at the end of a string so wrapped lines
     * and inline segments keep consistent styling.
     */
    public static String extractTrailingFormatCodes(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder fmt = new StringBuilder();
        for (int i = 0; i < text.length() - 1; i++) {
            if (text.charAt(i) == '\u00A7') {
                char code = Character.toLowerCase(text.charAt(i + 1));
                if ((code >= '0' && code <= '9') || (code >= 'a' && code <= 'f') || code == 'r') {
                    fmt.setLength(0);
                    if (code != 'r') {
                        fmt.append('\u00A7').append(code);
                    }
                } else if (code == 'l' || code == 'o' || code == 'n' || code == 'm' || code == 'k') {
                    fmt.append('\u00A7').append(code);
                }
                i++;
            }
        }
        return fmt.toString();
    }

    /**
     * Measures the rendered pixel width of a single formatted line, counting resolved item mentions
     * as {@code iconAdvance + width(activeFormat + displayName)}, resolved entity mentions as
     * {@code width(activeFormat + entityName)} (no icon, raw tag hidden), and unresolved mentions as raw text.
     */
    public static int measureRichLineWidth(
            String formattedLine,
            int iconAdvance,
            ItemNameResolver resolver,
            TextWidthMeasurer measurer
    ) {
        return measureRichLineWidth(formattedLine, iconAdvance, resolver, null, measurer);
    }

    public static int measureRichLineWidth(
            String formattedLine,
            int iconAdvance,
            ItemNameResolver resolver,
            EntityNameResolver entityResolver,
            TextWidthMeasurer measurer
    ) {
        if (formattedLine == null || formattedLine.isEmpty() || measurer == null) return 0;
        int total = 0;
        String activeFormat = "";
        for (Segment seg : splitIntoSegments(formattedLine)) {
            if (seg.isItem()) {
                String displayName = resolveNameSafe(resolver, seg.itemId());
                if (displayName != null) {
                    total += iconAdvance + measurer.measureWidth(activeFormat + displayName);
                    continue;
                }
            }
            if (seg.isEntity()) {
                String entityName = resolveEntityNameSafe(entityResolver, seg.entityId());
                if (entityName != null) {
                    total += measurer.measureWidth(activeFormat + entityName);
                    continue;
                }
            }
            total += measurer.measureWidth(activeFormat + seg.text());
            activeFormat = extractTrailingFormatCodes(activeFormat + seg.text());
        }
        return total;
    }

    /**
     * Wraps a single Markdown-formatted line to fit within {@code maxWidth}, measuring resolved
     * item mentions using {@code iconAdvance + displayName} width and resolved mob/entity mentions
     * using {@code entityName} width (keeping both atomic so tags are never split across lines).
     * Unresolved mentions keep their original text.
     */
    public static List<String> wrapFormattedLine(
            String formattedLine,
            int maxWidth,
            int iconAdvance,
            ItemNameResolver resolver,
            TextWidthMeasurer measurer
    ) {
        return wrapFormattedLine(formattedLine, maxWidth, iconAdvance, resolver, null, measurer);
    }

    public static List<String> wrapFormattedLine(
            String formattedLine,
            int maxWidth,
            int iconAdvance,
            ItemNameResolver resolver,
            EntityNameResolver entityResolver,
            TextWidthMeasurer measurer
    ) {
        if (formattedLine == null || formattedLine.isEmpty()) {
            return Collections.singletonList("");
        }
        if (measurer == null) {
            return Collections.singletonList(formattedLine);
        }
        int safeW = Math.max(32, maxWidth);
        List<Segment> segments = splitIntoSegments(formattedLine);
        List<String> lines = new ArrayList<String>();
        StringBuilder currentLine = new StringBuilder();
        int currentWidth = 0;
        String activeFormat = "";

        for (Segment seg : segments) {
            if (seg.isItem()) {
                String displayName = resolveNameSafe(resolver, seg.itemId());
                if (displayName != null) {
                    int itemWidth = iconAdvance + measurer.measureWidth(activeFormat + displayName);
                    if (currentWidth > 0 && currentWidth + itemWidth > safeW) {
                        lines.add(currentLine.toString());
                        currentLine.setLength(0);
                        currentLine.append(activeFormat);
                        currentWidth = 0;
                    }
                    currentLine.append(seg.text());
                    currentWidth += itemWidth;
                    continue;
                }
            }
            if (seg.isEntity()) {
                String entityName = resolveEntityNameSafe(entityResolver, seg.entityId());
                if (entityName != null) {
                    int entityWidth = measurer.measureWidth(activeFormat + entityName);
                    if (currentWidth > 0 && currentWidth + entityWidth > safeW) {
                        lines.add(currentLine.toString());
                        currentLine.setLength(0);
                        currentLine.append(activeFormat);
                        currentWidth = 0;
                    }
                    currentLine.append(seg.text());
                    currentWidth += entityWidth;
                    continue;
                }
            }

            // Regular text segment (or unresolved item mention left untouched)
            List<String> tokens = tokenizePreservingFormatCodes(seg.text());
            for (String token : tokens) {
                if (token.isEmpty()) continue;
                boolean isSpace = isWhitespaceOnly(token);
                if (isSpace) {
                    // Drop leading whitespace on wrapped continuation lines
                    if (currentWidth == 0 && !lines.isEmpty()) {
                        activeFormat = extractTrailingFormatCodes(activeFormat + token);
                        continue;
                    }
                    int spaceW = measurer.measureWidth(activeFormat + token);
                    if (currentWidth > 0 && currentWidth + spaceW > safeW) {
                        lines.add(currentLine.toString());
                        currentLine.setLength(0);
                        activeFormat = extractTrailingFormatCodes(activeFormat + token);
                        currentLine.append(activeFormat);
                        currentWidth = 0;
                    } else {
                        currentLine.append(token);
                        currentWidth += spaceW;
                        activeFormat = extractTrailingFormatCodes(activeFormat + token);
                    }
                    continue;
                }

                int tokenW = measurer.measureWidth(activeFormat + token);
                if (currentWidth + tokenW <= safeW) {
                    currentLine.append(token);
                    currentWidth += tokenW;
                    activeFormat = extractTrailingFormatCodes(activeFormat + token);
                } else if (currentWidth > 0 && tokenW <= safeW) {
                    lines.add(currentLine.toString());
                    currentLine.setLength(0);
                    currentLine.append(activeFormat).append(token);
                    currentWidth = tokenW;
                    activeFormat = extractTrailingFormatCodes(activeFormat + token);
                } else {
                    // Token itself exceeds safeW: break cleanly by character/format-code unit
                    if (currentWidth > 0) {
                        lines.add(currentLine.toString());
                        currentLine.setLength(0);
                        currentLine.append(activeFormat);
                        currentWidth = 0;
                    }
                    int idx = 0;
                    int tLen = token.length();
                    while (idx < tLen) {
                        char ch = token.charAt(idx);
                        if (ch == '\u00A7' && idx + 1 < tLen && isFormatCodeChar(token.charAt(idx + 1))) {
                            String code = token.substring(idx, idx + 2);
                            currentLine.append(code);
                            activeFormat = extractTrailingFormatCodes(activeFormat + code);
                            idx += 2;
                            continue;
                        }
                        String unit = String.valueOf(ch);
                        int unitW = measurer.measureWidth(activeFormat + unit);
                        if (currentWidth > 0 && currentWidth + unitW > safeW) {
                            lines.add(currentLine.toString());
                            currentLine.setLength(0);
                            currentLine.append(activeFormat);
                            currentWidth = 0;
                        }
                        currentLine.append(ch);
                        currentWidth += unitW;
                        idx++;
                    }
                }
            }
        }

        if (currentLine.length() > 0 || lines.isEmpty()) {
            lines.add(currentLine.toString());
        }
        return lines;
    }

    /**
     * Pure Java 8 helper for headless verification: renders a formatted line into a plain preview
     * string where resolved item mentions become {@code [icon] <displayName>}, resolved mob/entity
     * mentions become {@code <entityDisplayName>} (raw tag hidden, no icon), and unresolved mentions
     * remain untouched.
     */
    public static String renderResolvedPreview(String formattedLine, ItemNameResolver resolver) {
        return renderResolvedPreview(formattedLine, resolver, null);
    }

    public static String renderResolvedPreview(
            String formattedLine,
            ItemNameResolver resolver,
            EntityNameResolver entityResolver
    ) {
        if (formattedLine == null || formattedLine.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Segment seg : splitIntoSegments(formattedLine)) {
            if (seg.isItem()) {
                String displayName = resolveNameSafe(resolver, seg.itemId());
                if (displayName != null) {
                    sb.append("[icon] ").append(displayName);
                    continue;
                }
            }
            if (seg.isEntity()) {
                String entityName = resolveEntityNameSafe(entityResolver, seg.entityId());
                if (entityName != null) {
                    sb.append(entityName);
                    continue;
                }
            }
            sb.append(seg.text());
        }
        return sb.toString();
    }

    private static String resolveNameSafe(ItemNameResolver resolver, String itemId) {
        if (resolver == null || itemId == null || itemId.isEmpty()) return null;
        try {
            String name = resolver.resolveDisplayName(itemId);
            return (name != null && !name.trim().isEmpty()) ? name : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String resolveEntityNameSafe(EntityNameResolver resolver, String entityId) {
        if (resolver == null || entityId == null || entityId.isEmpty()) return null;
        try {
            String name = resolver.resolveEntityName(entityId);
            return (name != null && !name.trim().isEmpty()) ? name : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static List<String> tokenizePreservingFormatCodes(String text) {
        List<String> tokens = new ArrayList<String>();
        if (text == null || text.isEmpty()) return tokens;
        StringBuilder buf = new StringBuilder();
        boolean inSpace = false;
        int i = 0;
        int len = text.length();
        while (i < len) {
            char c = text.charAt(i);
            if (c == '\u00A7' && i + 1 < len && isFormatCodeChar(text.charAt(i + 1))) {
                buf.append(c).append(text.charAt(i + 1));
                i += 2;
                continue;
            }
            boolean ws = (c == ' ' || c == '\t');
            if (buf.length() > 0 && ws != inSpace && !isOnlyFormatCodes(buf)) {
                tokens.add(buf.toString());
                buf.setLength(0);
            }
            if (buf.length() == 0 || isOnlyFormatCodes(buf)) {
                inSpace = ws;
            }
            buf.append(c);
            i++;
        }
        if (buf.length() > 0) {
            tokens.add(buf.toString());
        }
        return tokens;
    }

    private static boolean isOnlyFormatCodes(CharSequence cs) {
        int len = cs.length();
        if (len == 0 || (len % 2) != 0) return false;
        for (int i = 0; i < len; i += 2) {
            if (cs.charAt(i) != '\u00A7' || !isFormatCodeChar(cs.charAt(i + 1))) return false;
        }
        return true;
    }

    private static boolean isWhitespaceOnly(String token) {
        boolean sawSpace = false;
        int len = token.length();
        int i = 0;
        while (i < len) {
            char c = token.charAt(i);
            if (c == '\u00A7' && i + 1 < len && isFormatCodeChar(token.charAt(i + 1))) {
                i += 2;
                continue;
            }
            if (c != ' ' && c != '\t') return false;
            sawSpace = true;
            i++;
        }
        return sawSpace;
    }
}
