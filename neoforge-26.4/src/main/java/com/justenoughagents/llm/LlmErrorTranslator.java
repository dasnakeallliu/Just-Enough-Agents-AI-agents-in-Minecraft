package com.justenoughagents.llm;

import net.minecraft.network.chat.Component;

import java.util.Locale;

/**
 * Classifies raw LLM API / network exceptions into localized, user-friendly messages
 * with concrete troubleshooting reminders (e.g. out of tokens, rate limited, out of credits,
 * invalid API key, server overloaded, connection refused, or model not plugged in).
 */
public final class LlmErrorTranslator {
    public enum ErrorCategory {
        NOT_PLUGGED("jea.error.not_plugged",
                "Model not plugged in — check your API key in Settings (Gear icon) or use MCP bridge."),
        AUTH("jea.err.auth",
                "API key rejected (%s). Tip: Re-check your API key in Settings (Gear icon) for typos or expiration, or switch to MCP bridge."),
        REGION_BLOCKED("jea.err.region_blocked",
                "Your location/region is not supported by %s. Tip: Use a VPN/proxy in a supported region, switch to another provider (e.g. DeepSeek, Kimi, Ollama), or use MCP bridge."),
        QUOTA("jea.err.quota",
                "Out of credits / quota exceeded (%s). Tip: Top up your account balance, switch to another provider/model, or use local Ollama / MCP bridge."),
        RATE_LIMIT("jea.err.rate_limit",
                "Model is too busy / rate-limited (%s). Tip: Wait 15-30 seconds and retry, or switch to a lighter/faster model in the top bar."),
        TOKEN_LIMIT("jea.err.token_limit",
                "Not enough tokens / conversation too long (%s). Tip: Click '+ New Chat' on the left sidebar to clear history, or raise maxTokens in config."),
        OVERLOADED("jea.err.overloaded",
                "AI server is temporarily overloaded (%s). Tip: Wait a moment and retry, or switch to another provider in Settings."),
        MODEL_NOT_FOUND("jea.err.model_not_found",
                "Selected model was not found (%s). Tip: Pick an available model from the top model dropdown or Settings."),
        TIMEOUT("jea.err.timeout",
                "Request timed out (%s). Tip: Try a shorter question or increase requestTimeoutSeconds in config/justenoughagents-client.toml."),
        CONNECTION("jea.err.connection",
                "Cannot reach AI server (%s). Tip: Check your internet connection — or if using Ollama / MCP, verify the local server is running."),
        GENERIC("jea.err.generic",
                "AI error (%s): %s");

        private final String langKey;
        private final String englishFallback;

        ErrorCategory(String langKey, String englishFallback) {
            this.langKey = langKey;
            this.englishFallback = englishFallback;
        }

        public String langKey() {
            return langKey;
        }

        public String englishFallback() {
            return englishFallback;
        }
    }

    private LlmErrorTranslator() {
    }

    public static String notPluggedMessage() {
        return translateKey(ErrorCategory.NOT_PLUGGED);
    }

    public static ErrorCategory classify(String rawMessage, Throwable cause) {
        StringBuilder combined = new StringBuilder();
        if (rawMessage != null) combined.append(rawMessage).append(' ');
        if (cause != null) {
            combined.append(cause.getClass().getSimpleName()).append(' ');
            if (cause.getMessage() != null) combined.append(cause.getMessage()).append(' ');
            if (cause.getCause() != null) {
                combined.append(cause.getCause().getClass().getSimpleName()).append(' ');
                if (cause.getCause().getMessage() != null) combined.append(cause.getCause().getMessage());
            }
        }
        String text = combined.toString().trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) {
            return ErrorCategory.NOT_PLUGGED;
        }
        String lower = text.toLowerCase(Locale.ROOT);

        // 1. Token / context length limits
        if (lower.contains("context_length") || lower.contains("context length")
                || lower.contains("maximum context") || lower.contains("too many tokens")
                || lower.contains("token limit") || lower.contains("max_tokens")
                || lower.contains("prompt is too long") || lower.contains("exceeds the maximum number of tokens")) {
            return ErrorCategory.TOKEN_LIMIT;
        }

