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
 * Pure-Java Markdown, Emoji, Inline Item ID, and Mob/Entity Name parser for JEA chat and Sight HUD.
 * Parses # headings, - / * bullets, > quotes, fenced code blocks, **bold**, *italic/highlight*,
 * `inline code`, [item:modid:name], [mob:modid:name], [entity:modid:name], valid bare modid:name references,
 * and normalizes Unicode emojis into Minecraft-font-safe symbols/badges without tofu boxes.
 */
public final class MarkdownParser {
    private MarkdownParser() {
    }

    public enum LineKind {
        NORMAL,
        HEADING,
        BULLET,
        QUOTE,
        CODE_BLOCK
    }

    public enum TokenKind {
        TEXT,
        BOLD,
        ITALIC,
        CODE,
        ITEM_ICON
    }

    public record Token(TokenKind kind, String text, String itemId) {
        public static Token text(String s) {
            return new Token(TokenKind.TEXT, s, null);
        }

        public static Token bold(String s) {
            return new Token(TokenKind.BOLD, s, null);
        }

        public static Token italic(String s) {
            return new Token(TokenKind.ITALIC, s, null);
        }

        public static Token code(String s) {
            return new Token(TokenKind.CODE, s, null);
        }

        public static Token itemIcon(String itemId, String displayLabel) {
            return new Token(TokenKind.ITEM_ICON, displayLabel, itemId);
        }
    }

    public record ParsedLine(LineKind kind, int headingLevel, int indentSpaces, List<Token> tokens) {
    }

    private static final Pattern HEADING_PATTERN = Pattern.compile("^\\s*(#{1,6})\\s+(.*)$");
    private static final Pattern BULLET_PATTERN = Pattern.compile("^(\\s*)[-*•]\\s+(.*)$");
    private static final Pattern QUOTE_PATTERN = Pattern.compile("^\\s*>\\s?(.*)$");

    // Matches [item:modid:item_name] or [mob:modid:name] / [entity:modid:name] or `code` or **bold** or *italic* or bare modid:name
    private static final Pattern INLINE_PATTERN = Pattern.compile(
            "\\[item:([a-z0-9_.-]+:[a-z0-9_./-]+)\\]"
                    + "|\\[(?:mob|entity):([a-z0-9_.-]+:[a-z0-9_./-]+)\\]"
                    + "|`([^`]+)`"
                    + "|\\*\\*([^*]+)\\*\\*"
                    + "|\\*([^*\\s](?:[^*]*[^*\\s])?)\\*"
                    + "|(?<![a-zA-Z0-9_/:.-])([a-z][a-z0-9_.-]{1,31}:[a-z0-9_/-](?:[a-z0-9_./-]{0,62}[a-z0-9_/-])?)(?![a-zA-Z0-9_/:-])"
    );

    private static final Pattern BARE_ITEM_ID_PATTERN = Pattern.compile("^[a-z][a-z0-9_.-]{1,31}:[a-z0-9_/-](?:[a-z0-9_./-]{0,62}[a-z0-9_/-])?$");
    private static final Pattern EXPLICIT_ITEM_ID_PATTERN = Pattern.compile("^\\[item:([a-z0-9_.-]+:[a-z0-9_./-]+)\\]$");
    private static final Pattern EXPLICIT_ENTITY_ID_PATTERN = Pattern.compile("^\\[(?:mob|entity):([a-z0-9_.-]+:[a-z0-9_./-]+)\\]$");

    private static final Map<String, String> EMOJI_MAP = new LinkedHashMap<>();

