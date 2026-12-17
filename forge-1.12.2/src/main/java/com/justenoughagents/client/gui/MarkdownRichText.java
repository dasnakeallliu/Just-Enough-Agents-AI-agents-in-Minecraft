package com.justenoughagents.client.gui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Java 8 Markdown, 1.12.2-safe Emoji sanitizer, and inline item ID tokenizer.
 * Contains zero Minecraft/OpenGL imports so it can be thoroughly unit-tested in JUnit 4.
 */
public final class MarkdownRichText {
    public enum SegmentKind {
        TEXT,
        ITEM_TAG,
        ENTITY_TAG,
        BARE_ID
    }

    public static final class Segment {
        private final SegmentKind kind;
        private final String text;
        private final String itemId;

        public Segment(boolean itemRef, String text, String itemId) {
            this(itemRef ? SegmentKind.BARE_ID : SegmentKind.TEXT, text, itemId);
        }

        public Segment(SegmentKind kind, String text, String itemId) {
            this.kind = kind == null ? SegmentKind.TEXT : kind;
            this.text = text == null ? "" : text;
            this.itemId = itemId == null ? "" : itemId;
        }

        public SegmentKind kind() { return kind; }
        public boolean isItemRef() { return kind == SegmentKind.ITEM_TAG || kind == SegmentKind.BARE_ID; }
        public boolean isEntityTag() { return kind == SegmentKind.ENTITY_TAG; }
        public boolean isBareId() { return kind == SegmentKind.BARE_ID; }
        public String text() { return text; }
        public String itemId() { return itemId; }
    }

    public static final class ResolvedSegment {
        private final boolean resolvedItem;
        private final boolean resolvedEntity;
        private final String itemId;
        private final String text;

        public ResolvedSegment(boolean resolvedItem, String itemId, String text) {
            this(resolvedItem, false, itemId, text);
        }

        public ResolvedSegment(boolean resolvedItem, boolean resolvedEntity, String itemId, String text) {
            this.resolvedItem = resolvedItem;
            this.resolvedEntity = resolvedEntity;
            this.itemId = itemId == null ? "" : itemId;
            this.text = text == null ? "" : text;
        }

        public boolean isResolvedItem() { return resolvedItem; }
        public boolean isResolvedEntity() { return resolvedEntity; }
        public String itemId() { return itemId; }
        public String text() { return text; }
    }

    public interface ItemDisplayResolver {
        /**
         * Resolves an item ID (e.g. "minecraft:piston" or "gregtech:meta_item_1@127")
         * to its localized display name, or null/empty if it does not resolve to a real item.
         */
        String resolveDisplayName(String itemId);
    }

    public interface EntityDisplayResolver {
        /**
         * Resolves a mob/entity registry ID (e.g. "minecraft:zombie")
         * to its localized display name, or null/empty if it does not resolve to a registered entity.
         */
        String resolveEntityDisplayName(String entityId);
    }

    public interface TextWidthMeasurer {
        int getStringWidth(String text);
    }

    // Matches modid:item_name or modid:item_name@meta at the current scanner position
    private static final Pattern BARE_ITEM_AT_POS = Pattern.compile(
            "([a-z][a-z0-9_]{1,31}:[a-z0-9_./-]+(?:@\\d+)?)(?![a-zA-Z0-9_@:])"
    );

    // Matches [item:modid:item_name] or [item:modid:item_name@meta] at the current scanner position
    private static final Pattern BRACKET_ITEM_AT_POS = Pattern.compile(
            "\\[item:([a-z][a-z0-9_]{1,31}:[a-z0-9_./-]+(?:@\\d+)?)\\]"
    );

    // Matches [mob:modid:entity_name] or [entity:modid:entity_name] at the current scanner position
    private static final Pattern BRACKET_ENTITY_AT_POS = Pattern.compile(
            "\\[(?:mob|entity):([a-z][a-z0-9_]{1,31}:[a-z0-9_./-]+)\\]"
    );

    private static final Pattern NUMBERED_LIST_PATTERN = Pattern.compile("^(\\s*)(\\d+)\\.\\s+(.*)$");

