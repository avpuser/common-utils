package ai;

import com.avpuser.ai.deepseek.DeepSeekOcrApiClient;
import com.avpuser.ai.deepseek.DeepSeekOcrResult;
import com.avpuser.test.MockTest;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MockTest
class DeepSeekOcrApiClientTest {

    @Test
    void parseResponseBody_joinsMultiplePages() {
        String body = """
                {
                  "id": "ocr-1",
                  "object": "ocr.result",
                  "purpose": "text_recognition",
                  "page_count": 2,
                  "pages": [
                    {"index": 0, "text": "Page one", "finish_reason": "stop"},
                    {"index": 1, "text": "Page two", "finish_reason": "stop"}
                  ]
                }
                """;

        DeepSeekOcrResult result = DeepSeekOcrApiClient.parseResponseBody(body);

        assertEquals("ocr-1", result.getId());
        assertEquals(2, result.getPageCount());
        assertEquals("Page one\nPage two", result.getText());
    }

    @Test
    void parseResponseBody_ordersPagesByIndexEvenIfOutOfOrder() {
        String body = """
                {
                  "id": "ocr-order",
                  "page_count": 2,
                  "pages": [
                    {"index": 1, "text": "second", "finish_reason": "stop"},
                    {"index": 0, "text": "first", "finish_reason": "stop"}
                  ]
                }
                """;

        DeepSeekOcrResult result = DeepSeekOcrApiClient.parseResponseBody(body);
        assertEquals("first\nsecond", result.getText());
        assertEquals(2, result.getPageCount());
    }

    @Test
    void parseResponseBody_rejectsPageCountMismatch() {
        String body = """
                {
                  "id": "ocr-mismatch",
                  "page_count": 3,
                  "pages": [
                    {"index": 0, "text": "only one", "finish_reason": "stop"}
                  ]
                }
                """;

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> DeepSeekOcrApiClient.parseResponseBody(body));
        assertTrue(ex.getMessage().contains("page_count=3"));
    }

    @Test
    void parseResponseBody_rejectsMissingPageIndex() {
        String body = """
                {
                  "id": "ocr-missing-index",
                  "page_count": 2,
                  "pages": [
                    {"index": 0, "text": "first", "finish_reason": "stop"},
                    {"index": 0, "text": "dup", "finish_reason": "stop"}
                  ]
                }
                """;

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> DeepSeekOcrApiClient.parseResponseBody(body));
        assertTrue(ex.getMessage().contains("duplicate page index")
                || ex.getMessage().contains("missing page index"));
    }

    @Test
    void parseResponseBody_rejectsMissingFinishReason() {
        String body = """
                {
                  "id": "ocr-no-finish",
                  "page_count": 1,
                  "pages": [{"index": 0, "text": "Hello"}]
                }
                """;

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> DeepSeekOcrApiClient.parseResponseBody(body));
        assertTrue(ex.getMessage().contains("finish_reason="));
    }

    @Test
    void parseResponseBody_rejectsMissingPageCount() {
        String body = """
                {
                  "id": "ocr-no-count",
                  "pages": [{"index": 0, "text": "Hello", "finish_reason": "stop"}]
                }
                """;

        assertThrows(IllegalStateException.class, () -> DeepSeekOcrApiClient.parseResponseBody(body));
    }

    @Test
    void parseResponseBody_stripsLeadingNewlines() {
        String body = "\n\n\n{\"id\":\"ocr-2\",\"page_count\":1,\"pages\":[{\"index\":0,\"text\":\"Hello\",\"finish_reason\":\"stop\"}]}";

        DeepSeekOcrResult result = DeepSeekOcrApiClient.parseResponseBody(body);

        assertEquals("Hello", result.getText());
        assertEquals(1, result.getPageCount());
    }

    @Test
    void parseResponseBody_rejectsErrorObject() {
        String body = """
                {"error":{"message":"OCR did not finish in time","type":"gateway_timeout_error","code":"gateway_timeout_error"}}
                """;

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> DeepSeekOcrApiClient.parseResponseBody(body));
        assertTrue(ex.getMessage().contains("OCR did not finish in time"));
    }

    @Test
    void parseResponseBody_rejectsIncompleteFinishReason() {
        String body = """
                {
                  "id": "ocr-3",
                  "page_count": 1,
                  "pages": [{"index": 0, "text": "cut", "finish_reason": "length"}]
                }
                """;

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> DeepSeekOcrApiClient.parseResponseBody(body));
        assertTrue(ex.getMessage().contains("finish_reason=length"));
    }

    @Test
    void parseResponseBody_rejectsBlankText() {
        String body = """
                {
                  "id": "ocr-4",
                  "page_count": 1,
                  "pages": [{"index": 0, "text": "   ", "finish_reason": "stop"}]
                }
                """;

        assertThrows(IllegalStateException.class, () -> DeepSeekOcrApiClient.parseResponseBody(body));
    }

    @Test
    void parseResponseBody_rejectsEmptyPages() {
        String body = """
                {"id":"ocr-5","page_count":0,"pages":[]}
                """;

        assertThrows(IllegalStateException.class, () -> DeepSeekOcrApiClient.parseResponseBody(body));
    }

    @Test
    void parseResponseBody_rejectsInvalidJson() {
        assertThrows(IllegalStateException.class, () -> DeepSeekOcrApiClient.parseResponseBody("not-json"));
    }

    @Test
    void buildMultipartBody_containsPurposeAndFile() {
        byte[] file = "PDFDATA".getBytes(StandardCharsets.UTF_8);
        byte[] body = DeepSeekOcrApiClient.buildMultipartBody("BOUND", file, "doc.pdf", "application/pdf");
        String asText = new String(body, StandardCharsets.UTF_8);

        assertTrue(asText.contains("name=\"purpose\""));
        assertTrue(asText.contains(DeepSeekOcrApiClient.PURPOSE_TEXT_RECOGNITION));
        assertTrue(asText.contains("filename=\"doc.pdf\""));
        assertTrue(asText.contains("application/pdf"));
        assertTrue(asText.contains("PDFDATA"));
    }

    @Test
    void constructor_rejectsBlankApiKey() {
        assertThrows(IllegalArgumentException.class, () -> new DeepSeekOcrApiClient(" "));
        assertThrows(IllegalArgumentException.class, () -> new DeepSeekOcrApiClient(null));
    }
}