    static {
        // Common UI/gameplay emojis -> crisp MC-font-supported Unicode glyphs or compact badges
        EMOJI_MAP.put("✅", "✔");
        EMOJI_MAP.put("✔", "✔");
        EMOJI_MAP.put("☑", "✔");
        EMOJI_MAP.put("❌", "✘");
        EMOJI_MAP.put("✖", "✘");
        EMOJI_MAP.put("❎", "✘");
        EMOJI_MAP.put("⚠", "▲");
        EMOJI_MAP.put("⚡", "⚡");
        EMOJI_MAP.put("⭐", "★");
        EMOJI_MAP.put("🌟", "★");
        EMOJI_MAP.put("✨", "✦");
        EMOJI_MAP.put("💎", "♦");
        EMOJI_MAP.put("❤", "♥");
        EMOJI_MAP.put("♥", "♥");
        EMOJI_MAP.put("🔥", "[Fire]");
        EMOJI_MAP.put("💡", "[Tip]");
        EMOJI_MAP.put("📦", "[Box]");
        EMOJI_MAP.put("⛏", "[Mine]");
        EMOJI_MAP.put("🗡", "[Sword]");
        EMOJI_MAP.put("⚔", "[Combat]");
        EMOJI_MAP.put("🛡", "[Shield]");
        EMOJI_MAP.put("🚀", "[Go]");
        EMOJI_MAP.put("🎯", "[Goal]");
        EMOJI_MAP.put("📋", "[List]");
        EMOJI_MAP.put("🔍", "[Find]");
        EMOJI_MAP.put("🔎", "[Find]");
        EMOJI_MAP.put("⚙", "[Gear]");
        EMOJI_MAP.put("🔧", "[Tool]");
        EMOJI_MAP.put("🔨", "[Craft]");
        EMOJI_MAP.put("🧠", "[Think]");
        EMOJI_MAP.put("💬", "[Chat]");
        EMOJI_MAP.put("👍", "[+1]");
        EMOJI_MAP.put("👎", "[-1]");
        EMOJI_MAP.put("➡", "→");
        EMOJI_MAP.put("⬅", "←");
        EMOJI_MAP.put("⬆", "↑");
        EMOJI_MAP.put("⬇", "↓");
        EMOJI_MAP.put("🧪", "[Brew]");
        EMOJI_MAP.put("🌲", "[Tree]");
        EMOJI_MAP.put("🏠", "[Home]");
        EMOJI_MAP.put("💀", "[Skull]");
        EMOJI_MAP.put("🎉", "★");
        EMOJI_MAP.put("ℹ", "[i]");
        EMOJI_MAP.put("📌", "◆");
        EMOJI_MAP.put("📍", "◆");
        EMOJI_MAP.put("🔹", "◆");
        EMOJI_MAP.put("🔸", "◆");
        EMOJI_MAP.put("▪", "•");
        EMOJI_MAP.put("▫", "•");
    }

