package com.justenoughagents.client.gui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java Markdown, Emoji-fallback, and inline Minecraft Item-ID parser.
 * Supports **bold**, *italic/highlight*, `code`, # headings, - bullets, fenced code blocks,
 * [item:modid:item] tags, bare modid:item IDs, and clean ASCII/BMP emoji fallbacks so
 * Minecraft's bitmap font never renders broken tofu glyphs.
 */
public final class ChatMarkdownParser {

    public enum LineKind {
        NORMAL,
        HEADING_1,
        HEADING_2,
        HEADING_3,
        BULLET,
        CODE_BLOCK,
        THINKING
    }

    public enum SpanKind {
        TEXT,
        ITEM_ICON,
        ENTITY_NAME
    }

    public record Span(
            SpanKind kind,
            String text,
            String itemId,
            boolean bold,
            boolean italic,
            boolean code
    ) {
        public static Span text(String text, boolean bold, boolean italic, boolean code) {
            return new Span(SpanKind.TEXT, text, "", bold, italic, code);
        }

        public static Span itemIcon(String itemId, String displayText, boolean bold, boolean italic, boolean code) {
            return new Span(SpanKind.ITEM_ICON, displayText, itemId, bold, italic, code);
        }

        public static Span entityName(String entityId, String displayText, boolean bold, boolean italic, boolean code) {
            return new Span(SpanKind.ENTITY_NAME, displayText, entityId, bold, italic, code);
        }
    }

    public record ParsedLine(
            LineKind kind,
            int indent,
            List<Span> spans
    ) {
    }

    // Matches [item:modid:path], [mob:modid:path] / [entity:modid:path], OR bare modid:path
    // (not preceded by :// or scheme-like http:/https:/file:, and not swallowing trailing sentence period)
    private static final Pattern TAG_OR_ID = Pattern.compile(
            "\\[item:([a-z0-9_.-]+:[a-z0-9_./-]+)]"
                    + "|\\[(?:mob|entity):([a-z0-9_.-]+:[a-z0-9_./-]+)]"
                    + "|(?<![a-zA-Z0-9_./:-])([a-z][a-z0-9_.-]{1,31}:[a-z0-9_./-]{1,63}[a-z0-9_-])(?![a-zA-Z0-9_/-]|\\.[a-zA-Z0-9_-]|://)"
    );

    private static final Map<String, String> EMOJI_MAP = new LinkedHashMap<>();

