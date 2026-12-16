package com.justenoughagents.llm;

import net.minecraft.client.resources.I18n;

import java.util.Locale;

/**
 * Classifies raw LLM API / network / SSL errors into localized, user-friendly explanations (1.7.10, Java 8).
 */
public final class LlmErrorTranslator {
    public enum ErrorCategory {
        NOT_PLUGGED("jea.error.not_plugged",
                "Model not plugged in — check your API key in Settings (Gear icon) or use MCP bridge."),
        SSL_TLS("jea.err.ssl_tls",
                "SSL/TLS handshake failed (%s). Tip: Update your 1.7.10 Java 8 runtime (e.g. Temurin 8u400+) or place missing Root CA .pem files in <instance>/jea_local/certs/."),
        AUTH("jea.err.auth",
                "API key rejected (%s). Tip: Re-check your API key in Settings (Gear icon) for typos or expiration, or switch to MCP bridge."),
        REGION_BLOCKED("jea.err.region_blocked",
                "Your location/region is not supported by %s. Tip: Use a VPN/proxy in a supported region, switch to another provider (e.g. DeepSeek, Kimi, Ollama), or use MCP bridge."),
        QUOTA("jea.err.quota",
                "Out of credits / quota exceeded (%s). Tip: Top up your account balance, switch to another provider/model, or use local Ollama / MCP bridge."),
        RATE_LIMIT("jea.err.rate_limit",
                "Model is too busy / rate-limited (%s). Tip: Wait 15-30 seconds and retry, or switch to a faster/lighter model in the top bar."),
        TOKEN_LIMIT("jea.err.token_limit",
                "Not enough tokens / conversation too long (%s). Tip: Click '+ New Chat' on the left sidebar to clear history, or raise maxTokens in config."),
        OVERLOADED("jea.err.overloaded",
                "AI server is temporarily overloaded (%s). Tip: Wait a moment and retry, or switch to another provider in Settings."),
        MODEL_NOT_FOUND("jea.err.model_not_found",
                "Selected model was not found (%s). Tip: Pick an available model from the top model dropdown or Settings."),
        TIMEOUT("jea.err.timeout",
                "Request timed out (%s). Tip: Try a shorter question or increase requestTimeoutSeconds in config."),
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

        public String langKey() { return langKey; }
        public String englishFallback() { return englishFallback; }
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

        if (lower.contains("sslhandshakeexception") || lower.contains("pkix path building failed")
                || lower.contains("suncertpathbuilderexception") || lower.contains("handshake_failure")
                || lower.contains("protocol_version") || lower.contains("unable to find valid certification path")) {
            return ErrorCategory.SSL_TLS;
        }
        if (lower.contains("context_length") || lower.contains("context length")
                || lower.contains("maximum context") || lower.contains("too many tokens")
                || lower.contains("token limit") || lower.contains("max_tokens")
                || lower.contains("prompt is too long")) {
            return ErrorCategory.TOKEN_LIMIT;
        }
        if (lower.contains("402") || lower.contains("insufficient_quota") || lower.contains("insufficient balance")
                || lower.contains("credit balance") || lower.contains("billing") || lower.contains("quota exceeded")
                || lower.contains("out of credits")) {
            return ErrorCategory.QUOTA;
        }
        if (lower.contains("429") || lower.contains("rate_limit") || lower.contains("rate limit")
                || lower.contains("too many requests") || lower.contains("resource_exhausted") || lower.contains("too busy")) {
            return ErrorCategory.RATE_LIMIT;
        }
        if (lower.contains("location is not supported") || lower.contains("unsupported_country")
                || lower.contains("region is not supported") || lower.contains("country, region, or territory not supported")
                || lower.contains("not available in your country") || lower.contains("not available in your region")
                || lower.contains("geo-restricted") || lower.contains("geo restricted")) {
            return ErrorCategory.REGION_BLOCKED;
        }
        if (lower.contains("401") || lower.contains("403") || lower.contains("invalid_api_key")
                || lower.contains("api_key_invalid") || lower.contains("incorrect api key")
                || lower.contains("unauthorized") || lower.contains("authentication") || lower.contains("invalid x-api-key")) {
            return ErrorCategory.AUTH;
        }
        if (lower.contains("model_not_found") || lower.contains("model not found")
                || (lower.contains("404") && lower.contains("model")) || lower.contains("does not exist")) {
            return ErrorCategory.MODEL_NOT_FOUND;
        }
        if (lower.contains("500") || lower.contains("502") || lower.contains("503") || lower.contains("504")
                || lower.contains("529") || lower.contains("overloaded") || lower.contains("service unavailable")) {
            return ErrorCategory.OVERLOADED;
        }
        if (lower.contains("timeout") || lower.contains("timed out") || lower.contains("sockettimeoutexception")) {
            return ErrorCategory.TIMEOUT;
        }
        if (lower.contains("connectexception") || lower.contains("connection refused")
                || lower.contains("unknownhostexception") || lower.contains("no route to host") || lower.contains("connection reset")) {
            return ErrorCategory.CONNECTION;
        }
        return ErrorCategory.GENERIC;
    }

    public static String translate(String providerName, Throwable error) {
        return translate(providerName, error != null ? error.getMessage() : null, error);
    }

    public static String translate(String providerName, String rawMessage, Throwable cause) {
        String provider = (providerName == null || providerName.trim().isEmpty()) ? "AI" : providerName.trim();
        ErrorCategory cat = classify(rawMessage, cause);
        if (cat == ErrorCategory.NOT_PLUGGED) {
            return translateKey(cat);
        }
        if (cat == ErrorCategory.GENERIC) {
            String detail = (rawMessage != null && !rawMessage.trim().isEmpty() && !"null".equalsIgnoreCase(rawMessage.trim()))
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
            String formatted = I18n.format(cat.langKey(), args);
            if (formatted != null && !formatted.equals(cat.langKey())) {
                return formatted;
            }
        } catch (Throwable ignored) {
        }
        return args.length == 0 ? cat.englishFallback() : String.format(Locale.ROOT, cat.englishFallback(), args);
    }
}
