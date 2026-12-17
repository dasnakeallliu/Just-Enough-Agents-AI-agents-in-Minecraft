package com.justenoughagents.client.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java Markdown, Emoji, and Minecraft item-ID parser used by both the Chat UI and Sight HUD response card.
 * Keeps no Minecraft rendering dependencies so it can be unit-tested cleanly on the JVM.
 */
public final class RichTextParser {
    public enum LineKind {
        NORMAL,
        HEADING,
        BULLET,
        CODE_BLOCK
    }

    public enum SpanKind {
        TEXT,
        BOLD,
        ITALIC,
        CODE,
        ITEM,
        ENTITY
    }

    public record Span(SpanKind kind, String text, String itemId, SpanKind fallbackKind) {
        public boolean wasCode() {
            return fallbackKind == SpanKind.CODE;
        }

        public static Span text(String text) {
            return new Span(SpanKind.TEXT, text, null, SpanKind.TEXT);
        }

        public static Span bold(String text) {
            return new Span(SpanKind.BOLD, text, null, SpanKind.BOLD);
        }

        public static Span italic(String text) {
            return new Span(SpanKind.ITALIC, text, null, SpanKind.ITALIC);
        }

        public static Span code(String text) {
            return new Span(SpanKind.CODE, text, null, SpanKind.CODE);
        }

        public static Span item(String itemId, String originalText, SpanKind fallbackKind) {
            return new Span(SpanKind.ITEM, originalText, itemId, fallbackKind == null ? SpanKind.TEXT : fallbackKind);
        }

        public static Span item(String itemId, String originalText, boolean wasCode) {
            return item(itemId, originalText, wasCode ? SpanKind.CODE : SpanKind.TEXT);
        }

        public static Span entity(String entityId, String originalText, SpanKind fallbackKind) {
            return new Span(SpanKind.ENTITY, originalText, entityId, fallbackKind == null ? SpanKind.TEXT : fallbackKind);
        }

        public static Span entity(String entityId, String originalText, boolean wasCode) {
            return entity(entityId, originalText, wasCode ? SpanKind.CODE : SpanKind.TEXT);
        }

        public String entityId() {
            return kind == SpanKind.ENTITY ? itemId : null;
        }
    }

    public record ParsedLine(LineKind kind, int headingLevel, int indentSpaces, List<Span> spans) {
    }

