package com.avpuser.ai;

import com.avpuser.ai.metrics.AiMetrics;
import com.avpuser.ai.metrics.AiMetricsTags;
import com.avpuser.ai.metrics.NoOpAiMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A default implementation of {@link AIApi} that handles chat completion requests
 * to a given AI provider's API endpoint (e.g., OpenAI, DeepSeek).
 *
 * <p>This client sends HTTP POST requests with model and message data,
 * and parses the response body while handling API errors.
 *
 * <p>Typical usage:
 * <pre>{@code
 * AIApi client = new ChatCompletionApiClient(apiKey, apiUrl, AIProvider.OPENAI);
 * String response = client.execCompletions("Hello!", "You are a helpful assistant.", model);
 * }</pre>
 * <p>
 * This class is reusable and thread-safe.
 */
public class ChatCompletionApiClient implements AIApi {

    private static final Logger logger = LogManager.getLogger(ChatCompletionApiClient.class);
    private static final ObjectMapper mapper = new ObjectMapper();
    public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    public static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .build();
    private final String apiKey;
    private final String apiUrl;
    private final AIProvider aiProvider;
    private final AiMetrics aiMetrics;

    public ChatCompletionApiClient(String apiKey, String apiUrl, AIProvider aiProvider) {
        this(apiKey, apiUrl, aiProvider, NoOpAiMetrics.INSTANCE);
    }

    public ChatCompletionApiClient(String apiKey, String apiUrl, AIProvider aiProvider, AiMetrics aiMetrics) {
        this.apiKey = apiKey;
        this.apiUrl = apiUrl;
        this.aiProvider = aiProvider;
        this.aiMetrics = aiMetrics == null ? NoOpAiMetrics.INSTANCE : aiMetrics;
    }

    @Override
    public String execCompletions(String userPrompt, String systemPrompt, AIModel model) {
        int promptLen = (userPrompt != null ? userPrompt.length() : 0) + (systemPrompt != null ? systemPrompt.length() : 0);
        logger.info("LLM call: provider={}, model={}, promptLength={}", aiProvider.name(), model.getModelName(), promptLen);

        Map<String, Object> requestBody = buildRequestBody(userPrompt, systemPrompt, model);

        String jsonRequestBody;
        try {
            jsonRequestBody = mapper.writeValueAsString(requestBody);
        } catch (Exception e) {
            throw new RuntimeException("Error creating JSON request body", e);
        }

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(apiUrl))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(jsonRequestBody))
                .build();

        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException e) {
            recordAttempt(model, AiMetricsTags.RESULT_ERROR, AiMetricsTags.errorType(e));
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new RuntimeException("HTTP request failed", e);
        }

        try {
            String body = AiApiUtils.handleResponse(response, aiProvider());
            recordAttempt(model, AiMetricsTags.RESULT_SUCCESS, AiMetricsTags.ERROR_TYPE_NONE);
            return body;
        } catch (AiApiException e) {
            recordAttempt(model, AiMetricsTags.RESULT_ERROR, AiMetricsTags.errorType(e.getErrorType()));
            throw e;
        }
    }

    /**
     * Builds the chat-completions JSON body, including model-specific parameters when required.
     */
    public static Map<String, Object> buildRequestBody(String userPrompt, String systemPrompt, AIModel model) {
        List<Map<String, Object>> messages = AiApiUtils.createMessages(userPrompt, systemPrompt);
        Map<String, Object> requestBody = new HashMap<>();
        requestBody.put("model", model.getModelName());
        requestBody.put("messages", messages);
        model.applyRequestParameters(requestBody);
        return requestBody;
    }

    private void recordAttempt(AIModel model, String result, String errorType) {
        aiMetrics.recordAttempt(
                AiMetricsTags.provider(aiProvider),
                AiMetricsTags.model(model),
                AiMetricsTags.ACCOUNT_NONE,
                result,
                errorType);
    }

    @Override
    public AIProvider aiProvider() {
        return aiProvider;
    }
}