        // 2. Out of credits / billing / insufficient quota
        if (lower.contains("402") || lower.contains("insufficient_quota") || lower.contains("insufficient balance")
                || lower.contains("credit balance") || lower.contains("billing") || lower.contains("quota exceeded")
                || lower.contains("exceeded your current quota") || lower.contains("out of credits")) {
            return ErrorCategory.QUOTA;
        }

        // 3. Rate limit / too busy (429)
        if (lower.contains("429") || lower.contains("rate_limit") || lower.contains("rate limit")
                || lower.contains("too many requests") || lower.contains("resource_exhausted")
                || lower.contains("too busy")) {
            return ErrorCategory.RATE_LIMIT;
        }

        // 3.5. User location / region / country not supported (e.g. Gemini "User location is not supported for the API use", OpenAI "unsupported_country_region_territory")
        if (lower.contains("location is not supported") || lower.contains("unsupported_country")
                || lower.contains("region is not supported") || lower.contains("country, region, or territory not supported")
                || lower.contains("not available in your country") || lower.contains("not available in your region")
                || lower.contains("geo-restricted") || lower.contains("geo restricted")) {
            return ErrorCategory.REGION_BLOCKED;
        }

        // 4. Auth / invalid API key (401 / 403)
        if (lower.contains("401") || lower.contains("403") || lower.contains("invalid_api_key")
                || lower.contains("api_key_invalid") || lower.contains("incorrect api key")
                || lower.contains("unauthorized") || lower.contains("authentication")
                || lower.contains("invalid x-api-key") || lower.contains("permission_denied")) {
            return ErrorCategory.AUTH;
        }

        // 5. Model not found (404)
        if (lower.contains("model_not_found") || lower.contains("model not found")
                || (lower.contains("404") && lower.contains("model"))
                || lower.contains("does not exist")) {
            return ErrorCategory.MODEL_NOT_FOUND;
        }

        // 6. Server overloaded / 5xx
        if (lower.contains("500") || lower.contains("502") || lower.contains("503") || lower.contains("504")
                || lower.contains("529") || lower.contains("overloaded") || lower.contains("service unavailable")
                || lower.contains("bad gateway") || lower.contains("internal server error")) {
            return ErrorCategory.OVERLOADED;
        }

        // 7. Timeouts
        if (lower.contains("timeout") || lower.contains("timed out") || lower.contains("httptimeoutexception")) {
            return ErrorCategory.TIMEOUT;
        }

        // 8. Connection / DNS / localhost down
        if (lower.contains("connectexception") || lower.contains("connection refused")
                || lower.contains("unknownhostexception") || lower.contains("unresolvedaddress")
                || lower.contains("no route to host") || lower.contains("connection reset")) {
            return ErrorCategory.CONNECTION;
        }

        return ErrorCategory.GENERIC;
    }

    public static String translate(String providerName, Throwable error) {
        String raw = error != null ? error.getMessage() : null;
        return translate(providerName, raw, error);
    }

    public static String translate(String providerName, String rawMessage, Throwable cause) {
        String provider = (providerName == null || providerName.isBlank()) ? "AI" : providerName.trim();
        ErrorCategory cat = classify(rawMessage, cause);
        if (cat == ErrorCategory.NOT_PLUGGED) {
            return translateKey(cat);
        }
        if (cat == ErrorCategory.GENERIC) {
            String detail = (rawMessage != null && !rawMessage.isBlank() && !"null".equalsIgnoreCase(rawMessage.trim()))
                    ? rawMessage.trim()
                    : (cause != null ? cause.getClass().getSimpleName() : "Unknown error");
            if (detail.length() > 180) {
                detail = detail.substring(0, 180) + "...";
            }
            return translateKey(cat, provider, detail);
        }
        return translateKey(cat, provider);
    }

    private static String translateKey(ErrorCategory cat, Object... args) {
        try {
            String translated = Component.translatable(cat.langKey(), args).getString();
            if (translated != null && !translated.isBlank() && !translated.equals(cat.langKey())) {
                return translated;
            }
        } catch (Throwable ignored) {
        }
        return args.length == 0 ? cat.englishFallback() : String.format(Locale.ROOT, cat.englishFallback(), args);
    }
}