    private static final Pattern HEADING_PATTERN = Pattern.compile("^\\s*(#{1,4})\\s+(.*)$");
    private static final Pattern BULLET_PATTERN = Pattern.compile("^(\\s*)[-*•]\\s+(.*)$");
    private static final Pattern EXPLICIT_ITEM_PATTERN = Pattern.compile("\\[item:([a-z0-9_.-]+:[a-z0-9_./-]+)]");
    private static final Pattern EXPLICIT_ENTITY_PATTERN = Pattern.compile("\\[(?:mob|entity):([a-z0-9_.-]+:[a-z0-9_./-]+)]");
    private static final Pattern BARE_ITEM_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_/:])([a-z][a-z0-9_.-]{1,31}:[a-z0-9_./-]{1,64})(?![A-Za-z0-9_/:])"
    );
    private static final Pattern ITEM_MENTION_PATTERN = Pattern.compile(
            "\\[item:([a-z0-9_.-]+:[a-z0-9_./-]+)]"
                    + "|\\[(?:mob|entity):([a-z0-9_.-]+:[a-z0-9_./-]+)]"
                    + "|(?<![A-Za-z0-9_/:])([a-z][a-z0-9_.-]{1,31}:[a-z0-9_./-]{1,64})(?![A-Za-z0-9_/:])"
    );
    private static final Pattern INLINE_TOKEN_PATTERN = Pattern.compile(
            "(\\[item:[a-z0-9_.-]+:[a-z0-9_./-]+])"
                    + "|(\\[(?:mob|entity):[a-z0-9_.-]+:[a-z0-9_./-]+])"
                    + "|(`[^`]+`)"
                    + "|(\\*\\*[^*]+\\*\\*)"
                    + "|(\\*[^*\\s][^*]*\\*|\\*[^*\\s]\\*)"
    );
    private static final Pattern EMOJI_SHORTCODE_PATTERN = Pattern.compile(":([a-z0-9_+-]{2,24}):");

    private static final Set<String> NON_ITEM_SCHEMES = Set.of(
            "http", "https", "ftp", "file", "mailto", "ws", "wss", "data", "tel"
    );

    private static final Map<String, String> EMOJI_SHORTCODES = Map.ofEntries(
            Map.entry("check", "\u2705"),
            Map.entry("white_check_mark", "\u2705"),
            Map.entry("heavy_check_mark", "\u2714"),
            Map.entry("x", "\u274C"),
            Map.entry("cross_mark", "\u274C"),
            Map.entry("warning", "\u26A0"),
            Map.entry("fire", "\uD83D\uDD25"),
            Map.entry("star", "\u2B50"),
            Map.entry("sparkles", "\u2728"),
            Map.entry("bulb", "\uD83D\uDCA1"),
            Map.entry("pickaxe", "\u26CF"),
            Map.entry("sword", "\u2694"),
            Map.entry("shield", "\uD83D\uDEE1"),
            Map.entry("chest", "\uD83D\uDCE6"),
            Map.entry("gem", "\uD83D\uDC8E"),
            Map.entry("diamond", "\uD83D\uDC8E"),
            Map.entry("gear", "\u2699"),
            Map.entry("wrench", "\uD83D\uDD27"),
            Map.entry("heart", "\u2764"),
            Map.entry("rocket", "\uD83D\uDE80"),
            Map.entry("compass", "\uD83E\uDDED"),
            Map.entry("book", "\uD83D\uDCD6"),
            Map.entry("info", "\u2139"),
            Map.entry("eyes", "\uD83D\uDC40"),
            Map.entry("thumbsup", "\uD83D\uDC4D"),
            Map.entry("tada", "\uD83C\uDF89"),
            Map.entry("thinking", "\uD83E\uDD14"),
            Map.entry("zap", "\u26A1")
    );

    private RichTextParser() {
    }

    public static String expandEmojiShortcodes(String input) {
        if (input == null || input.isEmpty() || !input.contains(":")) {
            return input == null ? "" : input;
        }
        Matcher m = EMOJI_SHORTCODE_PATTERN.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String key = m.group(1);
            String replacement = EMOJI_SHORTCODES.get(key);
            if (replacement != null) {
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public static boolean looksLikeItemId(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        int colon = candidate.indexOf(':');
        if (colon <= 0 || colon == candidate.length() - 1) {
            return false;
        }
        String ns = candidate.substring(0, colon);
        String path = candidate.substring(colon + 1);
        if (NON_ITEM_SCHEMES.contains(ns)) {
            return false;
        }
        // Reject pure numeric paths like timestamps (12:30)
        boolean hasLetter = false;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c >= 'a' && c <= 'z') {
                hasLetter = true;
                break;
            }
        }
        return hasLetter;
    }

    /**
     * Converts a registry ID such as {@code minecraft:iron_golem} into a clean Title Case display name
     * ({@code Iron Golem}) for fallback use when entity registries are unavailable (e.g. unit tests).
     */
    public static String formatEntityFallbackName(String entityId) {
        if (entityId == null || entityId.isBlank()) {
            return null;
        }
        String trimmed = entityId.trim();
        int colon = trimmed.indexOf(':');
        String path = colon >= 0 ? trimmed.substring(colon + 1) : trimmed;
        if (path.isBlank()) {
            return null;
        }
        String[] parts = path.split("[_/-]+");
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
                sb.append(part.substring(1));
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    public static List<ParsedLine> parse(String markdown) {
        List<ParsedLine> result = new ArrayList<>();
        if (markdown == null || markdown.isEmpty()) {
            return result;
        }

        String[] rawLines = markdown.split("\\r?\\n", -1);
        boolean inCodeBlock = false;
        for (String rawLine : rawLines) {
            String trimmed = rawLine.trim();
            if (trimmed.startsWith("```")) {
                inCodeBlock = !inCodeBlock;
                continue;
            }
            if (inCodeBlock) {
                result.add(new ParsedLine(LineKind.CODE_BLOCK, 0, 0, List.of(Span.code(rawLine))));
                continue;
            }
            if (trimmed.isEmpty()) {
                result.add(new ParsedLine(LineKind.NORMAL, 0, 0, List.of()));
                continue;
            }

            Matcher headingMatcher = HEADING_PATTERN.matcher(rawLine);
            if (headingMatcher.matches()) {
                int level = headingMatcher.group(1).length();
                String body = headingMatcher.group(2);
                result.add(new ParsedLine(LineKind.HEADING, level, 0, parseInline(body, SpanKind.BOLD)));
                continue;
            }

            Matcher bulletMatcher = BULLET_PATTERN.matcher(rawLine);
            if (bulletMatcher.matches()) {
                int indent = bulletMatcher.group(1).length();
                String body = bulletMatcher.group(2);
                result.add(new ParsedLine(LineKind.BULLET, 0, indent, parseInline(body, SpanKind.TEXT)));
                continue;
            }

            result.add(new ParsedLine(LineKind.NORMAL, 0, 0, parseInline(rawLine, SpanKind.TEXT)));
        }
        return result;
    }

    private static List<Span> parseInline(String line, SpanKind defaultKind) {
        String expanded = expandEmojiShortcodes(line);
        List<Span> spans = new ArrayList<>();
        Matcher m = INLINE_TOKEN_PATTERN.matcher(expanded);
        int cursor = 0;

        while (m.find()) {
            if (m.start() > cursor) {
                appendPlainWithBareItems(expanded.substring(cursor, m.start()), defaultKind, spans);
            }
            String token = m.group(0);
            if (m.group(1) != null) {
                // Explicit [item:modid:path] — preserve raw token if unresolved
                Matcher im = EXPLICIT_ITEM_PATTERN.matcher(token);
                if (im.matches() && looksLikeItemId(im.group(1))) {
                    spans.add(Span.item(im.group(1), token, defaultKind));
                } else {
                    spans.add(new Span(defaultKind, token, null, defaultKind));
                }
            } else if (m.group(2) != null) {
                // Explicit [mob:modid:path] or [entity:modid:path]
                Matcher em = EXPLICIT_ENTITY_PATTERN.matcher(token);
                if (em.matches() && looksLikeItemId(em.group(1))) {
                    spans.add(Span.entity(em.group(1), token, defaultKind));
                } else {
                    spans.add(new Span(defaultKind, token, null, defaultKind));
                }
            } else if (m.group(3) != null) {
                // Inline `code` — if the code text itself is an explicit mob/entity tag or clean registry ID
                String inner = token.substring(1, token.length() - 1);
                String innerTrimmed = inner.trim();
                Matcher em = EXPLICIT_ENTITY_PATTERN.matcher(innerTrimmed);
                Matcher im = EXPLICIT_ITEM_PATTERN.matcher(innerTrimmed);
                if (em.matches() && looksLikeItemId(em.group(1))) {
                    spans.add(Span.entity(em.group(1), inner, SpanKind.CODE));
                } else if (im.matches() && looksLikeItemId(im.group(1))) {
                    spans.add(Span.item(im.group(1), inner, SpanKind.CODE));
                } else if (looksLikeItemId(innerTrimmed) && innerTrimmed.matches("[a-z][a-z0-9_.-]{1,31}:[a-z0-9_./-]{1,64}")) {
                    spans.add(Span.item(innerTrimmed, inner, SpanKind.CODE));
                } else {
                    spans.add(Span.code(inner));
                }
            } else if (m.group(4) != null) {
                // **bold**
                String inner = token.substring(2, token.length() - 2);
                appendPlainWithBareItems(inner, SpanKind.BOLD, spans);
            } else if (m.group(5) != null) {
                // *italic*
                String inner = token.substring(1, token.length() - 1);
                appendPlainWithBareItems(inner, SpanKind.ITALIC, spans);
            }
            cursor = m.end();
        }

        if (cursor < expanded.length()) {
            appendPlainWithBareItems(expanded.substring(cursor), defaultKind, spans);
        }
        return spans;
    }

    private static void appendPlainWithBareItems(String text, SpanKind kind, List<Span> out) {
        if (text == null || text.isEmpty()) {
            return;
        }
        Matcher m = ITEM_MENTION_PATTERN.matcher(text);
        int cursor = 0;
        while (m.find()) {
            boolean isExplicitEntity = m.group(2) != null;
            String candidate = m.group(1) != null ? m.group(1) : (isExplicitEntity ? m.group(2) : m.group(3));
            if (!looksLikeItemId(candidate)) {
                continue;
            }
            if (m.start() > cursor) {
                out.add(new Span(kind, text.substring(cursor, m.start()), null, kind));
            }
            // Preserve the exact matched text (e.g. "[item:foo:bar]", "[mob:foo:bar]", or "foo:bar") for unresolved fallback
            if (isExplicitEntity) {
                out.add(Span.entity(candidate, m.group(0), kind));
            } else {
                out.add(Span.item(candidate, m.group(0), kind));
            }
            cursor = m.end();
        }
        if (cursor < text.length()) {
            out.add(new Span(kind, text.substring(cursor), null, kind));
        }
    }
}