    private static final Map<String, String> EMOJI_MAP = new LinkedHashMap<String, String>();
    static {
        // Common status & UI emojis -> clean 1.12.2 FontRenderer-safe tokens (zero tofu)
        EMOJI_MAP.put("\u2705", "\u00A7a[OK]\u00A7r");       // ✅
        EMOJI_MAP.put("\u2714", "\u00A7a[v]\u00A7r");        // ✔
        EMOJI_MAP.put("\u274C", "\u00A7c[X]\u00A7r");        // ❌
        EMOJI_MAP.put("\u274E", "\u00A7c[X]\u00A7r");        // ❎
        EMOJI_MAP.put("\u26A0", "\u00A7e[!]\u00A7r");        // ⚠
        EMOJI_MAP.put("\u2757", "\u00A7c[!]\u00A7r");        // ❗
        EMOJI_MAP.put("\u2753", "\u00A7e[?]\u00A7r");        // ❓
        EMOJI_MAP.put("\u2139", "\u00A7b[i]\u00A7r");        // ℹ
        EMOJI_MAP.put("\u26A1", "\u00A7e[*]\u00A7r");        // ⚡
        EMOJI_MAP.put("\u2728", "\u00A7e[*]\u00A7r");        // ✨
        EMOJI_MAP.put("\u2B50", "\u00A7e[*]\u00A7r");        // ⭐
        EMOJI_MAP.put("\u2699", "\u00A77[Gear]\u00A7r");     // ⚙
        EMOJI_MAP.put("\u26CF", "\u00A7b[Mine]\u00A7r");     // ⛏
        EMOJI_MAP.put("\u2692", "\u00A77[Craft]\u00A7r");    // ⚒
        EMOJI_MAP.put("\u2694", "\u00A7c[Fight]\u00A7r");    // ⚔
        EMOJI_MAP.put("\u2764", "\u00A7c<3\u00A7r");         // ❤
        EMOJI_MAP.put("\u27A1", "->");                       // ➡
        EMOJI_MAP.put("\u2B05", "<-");                       // ⬅
        EMOJI_MAP.put("\u2B06", "^");                        // ⬆
        EMOJI_MAP.put("\u2B07", "v");                        // ⬇
        EMOJI_MAP.put("\u25B6", ">");                        // ▶
        EMOJI_MAP.put("\u23E9", ">>");                       // ⏩

        // Astral-plane emojis (surrogate pairs in UTF-16)
        EMOJI_MAP.put("\uD83D\uDD25", "\u00A76[*]\u00A7r");       // 🔥
        EMOJI_MAP.put("\uD83D\uDCA1", "\u00A7e[Tip]\u00A7r");     // 💡
        EMOJI_MAP.put("\uD83E\uDDE0", "\u00A7d[Think]\u00A7r");   // 🧠
        EMOJI_MAP.put("\uD83E\uDD16", "\u00A7b[AI]\u00A7r");      // 🤖
        EMOJI_MAP.put("\uD83D\uDCE6", "\u00A76[Box]\u00A7r");     // 📦
        EMOJI_MAP.put("\uD83D\uDC8E", "\u00A7b[Gem]\u00A7r");     // 💎
        EMOJI_MAP.put("\uD83D\uDD0D", "\u00A7b[Find]\u00A7r");    // 🔍
        EMOJI_MAP.put("\uD83D\uDD0E", "\u00A7b[Find]\u00A7r");    // 🔎
        EMOJI_MAP.put("\uD83D\uDCCC", "\u00A7c[Pin]\u00A7r");     // 📌
        EMOJI_MAP.put("\uD83D\uDCCD", "\u00A7c[Pos]\u00A7r");     // 📍
        EMOJI_MAP.put("\uD83D\uDCCB", "\u00A77[List]\u00A7r");    // 📋
        EMOJI_MAP.put("\uD83D\uDCDD", "\u00A77[Note]\u00A7r");    // 📝
        EMOJI_MAP.put("\uD83C\uDFAF", "\u00A7c[Goal]\u00A7r");    // 🎯
        EMOJI_MAP.put("\uD83D\uDE80", "\u00A7b[Go]\u00A7r");      // 🚀
        EMOJI_MAP.put("\uD83C\uDF89", "\u00A7e[!]\u00A7r");       // 🎉
        EMOJI_MAP.put("\uD83D\uDD27", "\u00A77[Tool]\u00A7r");    // 🔧
        EMOJI_MAP.put("\uD83D\uDEE0", "\u00A77[Craft]\u00A7r");   // 🛠
        EMOJI_MAP.put("\uD83D\uDC4D", "\u00A7a[+1]\u00A7r");      // 👍
        EMOJI_MAP.put("\uD83D\uDC4E", "\u00A7c[-1]\u00A7r");      // 👎
        EMOJI_MAP.put("\uD83D\uDD34", "\u00A7c(o)\u00A7r");       // 🔴
        EMOJI_MAP.put("\uD83D\uDFE2", "\u00A7a(o)\u00A7r");       // 🟢
        EMOJI_MAP.put("\uD83D\uDFE1", "\u00A7e(o)\u00A7r");       // 🟡
        EMOJI_MAP.put("\uD83D\uDD35", "\u00A79(o)\u00A7r");       // 🔵
        EMOJI_MAP.put("\u26AA", "\u00A7f(o)\u00A7r");             // ⚪
        EMOJI_MAP.put("\u26AB", "\u00A78(o)\u00A7r");             // ⚫
        EMOJI_MAP.put("\uD83D\uDCAC", "\u00A7b[Chat]\u00A7r");    // 💬
        EMOJI_MAP.put("\uD83D\uDCC1", "\u00A7e[Dir]\u00A7r");     // 📁
        EMOJI_MAP.put("\uD83D\uDDFA", "\u00A7a[Map]\u00A7r");     // 🗺
        EMOJI_MAP.put("\uD83E\uDDED", "\u00A7b[Nav]\u00A7r");     // 🧭
        EMOJI_MAP.put("\uD83C\uDFE0", "\u00A76[Base]\u00A7r");    // 🏠
        EMOJI_MAP.put("\uD83E\uDDEA", "\u00A7d[Chem]\u00A7r");    // 🧪
        EMOJI_MAP.put("\uD83D\uDEE1", "\u00A7b[Def]\u00A7r");     // 🛡
        EMOJI_MAP.put("\uD83C\uDF1F", "\u00A7e[*]\u00A7r");       // 🌟
        EMOJI_MAP.put("\uD83C\uDF31", "\u00A7a[Grow]\u00A7r");    // 🌱
        EMOJI_MAP.put("\uD83D\uDE0A", ":)");                      // 😊
        EMOJI_MAP.put("\uD83D\uDE04", ":D");                      // 😄
        EMOJI_MAP.put("\uD83D\uDE09", ";)");                      // 😉
        EMOJI_MAP.put("\uD83E\uDD14", "[hmm]");                   // 🤔
    }

