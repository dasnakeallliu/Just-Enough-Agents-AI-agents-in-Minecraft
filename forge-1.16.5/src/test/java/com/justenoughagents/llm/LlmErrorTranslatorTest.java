package com.justenoughagents.llm;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class LlmErrorTranslatorTest {
    @Test
    public void testClassifyCommonErrors() {
        assertEquals(LlmErrorTranslator.ErrorCategory.REGION_BLOCKED,
                LlmErrorTranslator.classify("HTTP 400: User location is not supported for the API use.", null));
        assertEquals(LlmErrorTranslator.ErrorCategory.AUTH,
                LlmErrorTranslator.classify("HTTP 401: Invalid API key", null));
        assertEquals(LlmErrorTranslator.ErrorCategory.QUOTA,
                LlmErrorTranslator.classify("HTTP 402: insufficient_quota exceeded", null));
        assertEquals(LlmErrorTranslator.ErrorCategory.RATE_LIMIT,
                LlmErrorTranslator.classify("HTTP 429: Too Many Requests", null));
        assertEquals(LlmErrorTranslator.ErrorCategory.TOKEN_LIMIT,
                LlmErrorTranslator.classify("HTTP 400: maximum context length exceeded", null));
        assertEquals(LlmErrorTranslator.ErrorCategory.NOT_PLUGGED,
                LlmErrorTranslator.classify("null", null));
    }
}
