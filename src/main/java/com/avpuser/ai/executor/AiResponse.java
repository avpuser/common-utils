package com.avpuser.ai.executor;

import com.avpuser.ai.AIModel;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

@Getter
@Data
@ToString
@EqualsAndHashCode
@AllArgsConstructor
public class AiResponse {

    private final String response;

    private final AIModel model;

    private final Integer inputTokens;   // prompt_tokens

    private final Integer outputTokens;  // completion_tokens

    private final Integer reasoningTokens;    // hidden output / thoughts

    private final Integer totalTokens;   // total_tokens

    private final String providerModelName;   // model name from provider response

    private final String providerRequestId;   // ID запроса у провайдера

    /**
     * Optional page count for page-billed OCR providers (e.g. DeepSeek OCR).
     * Null for token-billed LLM responses and providers that do not report pages.
     */
    private final Integer pageCount;

    // Convenience constructor for backward compatibility
    public AiResponse(String response, AIModel model) {
        this(response, model, null, null, null, null, null, null, null);
    }

    /**
     * Backward-compatible constructor without {@code pageCount}.
     */
    public AiResponse(String response, AIModel model, Integer inputTokens, Integer outputTokens,
                      Integer reasoningTokens, Integer totalTokens, String providerModelName,
                      String providerRequestId) {
        this(response, model, inputTokens, outputTokens, reasoningTokens, totalTokens,
                providerModelName, providerRequestId, null);
    }
}