    static {
        // Status & indicators
        EMOJI_MAP.put("\u2705", "[OK]");       // ✅
        EMOJI_MAP.put("\u274C", "[X]");        // ❌
        EMOJI_MAP.put("\u274E", "[X]");        // ❎
        EMOJI_MAP.put("\u26A0", "[!]");        // ⚠
        EMOJI_MAP.put("\u2757", "[!]");        // ❗
        EMOJI_MAP.put("\u2753", "[?]");        // ❓
        EMOJI_MAP.put("\u2139", "[i]");        // ℹ
        EMOJI_MAP.put("\u2714", "[OK]");       // ✔
        EMOJI_MAP.put("\u2716", "[X]");        // ✖
        EMOJI_MAP.put("\uD83D\uDFE2", "[ON]"); // 🟢
        EMOJI_MAP.put("\uD83D\uDD34", "[OFF]");// 🔴
        EMOJI_MAP.put("\uD83D\uDFE1", "[~]");  // 🟡

        // Minecraft & gaming icons
        EMOJI_MAP.put("\u26CF", "[Mine]");     // ⛏
        EMOJI_MAP.put("\u2694", "[Combat]");   // ⚔
        EMOJI_MAP.put("\uD83D\uDEE1", "[Shield]"); // 🛡
        EMOJI_MAP.put("\uD83D\uDC8E", "[Gem]");    // 💎
        EMOJI_MAP.put("\uD83D\uDCE6", "[Box]");    // 📦
        EMOJI_MAP.put("\uD83E\uDDF1", "[Block]");  // 🧱
        EMOJI_MAP.put("\uD83C\uDF32", "[Tree]");   // 🌲
        EMOJI_MAP.put("\uD83D\uDD25", "[Fire]");   // 🔥
        EMOJI_MAP.put("\uD83D\uDCA7", "[Fluid]");  // 💧
        EMOJI_MAP.put("\u26A1", "[Power]");        // ⚡
        EMOJI_MAP.put("\uD83D\uDD0B", "[Energy]"); // 🔋
        EMOJI_MAP.put("\uD83C\uDFED", "[Factory]");// 🏭
        EMOJI_MAP.put("\uD83C\uDFD7", "[Build]");  // 🏗
        EMOJI_MAP.put("\uD83E\uDDEA", "[Brew]");   // 🧪
        EMOJI_MAP.put("\uD83D\uDD27", "[Tool]");   // 🔧
        EMOJI_MAP.put("\u2699", "[Gear]");         // ⚙
        EMOJI_MAP.put("\uD83D\uDD28", "[Craft]");  // 🔨

        // UI & communication
        EMOJI_MAP.put("\uD83D\uDCA1", "[Tip]");    // 💡
        EMOJI_MAP.put("\uD83E\uDDE0", "[Think]");  // 🧠
        EMOJI_MAP.put("\uD83E\uDD16", "[AI]");     // 🤖
        EMOJI_MAP.put("\uD83D\uDCCB", "[List]");   // 📋
        EMOJI_MAP.put("\uD83D\uDCCC", "[Pin]");    // 📌
        EMOJI_MAP.put("\uD83D\uDCCD", "[Pin]");    // 📍
        EMOJI_MAP.put("\uD83E\uDDED", "[Nav]");    // 🧭
        EMOJI_MAP.put("\uD83D\uDD0D", "[Search]"); // 🔍
        EMOJI_MAP.put("\uD83D\uDD0E", "[Search]"); // 🔎
        EMOJI_MAP.put("\uD83D\uDCC1", "[Dir]");    // 📁
        EMOJI_MAP.put("\uD83D\uDCC4", "[File]");   // 📄
        EMOJI_MAP.put("\uD83D\uDCDC", "[Script]"); // 📜
        EMOJI_MAP.put("\uD83C\uDFAF", "[Goal]");   // 🎯
        EMOJI_MAP.put("\uD83D\uDE80", "[Go]");     // 🚀
        EMOJI_MAP.put("\uD83C\uDF89", "[!]");      // 🎉
        EMOJI_MAP.put("\u2728", "*");              // ✨
        EMOJI_MAP.put("\u2B50", "*");              // ⭐
        EMOJI_MAP.put("\u2764", "<3");             // ❤
        EMOJI_MAP.put("\uD83D\uDC4D", "[+1]");     // 👍
        EMOJI_MAP.put("\uD83D\uDC4E", "[-1]");     // 👎
        EMOJI_MAP.put("\u23F0", "[Time]");         // ⏰
        EMOJI_MAP.put("\u23F1", "[Time]");         // ⏱
        EMOJI_MAP.put("\u27A1", "->");             // ➡
        EMOJI_MAP.put("\u2B05", "<-");             // ⬅
        EMOJI_MAP.put("\u2B06", "^");              // ⬆
        EMOJI_MAP.put("\u2B07", "v");              // ⬇
        EMOJI_MAP.put("\u2192", "->");             // →
        EMOJI_MAP.put("\u2190", "<-");             // ←
    }

    private ChatMarkdownParser() {
    }

