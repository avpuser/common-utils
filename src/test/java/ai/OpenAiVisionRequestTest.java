package ai;

import com.avpuser.ai.AIModel;
import com.avpuser.ai.openai.OpenAIApi;
import com.avpuser.test.MockTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MockTest
public class OpenAiVisionRequestTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void visionRequest_forGpt6Luna_includesReasoningEffortNone() throws Exception {
        String json = OpenAIApi.buildVisionRequest(
                new byte[]{1, 2, 3},
                "image/png",
                "extract text",
                AIModel.GPT_6_LUNA);

        JsonNode root = MAPPER.readTree(json);
        assertEquals("gpt-6-luna", root.path("model").asText());
        assertEquals("none", root.path("reasoning_effort").asText());
        assertTrue(root.path("messages").isArray());
        assertEquals(1, root.path("messages").size());
    }

    @Test
    void visionRequest_forLegacyMini_hasNoReasoningEffort() throws Exception {
        String json = OpenAIApi.buildVisionRequest(
                new byte[]{1, 2, 3},
                "image/png",
                "extract text",
                AIModel.GPT_4O_MINI);

        JsonNode root = MAPPER.readTree(json);
        assertEquals("gpt-4o-mini", root.path("model").asText());
        assertTrue(root.path("reasoning_effort").isMissingNode());
    }
}
