package com.justenoughagents.llm;

import org.junit.jupiter.api.Test;

import java.net.ConnectException;

import static org.junit.jupiter.api.Assertions.*;

class LlmErrorTranslatorTest {

    @Test
    void classifiesCommonLlmErrorsAndProvidesActionableTips() {
        assertEquals(LlmErrorTranslator.ErrorCategory.NOT_PLUGGED,
                LlmErrorTranslator.classify(null, null));
        assertEquals(LlmErrorTranslator.ErrorCategory.NOT_PLUGGED,
                LlmErrorTranslator.classify("null", null));

        assertEquals(LlmErrorTranslator.ErrorCategory.TOKEN_LIMIT,
                LlmErrorTranslator.classify("HTTP 400: maximum context length exceeded (too many tokens)", null));

        assertEquals(LlmErrorTranslator.ErrorCategory.QUOTA,
                LlmErrorTranslator.classify("HTTP 402: insufficient_quota — credit balance is too low", null));

        assertEquals(LlmErrorTranslator.ErrorCategory.RATE_LIMIT,
                LlmErrorTranslator.classify("HTTP 429: rate_limit_exceeded, too many requests", null));

        assertEquals(LlmErrorTranslator.ErrorCategory.AUTH,
                LlmErrorTranslator.classify("HTTP 401: invalid_api_key", null));

        assertEquals(LlmErrorTranslator.ErrorCategory.REGION_BLOCKED,
                LlmErrorTranslator.classify("HTTP 400 FAILED_PRECONDITION: User location is not supported for the API use.", null));

        assertEquals(LlmErrorTranslator.ErrorCategory.REGION_BLOCKED,
                LlmErrorTranslator.classify("HTTP 403: unsupported_country_region_territory", null));

        assertEquals(LlmErrorTranslator.ErrorCategory.OVERLOADED,
                LlmErrorTranslator.classify("HTTP 503: Service Unavailable (overloaded)", null));

        assertEquals(LlmErrorTranslator.ErrorCategory.CONNECTION,
                LlmErrorTranslator.classify(null, new ConnectException("Connection refused")));

        String rateMsg = LlmErrorTranslator.translate("Gemini", "HTTP 429 too many requests", null);
        assertTrue(rateMsg.contains("Gemini"));
        assertTrue(rateMsg.toLowerCase().contains("wait") || rateMsg.toLowerCase().contains("rate"));

        String tokenMsg = LlmErrorTranslator.translate("OpenAI", "context_length_exceeded", null);
        assertTrue(tokenMsg.contains("New Chat"));
    }
}
