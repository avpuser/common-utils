package ai;

import com.avpuser.ai.AIModel;
import com.avpuser.ai.ChatCompletionApiClient;
import com.avpuser.test.MockTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MockTest
public class ChatCompletionRequestBodyTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void gpt6Luna_includesReasoningEffortNone() throws Exception {
        Map<String, Object> body = ChatCompletionApiClient.buildRequestBody("user", "system", AIModel.GPT_6_LUNA);
        JsonNode json = MAPPER.valueToTree(body);

        assertEquals("gpt-6-luna", json.path("model").asText());
        assertEquals("none", json.path("reasoning_effort").asText());
        assertTrue(json.path("thinking").isMissingNode());
        assertEquals(2, json.path("messages").size());
    }

    @Test
    void deepseekFlash_includesThinkingDisabled() throws Exception {
        Map<String, Object> body = ChatCompletionApiClient.buildRequestBody("user", "system", AIModel.DEEPSEEK_FLASH);
        JsonNode json = MAPPER.valueToTree(body);

        assertEquals("deepseek-flash", json.path("model").asText());
        assertEquals("disabled", json.path("thinking").path("type").asText());
        assertTrue(json.path("reasoning_effort").isMissingNode());
    }

    @Test
    void legacyModels_doNotGetExtraParameters() {
        Map<String, Object> mini = ChatCompletionApiClient.buildRequestBody("u", "s", AIModel.GPT_4O_MINI);
        assertFalse(mini.containsKey("reasoning_effort"));
        assertFalse(mini.containsKey("thinking"));

        Map<String, Object> chat = ChatCompletionApiClient.buildRequestBody("u", "s", AIModel.DEEPSEEK_CHAT);
        assertFalse(chat.containsKey("thinking"));
        assertFalse(chat.containsKey("reasoning_effort"));
    }
}
