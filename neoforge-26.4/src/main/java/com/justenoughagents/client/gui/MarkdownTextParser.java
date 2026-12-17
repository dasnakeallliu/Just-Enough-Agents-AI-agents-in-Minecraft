package com.justenoughagents.client.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java Markdown, emoji shortcode, inline Minecraft item ID, and mob/entity mention parser.
 * Supports headings (#/##/###), bullets (-/*), quotes (>), dividers (---),
 * fenced code blocks, **bold**, *italic/highlight*, `inline code`, native Unicode emojis,
 * common :shortcode: emojis, [item:modid:item], [mob:modid:entity], [entity:modid:entity],
 * and bare modid:id tokens.
 */
public final class MarkdownTextParser {
    public enum LineKind {
        NORMAL,
        HEADING1,
        HEADING2,
        HEADING3,
        BULLET,
        QUOTE,
        CODE_LINE,
        DIVIDER
    }

    public record Span(
            String text,
            String itemId,
            boolean bold,
            boolean italic,
            boolean code,
            int colorOverride
    ) {
        public boolean isItem() {
            return itemId != null && !itemId.isEmpty();
        }

        public static Span text(String text, boolean bold, boolean italic, boolean code, int colorOverride) {
            return new Span(text, null, bold, italic, code, colorOverride);
        }

        public static Span item(String itemId, String displayText, boolean bold, boolean italic, boolean code, int colorOverride) {
            return new Span(displayText, itemId, bold, italic, code, colorOverride);
        }
    }

    public record ParsedLine(LineKind kind, int indentSpaces, List<Span> spans) {
    }

    private static final Map<String, String> EMOJI_SHORTCODES = Map.ofEntries(
            Map.entry(":check:", "✔"),
            Map.entry(":white_check_mark:", "✔"),
            Map.entry(":x:", "✘"),
            Map.entry(":cross:", "✘"),
            Map.entry(":star:", "★"),
            Map.entry(":sparkles:", "✨"),
            Map.entry(":sparkle:", "✨"),
            Map.entry(":fire:", "🔥"),
            Map.entry(":warning:", "⚠"),
            Map.entry(":warn:", "⚠"),
            Map.entry(":bulb:", "💡"),
            Map.entry(":idea:", "💡"),
            Map.entry(":gear:", "⚙"),
            Map.entry(":heart:", "❤"),
            Map.entry(":pickaxe:", "⛏"),
            Map.entry(":sword:", "⚔"),
            Map.entry(":diamond:", "💎"),
            Map.entry(":chest:", "📦"),
            Map.entry(":rocket:", "🚀"),
            Map.entry(":brain:", "🧠"),
            Map.entry(":eyes:", "👀"),
            Map.entry(":thumbsup:", "👍"),
            Map.entry(":+1:", "👍"),
            Map.entry(":info:", "ℹ"),
            Map.entry(":arrow_right:", "→"),
            Map.entry(":tada:", "🎉")
    );

    private static final Pattern SHORTCODE_PATTERN = Pattern.compile(":[a-z0-9_+]+:");
    // Matches [item:modid:path], [mob:modid:path], [entity:modid:path], OR bare modid:path
    // (avoiding URLs like http://, timestamps like 12:34, and trailing sentence dots)
    private static final Pattern TOKEN_PATTERN = Pattern.compile(
            "\\[item:([a-z0-9_.-]+:[a-z0-9_./-]+)]"
                    + "|\\[(?:mob|entity):([a-z0-9_.-]+:[a-z0-9_./-]+)]"
                    + "|(?<![a-zA-Z0-9_/:])([a-z][a-z0-9_.-]*:[a-z0-9_](?:[a-z0-9_./-]*[a-z0-9_/-])?)"
    );
    private static final Pattern SINGLE_ID_PATTERN = Pattern.compile("^[a-z][a-z0-9_.-]*:[a-z0-9_][a-z0-9_./-]*$");

    private MarkdownTextParser() {
    }

    public static String replaceEmojiShortcodes(String input) {
        if (input == null || input.indexOf(':') < 0) {
            return input == null ? "" : input;
        }
        Matcher m = SHORTCODE_PATTERN.matcher(input);
        StringBuilder sb = new StringBuilder(input.length());
        int last = 0;
        while (m.find()) {
            String replacement = EMOJI_SHORTCODES.get(m.group().toLowerCase(java.util.Locale.ROOT));
            if (replacement != null) {
                sb.append(input, last, m.start()).append(replacement);
                last = m.end();
            }
        }
        if (last == 0) {
            return input;
        }
        sb.append(input, last, input.length());
        return sb.toString();
    }

    public static List<ParsedLine> parse(String rawText, Predicate<String> isValidItemId) {
        Predicate<String> validator = isValidItemId != null ? isValidItemId : id -> false;
        return parseWithItemNames(rawText, id -> validator.test(id) ? id : null);
    }

    /**
     * Parses Markdown text and resolves item mentions using {@code itemDisplayNameResolver}.
     * Explicit {@code [mob:modid:id]} / {@code [entity:modid:id]} tags fall back to clean Title Case names.
     */
    public static List<ParsedLine> parseWithItemNames(String rawText, Function<String, String> itemDisplayNameResolver) {
        return parseWithNames(rawText, itemDisplayNameResolver, null);
    }

    /**
     * Parses Markdown text and resolves item mentions using {@code itemDisplayNameResolver} and
     * mob/entity mentions using {@code entityDisplayNameResolver}.
     * <ul>
     *   <li>Resolved items emit an item {@link Span} (with inline icon + localized display name, hiding the raw tag).</li>
     *   <li>Resolved mobs/entities ({@code [mob:modid:id]}, {@code [entity:modid:id]}, {@code `modid:id`},
     *       {@code **modid:id**}, or bare {@code modid:id} that does not resolve to an item) hide the raw tag/ID
     *       and emit a plain text {@link Span} containing only the clean localized display name.</li>
     *   <li>Explicit {@code [mob:...]} / {@code [entity:...]} tags fall back to clean Title Case if the resolver returns null.</li>
     *   <li>Unresolved non-item, non-entity strings are left untouched.</li>
     * </ul>
     */
    public static List<ParsedLine> parseWithNames(
            String rawText,
            Function<String, String> itemDisplayNameResolver,
            Function<String, String> entityDisplayNameResolver
    ) {
        List<ParsedLine> result = new ArrayList<>();
        if (rawText == null || rawText.isEmpty()) {
            return result;
        }
        Function<String, String> itemResolver = itemDisplayNameResolver != null ? itemDisplayNameResolver : id -> null;
        Function<String, String> entityResolver = entityDisplayNameResolver != null ? entityDisplayNameResolver : id -> null;
        String[] lines = rawText.split("\\r?\\n");
        boolean inCodeBlock = false;

        for (String rawLine : lines) {
            String trimmed = rawLine.trim();
            if (trimmed.startsWith("```")) {
                inCodeBlock = !inCodeBlock;
                continue;
            }
            if (inCodeBlock) {
                result.add(new ParsedLine(LineKind.CODE_LINE, 0,
                        List.of(Span.text(rawLine, false, false, true, 0xFF7DD3FC))));
                continue;
            }
            if (trimmed.isEmpty()) {
                result.add(new ParsedLine(LineKind.NORMAL, 0, List.of()));
                continue;
            }
            if (trimmed.matches("^([-*_])\\1{2,}$")) {
                result.add(new ParsedLine(LineKind.DIVIDER, 0, List.of()));
                continue;
            }

            // Headings
            if (trimmed.startsWith("### ")) {
                String body = replaceEmojiShortcodes(trimmed.substring(4).trim());
                result.add(new ParsedLine(LineKind.HEADING3, 0,
                        parseInline(body, true, false, 0xFF93C5FD, itemResolver, entityResolver)));
                continue;
            }
            if (trimmed.startsWith("## ")) {
                String body = replaceEmojiShortcodes(trimmed.substring(3).trim());
                result.add(new ParsedLine(LineKind.HEADING2, 0,
                        parseInline(body, true, false, 0xFF60A5FA, itemResolver, entityResolver)));
                continue;
            }
            if (trimmed.startsWith("# ")) {
                String body = replaceEmojiShortcodes(trimmed.substring(2).trim());
                result.add(new ParsedLine(LineKind.HEADING1, 0,
                        parseInline(body, true, false, 0xFFFBBF24, itemResolver, entityResolver)));
                continue;
            }

            // Blockquote
            if (trimmed.startsWith("> ")) {
                String body = replaceEmojiShortcodes(trimmed.substring(2).trim());
                result.add(new ParsedLine(LineKind.QUOTE, 2,
                        parseInline(body, false, true, 0xFF94A3B8, itemResolver, entityResolver)));
                continue;
            }

            // Bullet list (- , * , + )
            int leadingSpaces = 0;
            while (leadingSpaces < rawLine.length() && rawLine.charAt(leadingSpaces) == ' ') {
                leadingSpaces++;
            }
            String afterIndent = rawLine.substring(leadingSpaces);
            if ((afterIndent.startsWith("- ") || afterIndent.startsWith("* ") || afterIndent.startsWith("+ "))
                    && afterIndent.length() > 2) {
                String body = replaceEmojiShortcodes(afterIndent.substring(2).trim());
                List<Span> spans = new ArrayList<>();
                spans.add(Span.text("• ", true, false, false, 0xFF60A5FA));
                spans.addAll(parseInline(body, false, false, 0, itemResolver, entityResolver));
                result.add(new ParsedLine(LineKind.BULLET, Math.min(leadingSpaces, 6), spans));
                continue;
            }

            String withEmojis = replaceEmojiShortcodes(rawLine);
            result.add(new ParsedLine(LineKind.NORMAL, 0,
                    parseInline(withEmojis, false, false, 0, itemResolver, entityResolver)));
        }
        return result;
    }

    /**
     * Converts a registry ID like {@code minecraft:wither_skeleton} to a clean Title Case display name
     * ({@code Wither Skeleton}) for explicit {@code [mob:...]} / {@code [entity:...]} fallback.
     */
    public static String formatEntityFallbackName(String entityId) {
        if (entityId == null || entityId.isBlank()) {
            return null;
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
            if (part.isEmpty()) continue;
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) {
                sb.append(part.substring(1).toLowerCase(java.util.Locale.ROOT));
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    private static List<Span> parseInline(
            String text,
            boolean baseBold,
            boolean baseItalic,
            int baseColor,
            Function<String, String> itemDisplayNameResolver,
            Function<String, String> entityDisplayNameResolver
    ) {
        List<Span> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        int len = text.length();
        int i = 0;
        StringBuilder buf = new StringBuilder();
        boolean bold = baseBold;
        boolean italic = baseItalic;

        while (i < len) {
            // Inline code: `...`
            if (text.charAt(i) == '`') {
                int close = text.indexOf('`', i + 1);
                if (close > i + 1) {
                    flushWithTokens(out, buf, bold, italic, false, baseColor, itemDisplayNameResolver, entityDisplayNameResolver);
                    String codeContent = text.substring(i + 1, close);
                    Span resolvedCodeSpan = resolveInlineCodeToken(
                            codeContent, bold, italic, baseColor, itemDisplayNameResolver, entityDisplayNameResolver
                    );
                    if (resolvedCodeSpan != null) {
                        out.add(resolvedCodeSpan);
                    } else {
                        out.add(Span.text(codeContent, bold, italic, true, 0xFF7DD3FC));
                    }
                    i = close + 1;
                    continue;
                }
            }

            // Bold: **...**
            if (i + 1 < len && text.charAt(i) == '*' && text.charAt(i + 1) == '*') {
                int close = text.indexOf("**", i + 2);
                if (close > i + 2 || bold != baseBold) {
                    flushWithTokens(out, buf, bold, italic, false, baseColor, itemDisplayNameResolver, entityDisplayNameResolver);
                    bold = !bold;
                    i += 2;
                    continue;
                }
            }

            // Italic / highlight: *...*
            if (text.charAt(i) == '*') {
                int close = text.indexOf('*', i + 1);
                if (close > i + 1 || italic != baseItalic) {
                    flushWithTokens(out, buf, bold, italic, false, baseColor, itemDisplayNameResolver, entityDisplayNameResolver);
                    italic = !italic;
                    i += 1;
                    continue;
                }
            }

            buf.append(text.charAt(i));
            i++;
        }

        flushWithTokens(out, buf, bold, italic, false, baseColor, itemDisplayNameResolver, entityDisplayNameResolver);
        return out;
    }

    private static String resolveDisplayName(String candidateId, Function<String, String> resolver) {
        if (candidateId == null || candidateId.isEmpty() || resolver == null) {
            return null;
        }
        String name = resolver.apply(candidateId);
        return (name != null && !name.isBlank()) ? name : null;
    }

    private static Span resolveInlineCodeToken(
            String raw,
            boolean bold,
            boolean italic,
            int baseColor,
            Function<String, String> itemResolver,
            Function<String, String> entityResolver
    ) {
        if (raw == null) return null;
        String s = raw.trim();
        int effectiveColor = baseColor != 0 ? baseColor : (italic ? 0xFFFDE68A : 0);
        int itemColor = effectiveColor != 0 ? effectiveColor : 0xFF93C5FD;

        if (s.startsWith("[item:") && s.endsWith("]") && s.length() > 7) {
            String inner = s.substring(6, s.length() - 1).trim();
            if (SINGLE_ID_PATTERN.matcher(inner).matches()) {
                String itemName = resolveDisplayName(inner, itemResolver);
                if (itemName != null) {
                    return Span.item(inner, itemName, bold, italic, false, itemColor);
                }
            }
            return null;
        }
        if ((s.startsWith("[mob:") || s.startsWith("[entity:")) && s.endsWith("]")) {
            int prefixLen = s.startsWith("[mob:") ? 5 : 8;
            if (s.length() > prefixLen + 1) {
                String inner = s.substring(prefixLen, s.length() - 1).trim();
                if (SINGLE_ID_PATTERN.matcher(inner).matches()) {
                    String entityName = resolveDisplayName(inner, entityResolver);
                    if (entityName == null) {
                        entityName = formatEntityFallbackName(inner);
                    }
                    if (entityName != null) {
                        return Span.text(entityName, bold, italic, false, effectiveColor);
                    }
                }
            }
            return null;
        }
        if (SINGLE_ID_PATTERN.matcher(s).matches()) {
            String itemName = resolveDisplayName(s, itemResolver);
            if (itemName != null) {
                return Span.item(s, itemName, bold, italic, false, itemColor);
            }
            String entityName = resolveDisplayName(s, entityResolver);
            if (entityName != null) {
                return Span.text(entityName, bold, italic, false, effectiveColor);
            }
        }
        return null;
    }

    private static void flushWithTokens(
            List<Span> out,
            StringBuilder buf,
            boolean bold,
            boolean italic,
            boolean code,
            int baseColor,
            Function<String, String> itemDisplayNameResolver,
            Function<String, String> entityDisplayNameResolver
    ) {
        if (buf.isEmpty()) return;
        String chunk = buf.toString();
        buf.setLength(0);

        int effectiveColor = baseColor != 0 ? baseColor : (italic ? 0xFFFDE68A : 0);

        if (chunk.indexOf(':') < 0) {
            out.add(Span.text(chunk, bold, italic, code, effectiveColor));
            return;
        }

        Matcher m = TOKEN_PATTERN.matcher(chunk);
        int last = 0;
        boolean foundAny = false;
        while (m.find()) {
            String explicitItemId = m.group(1);
            String explicitEntityId = m.group(2);
            String bareId = m.group(3);

            if (explicitItemId != null) {
                String resolvedItemName = resolveDisplayName(explicitItemId, itemDisplayNameResolver);
                if (resolvedItemName != null) {
                    foundAny = true;
                    if (m.start() > last) {
                        out.add(Span.text(chunk.substring(last, m.start()), bold, italic, code, effectiveColor));
                    }
                    out.add(Span.item(explicitItemId, resolvedItemName, bold, italic, code, effectiveColor != 0 ? effectiveColor : 0xFF93C5FD));
                    last = m.end();
                }
                continue;
            }

            if (explicitEntityId != null) {
                String resolvedEntityName = resolveDisplayName(explicitEntityId, entityDisplayNameResolver);
                if (resolvedEntityName == null) {
                    resolvedEntityName = formatEntityFallbackName(explicitEntityId);
                }
                if (resolvedEntityName != null) {
                    foundAny = true;
                    if (m.start() > last) {
                        out.add(Span.text(chunk.substring(last, m.start()), bold, italic, code, effectiveColor));
                    }
                    out.add(Span.text(resolvedEntityName, bold, italic, code, effectiveColor));
                    last = m.end();
                }
                continue;
            }

            // Bare modid:path — ignore URLs like http:// or https://
            if (m.end() < chunk.length() && chunk.charAt(m.end()) == '/' && m.end() + 1 < chunk.length() && chunk.charAt(m.end() + 1) == '/') {
                continue;
            }
            String resolvedItemName = resolveDisplayName(bareId, itemDisplayNameResolver);
            if (resolvedItemName != null) {
                foundAny = true;
                if (m.start() > last) {
                    out.add(Span.text(chunk.substring(last, m.start()), bold, italic, code, effectiveColor));
                }
                out.add(Span.item(bareId, resolvedItemName, bold, italic, code, effectiveColor != 0 ? effectiveColor : 0xFF93C5FD));
                last = m.end();
                continue;
            }
            String resolvedEntityName = resolveDisplayName(bareId, entityDisplayNameResolver);
            if (resolvedEntityName != null) {
                foundAny = true;
                if (m.start() > last) {
                    out.add(Span.text(chunk.substring(last, m.start()), bold, italic, code, effectiveColor));
                }
                out.add(Span.text(resolvedEntityName, bold, italic, code, effectiveColor));
                last = m.end();
            }
        }
        if (!foundAny) {
            out.add(Span.text(chunk, bold, italic, code, effectiveColor));
        } else if (last < chunk.length()) {
            out.add(Span.text(chunk.substring(last), bold, italic, code, effectiveColor));
        }
    }
}