    /**
     * Normalizes emojis and strips variation selectors / ZWJ so Minecraft's bitmap font
     * displays clean symbols or compact badges instead of tofu boxes.
     */
    public static String normalizeEmojis(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        // Strip variation selectors (FE0E/FE0F) and zero-width joiners first
        String s = input.replace("\uFE0F", "").replace("\uFE0E", "").replace("\u200D", "");
        for (Map.Entry<String, String> entry : EMOJI_MAP.entrySet()) {
            if (s.contains(entry.getKey())) {
                s = s.replace(entry.getKey(), entry.getValue());
            }
        }
        // Fallback for any remaining non-BMP emoji (surrogate pairs, U+1F000+) -> clean bullet/star
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int charCount = Character.charCount(cp);
            if (cp >= 0x1F000) {
                out.append("★");
            } else {
                out.append(s, i, i + charCount);
            }
            i += charCount;
        }
        return out.toString();
    }

    /**
     * Parses a multi-line Markdown string into structured lines and inline tokens.
     *
     * @param rawText    raw Markdown text
     * @param itemExists predicate checking whether a candidate `modid:item_name` exists in the game registry
     */
    public static List<ParsedLine> parse(String rawText, Predicate<String> itemExists) {
        Function<String, String> resolver = itemExists != null
                ? id -> itemExists.test(id) ? id : null
                : id -> null;
        return parse(rawText, resolver);
    }

    /**
     * Parses a multi-line Markdown string into structured lines and inline tokens,
     * replacing valid item mentions with their localized display name (hiding the raw tag).
     *
     * @param rawText                 raw Markdown text
     * @param itemDisplayNameResolver returns localized display name for a valid `modid:item_name`, or null if not a real item
     */
    public static List<ParsedLine> parse(String rawText, Function<String, String> itemDisplayNameResolver) {
        return parse(rawText, itemDisplayNameResolver, null);
    }

    /**
     * Parses a multi-line Markdown string into structured lines and inline tokens,
     * replacing valid item mentions with inline item icons + display names, and replacing
     * mob/entity mentions with ONLY their clean localized display name (hiding raw tags/IDs).
     *
     * @param rawText                   raw Markdown text
     * @param itemDisplayNameResolver   returns localized display name for a valid `modid:item_name`, or null if not a real item
     * @param entityDisplayNameResolver returns localized display name for a valid `modid:entity_name`, or null if not a real entity
     */
    public static List<ParsedLine> parse(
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
        boolean inCodeBlock = false;

        String[] lines = rawText.split("\\r?\\n", -1);
        for (String rawLine : lines) {
            String trimmed = rawLine.trim();
            if (trimmed.startsWith("```")) {
                inCodeBlock = !inCodeBlock;
                continue;
            }
            if (inCodeBlock) {
                String cleanCode = normalizeEmojis(rawLine);
                result.add(new ParsedLine(LineKind.CODE_BLOCK, 0, 2,
                        cleanCode.isEmpty() ? List.of() : List.of(Token.code(cleanCode))));
                continue;
            }

            if (trimmed.isEmpty()) {
                result.add(new ParsedLine(LineKind.NORMAL, 0, 0, List.of()));
                continue;
            }

            Matcher hm = HEADING_PATTERN.matcher(rawLine);
            if (hm.matches()) {
                int level = hm.group(1).length();
                String body = normalizeEmojis(hm.group(2).trim());
                result.add(new ParsedLine(LineKind.HEADING, level, 0, parseInline(body, itemResolver, entityResolver)));
                continue;
            }

            Matcher bm = BULLET_PATTERN.matcher(rawLine);
            if (bm.matches()) {
                int indent = Math.min(8, bm.group(1).length());
                String body = normalizeEmojis(bm.group(2));
                List<Token> tokens = new ArrayList<>();
                tokens.add(Token.text("• "));
                tokens.addAll(parseInline(body, itemResolver, entityResolver));
                result.add(new ParsedLine(LineKind.BULLET, 0, indent + 2, tokens));
                continue;
            }

            Matcher qm = QUOTE_PATTERN.matcher(rawLine);
            if (qm.matches()) {
                String body = normalizeEmojis(qm.group(1));
                result.add(new ParsedLine(LineKind.QUOTE, 0, 4, parseInline(body, itemResolver, entityResolver)));
                continue;
            }

            String clean = normalizeEmojis(rawLine);
            result.add(new ParsedLine(LineKind.NORMAL, 0, 0, parseInline(clean, itemResolver, entityResolver)));
        }
        return result;
    }

    public static List<Token> parseInline(String line, Predicate<String> itemExists) {
        Function<String, String> resolver = itemExists != null
                ? id -> itemExists.test(id) ? id : null
                : id -> null;
        return parseInline(line, resolver, null);
    }

    public static List<Token> parseInline(String line, Function<String, String> itemDisplayNameResolver) {
        return parseInline(line, itemDisplayNameResolver, null);
    }

    public static List<Token> parseInline(
            String line,
            Function<String, String> itemDisplayNameResolver,
            Function<String, String> entityDisplayNameResolver
    ) {
        List<Token> tokens = new ArrayList<>();
        if (line == null || line.isEmpty()) {
            return tokens;
        }
        Function<String, String> itemResolver = itemDisplayNameResolver != null ? itemDisplayNameResolver : id -> null;
        Function<String, String> entityResolver = entityDisplayNameResolver != null ? entityDisplayNameResolver : id -> null;
        Matcher m = INLINE_PATTERN.matcher(line);
        int cursor = 0;

        while (m.find()) {
            if (m.start() > cursor) {
                tokens.add(Token.text(line.substring(cursor, m.start())));
            }

            String explicitItem = m.group(1);
            String explicitEntity = m.group(2);
            String codeSpan = m.group(3);
            String boldSpan = m.group(4);
            String italicSpan = m.group(5);
            String bareId = m.group(6);

            if (explicitItem != null) {
                String displayName = itemResolver.apply(explicitItem);
                if (displayName != null && !displayName.isBlank()) {
                    tokens.add(Token.itemIcon(explicitItem, displayName));
                } else {
                    tokens.add(Token.text(m.group(0)));
                }
            } else if (explicitEntity != null) {
                tokens.add(Token.text(resolveExplicitEntityName(explicitEntity, entityResolver)));
            } else if (codeSpan != null) {
                String trimmed = codeSpan.trim();
                String explicitMobId = extractExplicitEntityId(trimmed);
                if (explicitMobId != null) {
                    tokens.add(Token.text(resolveExplicitEntityName(explicitMobId, entityResolver)));
                } else {
                    String explicitItemInCode = extractExplicitItemId(trimmed);
                    if (explicitItemInCode != null) {
                        String displayName = itemResolver.apply(explicitItemInCode);
                        if (displayName != null && !displayName.isBlank()) {
                            tokens.add(Token.itemIcon(explicitItemInCode, displayName));
                        } else {
                            tokens.add(Token.code(codeSpan));
                        }
                    } else if (BARE_ITEM_ID_PATTERN.matcher(trimmed).matches() && !isUrlScheme(trimmed)) {
                        String displayName = itemResolver.apply(trimmed);
                        if (displayName != null && !displayName.isBlank()) {
                            tokens.add(Token.itemIcon(trimmed, displayName));
                        } else {
                            String entityName = entityResolver.apply(trimmed);
                            if (entityName != null && !entityName.isBlank()) {
                                tokens.add(Token.text(entityName));
                            } else {
                                tokens.add(Token.code(codeSpan));
                            }
                        }
                    } else {
                        tokens.add(Token.code(codeSpan));
                    }
                }
            } else if (boldSpan != null) {
                String trimmed = boldSpan.trim();
                String explicitMobId = extractExplicitEntityId(trimmed);
                if (explicitMobId != null) {
                    tokens.add(Token.bold(resolveExplicitEntityName(explicitMobId, entityResolver)));
                } else {
                    String explicitItemInBold = extractExplicitItemId(trimmed);
                    if (explicitItemInBold != null) {
                        String displayName = itemResolver.apply(explicitItemInBold);
                        if (displayName != null && !displayName.isBlank()) {
                            tokens.add(Token.itemIcon(explicitItemInBold, displayName));
                        } else {
                            tokens.add(Token.bold(boldSpan));
                        }
                    } else if (BARE_ITEM_ID_PATTERN.matcher(trimmed).matches() && !isUrlScheme(trimmed)) {
                        String displayName = itemResolver.apply(trimmed);
                        if (displayName != null && !displayName.isBlank()) {
                            tokens.add(Token.itemIcon(trimmed, displayName));
                        } else {
                            String entityName = entityResolver.apply(trimmed);
                            if (entityName != null && !entityName.isBlank()) {
                                tokens.add(Token.bold(entityName));
                            } else {
                                tokens.add(Token.bold(boldSpan));
                            }
                        }
                    } else {
                        tokens.add(Token.bold(boldSpan));
                    }
                }
            } else if (italicSpan != null) {
                tokens.add(Token.italic(italicSpan));
            } else if (bareId != null) {
                String displayName = !isUrlScheme(bareId) ? itemResolver.apply(bareId) : null;
                if (displayName != null && !displayName.isBlank()) {
                    tokens.add(Token.itemIcon(bareId, displayName));
                } else {
                    String entityName = !isUrlScheme(bareId) ? entityResolver.apply(bareId) : null;
                    if (entityName != null && !entityName.isBlank()) {
                        tokens.add(Token.text(entityName));
                    } else {
                        tokens.add(Token.text(bareId));
                    }
                }
            }
            cursor = m.end();
        }

        if (cursor < line.length()) {
            tokens.add(Token.text(line.substring(cursor)));
        }
        return tokens;
    }

    private static String resolveExplicitEntityName(String entityId, Function<String, String> entityResolver) {
        String resolved = entityResolver.apply(entityId);
        if (resolved != null && !resolved.isBlank()) {
            return resolved;
        }
        return formatEntityIdFallback(entityId);
    }

    static String formatEntityIdFallback(String entityId) {
        if (entityId == null || entityId.isBlank()) {
            return "";
        }
        int colon = entityId.indexOf(':');
        String path = colon >= 0 ? entityId.substring(colon + 1) : entityId;
        String[] parts = path.split("[_\\-/]+");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) {
                sb.append(part.substring(1).toLowerCase(Locale.ROOT));
            }
        }
        return sb.isEmpty() ? entityId : sb.toString();
    }

    private static String extractExplicitItemId(String trimmed) {
        if (trimmed == null || trimmed.isEmpty()) {
            return null;
        }
        Matcher explicit = EXPLICIT_ITEM_ID_PATTERN.matcher(trimmed);
        return explicit.matches() ? explicit.group(1) : null;
    }

    private static String extractExplicitEntityId(String trimmed) {
        if (trimmed == null || trimmed.isEmpty()) {
            return null;
        }
        Matcher explicit = EXPLICIT_ENTITY_ID_PATTERN.matcher(trimmed);
        return explicit.matches() ? explicit.group(1) : null;
    }

    private static boolean isUrlScheme(String candidate) {
        return candidate.startsWith("http:") || candidate.startsWith("https:")
                || candidate.startsWith("file:") || candidate.startsWith("mailto:");
    }
}