    /**
     * Converts Unicode emojis into clean ASCII/BMP-safe labels and removes invisible
     * variation selectors / joiners so Minecraft's font never displays tofu boxes.
     */
    public static String sanitizeEmojis(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        // First strip Variation Selector-16 (FE0F) and Zero-Width Joiner (200D)
        String s = input.replace("\uFE0F", "").replace("\u200D", "");
        // Replace known mapped emojis
        for (Map.Entry<String, String> entry : EMOJI_MAP.entrySet()) {
            if (s.contains(entry.getKey())) {
                s = s.replace(entry.getKey(), entry.getValue());
            }
        }
        // Replace any remaining supplementary-plane emojis (U+1F000..U+1FAFF) or skin-tone modifiers
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            int charCount = Character.charCount(cp);
            if (cp >= 0x1F3FB && cp <= 0x1F3FF) {
                // Emoji skin tone modifier: drop silently
                i += charCount;
                continue;
            }
            if ((cp >= 0x1F000 && cp <= 0x1FAFF) || (cp >= 0x1FB00 && cp <= 0x1FBFF)) {
                out.append("[*]");
            } else if ((cp >= 0x2600 && cp <= 0x27BF) && cp != 0x2605 && cp != 0x2606) {
                // Unmapped Misc Symbols / Dingbats that often tofu in default MC font
                out.append("*");
            } else {
                out.appendCodePoint(cp);
            }
            i += charCount;
        }
        return out.toString();
    }

    /**
     * Converts an entity registry ID (e.g. {@code minecraft:iron_golem}) into a clean Title Case display name
     * (e.g. {@code Iron Golem}) when registry localization is unavailable (such as in pure unit tests).
     */
    public static String formatEntityFallbackName(String entityId) {
        if (entityId == null || entityId.isBlank()) {
            return "";
        }
        int colon = entityId.indexOf(':');
        String path = colon >= 0 ? entityId.substring(colon + 1) : entityId;
        int slash = path.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < path.length()) {
            path = path.substring(slash + 1);
        }
        String[] parts = path.split("[_\\-.]+");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) {
                sb.append(part.substring(1).toLowerCase(Locale.ROOT));
            }
        }
        return sb.isEmpty() ? entityId : sb.toString();
    }

    /**
     * Parses a Markdown string into structured lines and inline spans (bold, italic, code, inline item icons, entity names).
     */
    public static List<ParsedLine> parseLines(String rawText, Predicate<String> validItemPredicate) {
        return parseLines(rawText, validItemPredicate, null, false);
    }

    public static List<ParsedLine> parseLines(String rawText, Predicate<String> validItemPredicate, boolean isThinkingBlock) {
        return parseLines(rawText, validItemPredicate, null, isThinkingBlock);
    }

    public static List<ParsedLine> parseLines(
            String rawText,
            Predicate<String> validItemPredicate,
            Function<String, String> entityNameResolver
    ) {
        return parseLines(rawText, validItemPredicate, entityNameResolver, false);
    }

    public static List<ParsedLine> parseLines(
            String rawText,
            Predicate<String> validItemPredicate,
            Function<String, String> entityNameResolver,
            boolean isThinkingBlock
    ) {
        List<ParsedLine> result = new ArrayList<>();
        if (rawText == null || rawText.isEmpty()) {
            return result;
        }
        Predicate<String> itemCheck = validItemPredicate != null ? validItemPredicate : id -> false;
        String clean = sanitizeEmojis(rawText);
        String[] rawLines = clean.split("\\r?\\n", -1);
        boolean inCodeFence = false;

        for (String line : rawLines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("```")) {
                inCodeFence = !inCodeFence;
                continue;
            }
            if (inCodeFence) {
                result.add(new ParsedLine(
                        LineKind.CODE_BLOCK,
                        1,
                        List.of(Span.text(line, false, false, true))
                ));
                continue;
            }
            if (trimmed.isEmpty()) {
                result.add(new ParsedLine(isThinkingBlock ? LineKind.THINKING : LineKind.NORMAL, 0, List.of()));
                continue;
            }

            if (isThinkingBlock) {
                result.add(new ParsedLine(LineKind.THINKING, 0, parseInlineSpans(line, itemCheck, entityNameResolver, false, true)));
                continue;
            }

            // Headings: ###, ##, #
            if (trimmed.startsWith("### ")) {
                String body = trimmed.substring(4).trim();
                result.add(new ParsedLine(LineKind.HEADING_3, 0, parseInlineSpans(body, itemCheck, entityNameResolver, true, false)));
                continue;
            }
            if (trimmed.startsWith("## ")) {
                String body = trimmed.substring(3).trim();
                result.add(new ParsedLine(LineKind.HEADING_2, 0, parseInlineSpans(body, itemCheck, entityNameResolver, true, false)));
                continue;
            }
            if (trimmed.startsWith("# ")) {
                String body = trimmed.substring(2).trim();
                result.add(new ParsedLine(LineKind.HEADING_1, 0, parseInlineSpans(body, itemCheck, entityNameResolver, true, false)));
                continue;
            }

            // Bullets: "- ", "* ", "• " (with optional leading spaces)
            int leadingSpaces = 0;
            while (leadingSpaces < line.length() && line.charAt(leadingSpaces) == ' ') {
                leadingSpaces++;
            }
            String afterSpaces = line.substring(leadingSpaces);
            if (afterSpaces.startsWith("- ") || afterSpaces.startsWith("* ") || afterSpaces.startsWith("\u2022 ")) {
                int indentLevel = Math.min(3, leadingSpaces / 2);
                String body = afterSpaces.substring(2);
                result.add(new ParsedLine(LineKind.BULLET, indentLevel, parseInlineSpans(body, itemCheck, entityNameResolver, false, false)));
                continue;
            }

            result.add(new ParsedLine(LineKind.NORMAL, 0, parseInlineSpans(line, itemCheck, entityNameResolver, false, false)));
        }
        return result;
    }

    private static List<Span> parseInlineSpans(
            String text,
            Predicate<String> itemCheck,
            Function<String, String> entityNameResolver,
            boolean defaultBold,
            boolean defaultItalic
    ) {
        List<Span> spans = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return spans;
        }
        int len = text.length();
        int i = 0;
        boolean bold = defaultBold;
        boolean italic = defaultItalic;
        StringBuilder buf = new StringBuilder();

        while (i < len) {
            char c = text.charAt(i);

            // Inline `code`
            if (c == '`') {
                int close = text.indexOf('`', i + 1);
                if (close > i + 1) {
                    flushTextWithItems(buf, spans, itemCheck, entityNameResolver, bold, italic, false);
                    String codeText = text.substring(i + 1, close);
                    flushTextWithItems(new StringBuilder(codeText), spans, itemCheck, entityNameResolver, bold, italic, true);
                    i = close + 1;
                    continue;
                }
            }

            // **bold**
            if (c == '*' && i + 1 < len && text.charAt(i + 1) == '*') {
                int close = text.indexOf("**", i + 2);
                if (close > i + 2) {
                    flushTextWithItems(buf, spans, itemCheck, entityNameResolver, bold, italic, false);
                    String inner = text.substring(i + 2, close);
                    spans.addAll(parseInlineSpans(inner, itemCheck, entityNameResolver, true, italic));
                    i = close + 2;
                    continue;
                }
            }

            // *italic* (only when not followed by space and has a closing *)
            if (c == '*' && i + 1 < len && text.charAt(i + 1) != ' ' && text.charAt(i + 1) != '*') {
                int close = text.indexOf('*', i + 1);
                if (close > i + 1 && text.charAt(close - 1) != ' ') {
                    flushTextWithItems(buf, spans, itemCheck, entityNameResolver, bold, italic, false);
                    String inner = text.substring(i + 1, close);
                    spans.addAll(parseInlineSpans(inner, itemCheck, entityNameResolver, bold, true));
                    i = close + 1;
                    continue;
                }
            }

            buf.append(c);
            i++;
        }

        flushTextWithItems(buf, spans, itemCheck, entityNameResolver, bold, italic, false);
        return spans;
    }

    private static void flushTextWithItems(
            StringBuilder buf,
            List<Span> out,
            Predicate<String> itemCheck,
            Function<String, String> entityNameResolver,
            boolean bold,
            boolean italic,
            boolean code
    ) {
        if (buf.isEmpty()) {
            return;
        }
        String chunk = buf.toString();
        buf.setLength(0);

        Matcher m = TAG_OR_ID.matcher(chunk);
        int lastEnd = 0;
        while (m.find()) {
            String explicitItemTag = m.group(1);
            String explicitEntityTag = m.group(2);
            String bareId = m.group(3);

            if (explicitItemTag != null) {
                String lower = explicitItemTag.toLowerCase(Locale.ROOT);
                if (lower.startsWith("http:") || lower.startsWith("https:") || lower.startsWith("file:")) {
                    continue;
                }
                if (!itemCheck.test(lower)) {
                    continue;
                }
                if (m.start() > lastEnd) {
                    out.add(Span.text(chunk.substring(lastEnd, m.start()), bold, italic, code));
                }
                // Hide raw [item:...] tag; RichTextRenderer resolves localized ItemStack hover name.
                out.add(Span.itemIcon(lower, "", bold, italic, code));
                lastEnd = m.end();
                continue;
            }

            if (explicitEntityTag != null) {
                String lower = explicitEntityTag.toLowerCase(Locale.ROOT);
                if (lower.startsWith("http:") || lower.startsWith("https:") || lower.startsWith("file:")) {
                    continue;
                }
                String entityName = entityNameResolver != null
                        ? entityNameResolver.apply(lower)
                        : formatEntityFallbackName(lower);
                if (entityName == null || entityName.isBlank()) {
                    continue;
                }
                if (m.start() > lastEnd) {
                    out.add(Span.text(chunk.substring(lastEnd, m.start()), bold, italic, code));
                }
                // Hide raw [mob:...] / [entity:...] tag; render ONLY the mob's clean localized name.
                out.add(Span.entityName(lower, entityName, bold, italic, false));
                lastEnd = m.end();
                continue;
            }

            if (bareId != null) {
                String lower = bareId.toLowerCase(Locale.ROOT);
                if (lower.startsWith("http:") || lower.startsWith("https:") || lower.startsWith("file:")) {
                    continue;
                }
                if (itemCheck.test(lower)) {
                    if (m.start() > lastEnd) {
                        out.add(Span.text(chunk.substring(lastEnd, m.start()), bold, italic, code));
                    }
                    // Hide raw modid:id; RichTextRenderer resolves localized ItemStack hover name.
                    out.add(Span.itemIcon(lower, "", bold, italic, code));
                    lastEnd = m.end();
                    continue;
                }
                if (entityNameResolver != null) {
                    String entityName = entityNameResolver.apply(lower);
                    if (entityName != null && !entityName.isBlank()) {
                        if (m.start() > lastEnd) {
                            out.add(Span.text(chunk.substring(lastEnd, m.start()), bold, italic, code));
                        }
                        // Hide raw modid:mob_id; render ONLY the mob's clean localized name.
                        out.add(Span.entityName(lower, entityName, bold, italic, false));
                        lastEnd = m.end();
                    }
                }
            }
        }
        if (lastEnd < chunk.length()) {
            out.add(Span.text(chunk.substring(lastEnd), bold, italic, code));
        }
    }
}