    private MarkdownRichText() {
    }

    /**
     * Converts common Unicode emojis to clean 1.12.2 FontRenderer-safe tokens and strips
     * unsupported astral-plane surrogates / variation selectors so zero tofu boxes render.
     */
    public static String sanitizeEmojis(String input) {
        if (input == null || input.isEmpty()) return "";
        // Remove variation selectors (FE0E, FE0F) and zero-width joiner (200D) first so base emoji matches cleanly
        String s = input.replace("\uFE0F", "").replace("\uFE0E", "").replace("\u200D", "");
        // Replace keycap digits like 1\u20E3 -> [1]
        if (s.indexOf('\u20E3') >= 0) {
            for (char d = '0'; d <= '9'; d++) {
                s = s.replace(d + "\u20E3", "[" + d + "]");
            }
            s = s.replace("\u20E3", "");
        }
        for (Map.Entry<String, String> entry : EMOJI_MAP.entrySet()) {
            if (s.indexOf(entry.getKey()) >= 0) {
                s = s.replace(entry.getKey(), entry.getValue());
            }
        }
        // Strip any remaining surrogate pairs (unknown astral emojis) so 1.12.2 never draws tofu boxes
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                    i++;
                }
                continue;
            }
            if (Character.isLowSurrogate(ch)) {
                continue;
            }
            out.append(ch);
        }
        return out.toString();
    }

    /**
     * Formats a multi-line Markdown document into Minecraft 1.12.2 section-code formatted lines.
     */
    public static List<String> formatDocument(String rawText) {
        if (rawText == null || rawText.isEmpty()) return Collections.emptyList();
        String sanitized = sanitizeEmojis(rawText);
        String[] rawLines = sanitized.split("\\r?\\n", -1);
        List<String> out = new ArrayList<String>(rawLines.length);
        boolean inCodeBlock = false;
        for (String line : rawLines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("```")) {
                inCodeBlock = !inCodeBlock;
                if (inCodeBlock) {
                    String lang = trimmed.substring(3).trim();
                    out.add("\u00A78---" + (lang.isEmpty() ? "" : " " + lang + " ") + "---\u00A7r");
                } else {
                    out.add("\u00A78---------\u00A7r");
                }
                continue;
            }
            if (inCodeBlock) {
                out.add("\u00A7b" + line + "\u00A7r");
            } else {
                out.add(formatMarkdownLine(line));
            }
        }
        return out;
    }

    /**
     * Parses a single Markdown line: headings (# / ## / ###), bullets (- / * / +),
     * numbered lists, blockquotes (>), horizontal rules (---), inline `code`, **bold**, and *italic/highlight*.
     */
    public static String formatMarkdownLine(String rawLine) {
        if (rawLine == null) return "";
        String line = sanitizeEmojis(rawLine);
        String trimmed = line.trim();
        if (trimmed.isEmpty()) return "";

        // Horizontal rule
        if (trimmed.equals("---") || trimmed.equals("***") || trimmed.equals("___")) {
            return "\u00A78----------------\u00A7r";
        }

        // Headings
        if (trimmed.startsWith("### ")) {
            return "\u00A7e\u00A7l" + formatInlineMarkdown(trimmed.substring(4).trim(), "\u00A7e\u00A7l") + "\u00A7r";
        }
        if (trimmed.startsWith("## ")) {
            return "\u00A79\u00A7l" + formatInlineMarkdown(trimmed.substring(3).trim(), "\u00A79\u00A7l") + "\u00A7r";
        }
        if (trimmed.startsWith("# ")) {
            return "\u00A7b\u00A7l" + formatInlineMarkdown(trimmed.substring(2).trim(), "\u00A7b\u00A7l") + "\u00A7r";
        }

        // Blockquote
        if (trimmed.startsWith("> ")) {
            return "\u00A78| \u00A77\u00A7o" + formatInlineMarkdown(trimmed.substring(2), "\u00A77\u00A7o") + "\u00A7r";
        }

        // Unordered bullet (- / * / +)
        int leadingSpaces = 0;
        while (leadingSpaces < line.length() && line.charAt(leadingSpaces) == ' ') {
            leadingSpaces++;
        }
        String rest = line.substring(leadingSpaces);
        if (rest.startsWith("- ") || rest.startsWith("* ") || rest.startsWith("+ ")) {
            String indent = leadingSpaces >= 2 ? "  " : " ";
            return indent + "\u00A77-\u00A7r " + formatInlineMarkdown(rest.substring(2), "\u00A7r");
        }

        // Numbered list
        Matcher numMatcher = NUMBERED_LIST_PATTERN.matcher(line);
        if (numMatcher.matches()) {
            String indent = numMatcher.group(1).length() >= 2 ? "  " : " ";
            return indent + "\u00A7b" + numMatcher.group(2) + ".\u00A7r " + formatInlineMarkdown(numMatcher.group(3), "\u00A7r");
        }

        return formatInlineMarkdown(line, "\u00A7r");
    }

    /**
     * Formats inline `code`, **bold**, and *italic/highlight* within a line.
     */
    public static String formatInlineMarkdown(String text, String baseStyle) {
        if (text == null || text.isEmpty()) return "";
        String reset = (baseStyle == null || baseStyle.isEmpty()) ? "\u00A7r" : "\u00A7r" + baseStyle;
        StringBuilder out = new StringBuilder(text.length() + 16);
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            // Inline `code`
            if (c == '`') {
                int end = text.indexOf('`', i + 1);
                if (end > i + 1) {
                    out.append("\u00A7b").append(text.substring(i + 1, end)).append(reset);
                    i = end + 1;
                    continue;
                }
            }
            // Bold **text**
            if (c == '*' && i + 1 < n && text.charAt(i + 1) == '*') {
                int end = text.indexOf("**", i + 2);
                if (end > i + 2) {
                    out.append("\u00A7f\u00A7l").append(text.substring(i + 2, end)).append(reset);
                    i = end + 2;
                    continue;
                }
            }
            // Italic / highlight *text* (not surrounded by spaces)
            if (c == '*' && i + 1 < n && text.charAt(i + 1) != ' ' && text.charAt(i + 1) != '*') {
                int end = text.indexOf('*', i + 1);
                if (end > i + 1 && text.charAt(end - 1) != ' ') {
                    out.append("\u00A7e\u00A7o").append(text.substring(i + 1, end)).append(reset);
                    i = end + 1;
                    continue;
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    /**
     * Splits a formatted line into plain TEXT segments and ITEM_REF segments for inline item icon rendering.
     * Safely skips Minecraft section format codes (§0-9, §a-f, §k-o, §r) so format letters never merge
     * into mod IDs, supports both bare `modid:item(@meta)` and `[item:modid:item(@meta)]`, and ignores URL schemes.
     */
    public static List<Segment> tokenizeInlineItems(String formattedLine) {
        if (formattedLine == null || formattedLine.isEmpty()) {
            return Collections.emptyList();
        }
        List<Segment> segments = new ArrayList<Segment>();
        StringBuilder textBuf = new StringBuilder();
        int n = formattedLine.length();
        int i = 0;
        boolean prevWasBoundary = true;

        Matcher bracketMatcher = BRACKET_ITEM_AT_POS.matcher(formattedLine);
        Matcher bracketEntityMatcher = BRACKET_ENTITY_AT_POS.matcher(formattedLine);
        Matcher bareMatcher = BARE_ITEM_AT_POS.matcher(formattedLine);

        while (i < n) {
            char c = formattedLine.charAt(i);
            // 1. Preserve §<code> formatting pairs verbatim and treat them as a token boundary
            if (c == '\u00A7' && i + 1 < n && isSectionCodeChar(formattedLine.charAt(i + 1))) {
                textBuf.append(c).append(formattedLine.charAt(i + 1));
                i += 2;
                prevWasBoundary = true;
                continue;
            }
            // 2. Explicit [item:modid:name(@meta)] tag
            if (c == '[' && bracketMatcher.region(i, n).lookingAt()) {
                String id = bracketMatcher.group(1);
                if (!isNonItemPrefix(id)) {
                    if (textBuf.length() > 0) {
                        segments.add(new Segment(SegmentKind.TEXT, textBuf.toString(), ""));
                        textBuf.setLength(0);
                    }
                    segments.add(new Segment(SegmentKind.ITEM_TAG, bracketMatcher.group(0), id));
                    i = bracketMatcher.end();
                    prevWasBoundary = true;
                    continue;
                }
            }
            // 2b. Explicit [mob:modid:name] or [entity:modid:name] tag
            if (c == '[' && bracketEntityMatcher.region(i, n).lookingAt()) {
                String id = bracketEntityMatcher.group(1);
                if (!isNonItemPrefix(id)) {
                    if (textBuf.length() > 0) {
                        segments.add(new Segment(SegmentKind.TEXT, textBuf.toString(), ""));
                        textBuf.setLength(0);
                    }
                    segments.add(new Segment(SegmentKind.ENTITY_TAG, bracketEntityMatcher.group(0), id));
                    i = bracketEntityMatcher.end();
                    prevWasBoundary = true;
                    continue;
                }
            }
            // 3. Bare modid:name(@meta) at a word/formatting boundary
            if (prevWasBoundary && c >= 'a' && c <= 'z' && bareMatcher.region(i, n).lookingAt()) {
                String candidate = bareMatcher.group(1);
                if (!isNonItemPrefix(candidate)) {
                    if (textBuf.length() > 0) {
                        segments.add(new Segment(SegmentKind.TEXT, textBuf.toString(), ""));
                        textBuf.setLength(0);
                    }
                    segments.add(new Segment(SegmentKind.BARE_ID, candidate, candidate));
                    i = bareMatcher.end();
                    prevWasBoundary = false;
                    continue;
                }
            }
            textBuf.append(c);
            prevWasBoundary = isBoundaryChar(c);
            i++;
        }
        if (textBuf.length() > 0) {
            segments.add(new Segment(SegmentKind.TEXT, textBuf.toString(), ""));
        }
        if (segments.isEmpty()) {
            segments.add(new Segment(SegmentKind.TEXT, formattedLine, ""));
        }
        return segments;
    }

    /**
     * Converts a registry ID like "minecraft:zombie_pigman" into clean Title Case ("Zombie Pigman")
     * as a fallback display name for explicit [mob:...]/[entity:...] tags.
     */
    public static String formatFallbackEntityName(String entityId) {
        if (entityId == null || entityId.isEmpty()) return "";
        String path = entityId;
        int colon = path.indexOf(':');
        if (colon >= 0 && colon + 1 < path.length()) {
            path = path.substring(colon + 1);
        }
        int slash = path.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < path.length()) {
            path = path.substring(slash + 1);
        }
        StringBuilder sb = new StringBuilder(path.length());
        boolean capNext = true;
        for (int i = 0; i < path.length(); i++) {
            char ch = path.charAt(i);
            if (ch == '_' || ch == '-' || ch == '.') {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') {
                    sb.append(' ');
                }
                capNext = true;
            } else if (capNext) {
                sb.append(Character.toUpperCase(ch));
                capNext = false;
            } else {
                sb.append(Character.toLowerCase(ch));
            }
        }
        return sb.toString().trim();
    }

    /**
     * Resolves an entity display name for an ENTITY_TAG (with clean Title Case fallback)
     * or for a BARE_ID (only when entityResolver resolves it to a registered entity).
     */
    public static String resolveEntityDisplay(Segment seg, EntityDisplayResolver entityResolver) {
        if (seg == null) return null;
        if (seg.isEntityTag()) {
            if (entityResolver != null) {
                String display = entityResolver.resolveEntityDisplayName(seg.itemId());
                if (display != null && !display.trim().isEmpty()) {
                    return display.trim();
                }
            }
            String fallback = formatFallbackEntityName(seg.itemId());
            return fallback.isEmpty() ? null : fallback;
        }
        if (seg.isBareId() && entityResolver != null && seg.itemId().indexOf('@') < 0) {
            String display = entityResolver.resolveEntityDisplayName(seg.itemId());
            if (display != null && !display.trim().isEmpty()) {
                return display.trim();
            }
        }
        return null;
    }

    /**
     * Resolves tokenized inline item mentions (and explicit [mob:...]/[entity:...] tags via fallback).
     */
    public static List<ResolvedSegment> resolveSegments(String formattedLine, ItemDisplayResolver resolver) {
        return resolveSegments(formattedLine, resolver, null);
    }

    /**
     * Resolves tokenized inline item and mob/entity mentions:
     * - When an item ID resolves to a non-empty display name, emits a resolved item segment
     *   containing only the localized display name (hiding the raw tag / modid:name).
     * - When a [mob:...]/[entity:...] tag or non-item bare ID resolves to an entity, emits a resolved entity segment
     *   containing only the mob's clean localized name (hiding the raw tag / registry ID).
     * - When neither resolves, emits a plain text segment preserving the original raw text untouched.
     */
    public static List<ResolvedSegment> resolveSegments(
            String formattedLine,
            ItemDisplayResolver resolver,
            EntityDisplayResolver entityResolver
    ) {
        List<Segment> raw = tokenizeInlineItems(formattedLine);
        if (raw.isEmpty()) {
            return Collections.emptyList();
        }
        List<ResolvedSegment> out = new ArrayList<ResolvedSegment>(raw.size());
        for (Segment seg : raw) {
            if (seg.isItemRef() && resolver != null) {
                String display = resolver.resolveDisplayName(seg.itemId());
                if (display != null && !display.trim().isEmpty()) {
                    out.add(new ResolvedSegment(true, false, seg.itemId(), display.trim()));
                    continue;
                }
            }
            String entityDisplay = resolveEntityDisplay(seg, entityResolver);
            if (entityDisplay != null && !entityDisplay.isEmpty()) {
                out.add(new ResolvedSegment(false, true, seg.itemId(), entityDisplay));
                continue;
            }
            out.add(new ResolvedSegment(false, false, "", seg.text()));
        }
        return out;
    }

    /**
     * Formats Markdown + emojis and wraps into visual lines that fit within maxWidth,
     * measuring resolved inline item mentions by (iconAdvance + localized display name width)
     * and keeping each resolved item mention atomic on a single line.
     */
    public static List<String> wrapDocument(
            String rawText,
            int maxWidth,
            int iconAdvance,
            TextWidthMeasurer measurer,
            ItemDisplayResolver resolver
    ) {
        return wrapDocument(rawText, maxWidth, iconAdvance, measurer, resolver, null);
    }

    /**
     * Formats Markdown + emojis and wraps into visual lines that fit within maxWidth,
     * measuring resolved inline item mentions by (iconAdvance + display name width)
     * and resolved mob/entity mentions by display name width.
     */
    public static List<String> wrapDocument(
            String rawText,
            int maxWidth,
            int iconAdvance,
            TextWidthMeasurer measurer,
            ItemDisplayResolver resolver,
            EntityDisplayResolver entityResolver
    ) {
        List<String> out = new ArrayList<String>();
        if (rawText == null || rawText.isEmpty() || measurer == null) {
            return out;
        }
        int safeW = Math.max(24, maxWidth);
        List<String> formattedLines = formatDocument(rawText);
        for (String line : formattedLines) {
            if (line.isEmpty()) {
                out.add("");
            } else {
                out.addAll(wrapLine(line, safeW, iconAdvance, measurer, resolver, entityResolver));
            }
        }
        return out;
    }

    /**
     * Wraps a single section-code formatted line to maxWidth, measuring resolved item mentions
     * using iconAdvance + displayName width and leaving unresolved mentions as raw text.
     */
    public static List<String> wrapLine(
            String formattedLine,
            int maxWidth,
            int iconAdvance,
            TextWidthMeasurer measurer,
            ItemDisplayResolver resolver
    ) {
        return wrapLine(formattedLine, maxWidth, iconAdvance, measurer, resolver, null);
    }

    /**
     * Wraps a single section-code formatted line to maxWidth, measuring resolved item mentions
     * using iconAdvance + displayName width, resolved mob/entity mentions using displayName width,
     * and leaving unresolved mentions as raw text.
     */
    public static List<String> wrapLine(
            String formattedLine,
            int maxWidth,
            int iconAdvance,
            TextWidthMeasurer measurer,
            ItemDisplayResolver resolver,
            EntityDisplayResolver entityResolver
    ) {
        List<String> outLines = new ArrayList<String>();
        if (formattedLine == null || formattedLine.isEmpty()) {
            outLines.add("");
            return outLines;
        }
        if (measurer == null) {
            outLines.add(formattedLine);
            return outLines;
        }
        int safeW = Math.max(24, maxWidth);
        List<Segment> segments = tokenizeInlineItems(formattedLine);
        StringBuilder currentLine = new StringBuilder();
        int currentWidth = 0;
        String activeFormat = "";

        for (Segment seg : segments) {
            if (seg.isItemRef() && resolver != null) {
                String display = resolver.resolveDisplayName(seg.itemId());
                if (display != null && !display.trim().isEmpty()) {
                    int itemW = Math.max(0, iconAdvance) + measurer.getStringWidth(activeFormat + display.trim());
                    if (currentWidth > 0 && currentWidth + itemW > safeW) {
                        outLines.add(currentLine.toString());
                        currentLine.setLength(0);
                        currentLine.append(activeFormat);
                        currentWidth = 0;
                    }
                    currentLine.append(seg.text());
                    currentWidth += itemW;
                    continue;
                }
            }
            String entityDisplay = resolveEntityDisplay(seg, entityResolver);
            if (entityDisplay != null && !entityDisplay.isEmpty()) {
                int entityW = measurer.getStringWidth(activeFormat + entityDisplay);
                if (currentWidth > 0 && currentWidth + entityW > safeW) {
                    outLines.add(currentLine.toString());
                    currentLine.setLength(0);
                    currentLine.append(activeFormat);
                    currentWidth = 0;
                }
                currentLine.append(seg.text());
                currentWidth += entityW;
                continue;
            }
            // Plain text or unresolved item mention: wrap normally preserving raw text
            String text = seg.text();
            int len = text.length();
            int idx = 0;
            while (idx < len) {
                if (text.charAt(idx) == ' ') {
                    int start = idx;
                    while (idx < len && text.charAt(idx) == ' ') {
                        idx++;
                    }
                    String ws = text.substring(start, idx);
                    if (currentWidth == 0 && !outLines.isEmpty()) {
                        // Drop leading spaces at the start of wrapped continuation lines
                        continue;
                    }
                    int wsW = measurer.getStringWidth(activeFormat + ws);
                    if (currentWidth > 0 && currentWidth + wsW > safeW) {
                        outLines.add(currentLine.toString());
                        currentLine.setLength(0);
                        currentLine.append(activeFormat);
                        currentWidth = 0;
                    } else {
                        currentLine.append(ws);
                        currentWidth += wsW;
                    }
                } else {
                    int start = idx;
                    while (idx < len && text.charAt(idx) != ' ') {
                        idx++;
                    }
                    String word = text.substring(start, idx);
                    int wordW = measurer.getStringWidth(activeFormat + word);
                    if (wordW == 0) {
                        currentLine.append(word);
                        activeFormat = advanceFormat(activeFormat, word);
                    } else if (wordW <= safeW) {
                        if (currentWidth > 0 && currentWidth + wordW > safeW) {
                            outLines.add(currentLine.toString());
                            currentLine.setLength(0);
                            currentLine.append(activeFormat);
                            currentWidth = 0;
                        }
                        currentLine.append(word);
                        currentWidth += wordW;
                        activeFormat = advanceFormat(activeFormat, word);
                    } else {
                        // Single word/CJK run wider than safeW: wrap char-by-char keeping §<code> pairs intact
                        int ci = 0;
                        int wLen = word.length();
                        while (ci < wLen) {
                            char ch = word.charAt(ci);
                            if (ch == '\u00A7' && ci + 1 < wLen && isSectionCodeChar(word.charAt(ci + 1))) {
                                char code = word.charAt(ci + 1);
                                currentLine.append(ch).append(code);
                                activeFormat = applySectionCode(activeFormat, code);
                                ci += 2;
                                continue;
                            }
                            String one = String.valueOf(ch);
                            int cw = measurer.getStringWidth(activeFormat + one);
                            if (currentWidth > 0 && currentWidth + cw > safeW) {
                                outLines.add(currentLine.toString());
                                currentLine.setLength(0);
                                currentLine.append(activeFormat);
                                currentWidth = 0;
                            }
                            currentLine.append(ch);
                            currentWidth += cw;
                            ci++;
                        }
                    }
                }
            }
        }

        if (currentLine.length() > 0 || outLines.isEmpty()) {
            outLines.add(currentLine.toString());
        }
        return outLines;
    }

    private static String advanceFormat(String currentFormat, String text) {
        String fmt = currentFormat;
        int n = text.length();
        for (int i = 0; i < n; i++) {
            if (text.charAt(i) == '\u00A7' && i + 1 < n && isSectionCodeChar(text.charAt(i + 1))) {
                fmt = applySectionCode(fmt, text.charAt(i + 1));
                i++;
            }
        }
        return fmt;
    }

    private static String applySectionCode(String currentFormat, char rawCode) {
        char code = Character.toLowerCase(rawCode);
        if (code == 'r') {
            return "";
        }
        if ((code >= '0' && code <= '9') || (code >= 'a' && code <= 'f')) {
            return "\u00A7" + code;
        }
        if (code >= 'k' && code <= 'o') {
            String token = "\u00A7" + code;
            return currentFormat.contains(token) ? currentFormat : (currentFormat + token);
        }
        return currentFormat;
    }

    private static boolean isSectionCodeChar(char c) {
        return (c >= '0' && c <= '9')
                || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')
                || (c >= 'k' && c <= 'o') || (c >= 'K' && c <= 'O')
                || c == 'r' || c == 'R';
    }

    private static boolean isBoundaryChar(char c) {
        return !((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '_' || c == ':' || c == '/' || c == '.' || c == '-');
    }

    private static boolean isNonItemPrefix(String token) {
        String lower = token.toLowerCase(Locale.ROOT);
        return lower.startsWith("http:") || lower.startsWith("https:")
                || lower.startsWith("file:") || lower.startsWith("ftp:")
                || lower.startsWith("mailto:") || lower.startsWith("name:")
                || lower.startsWith("dim:") || lower.startsWith("tier:")
                || lower.startsWith("step:") || lower.startsWith("mode:");
    }
}
