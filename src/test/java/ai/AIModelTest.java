package ai;

import com.avpuser.ai.AIModel;
import com.avpuser.ai.AIProvider;
import com.avpuser.test.MockTest;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MockTest
public class AIModelTest {

    @Test
    void newModels_haveExpectedIdsAndPrices() {
        assertEquals("gpt-6-luna", AIModel.GPT_6_LUNA.getModelName());
        assertEquals(AIProvider.OPENAI, AIModel.GPT_6_LUNA.getProvider());
        assertEquals(new BigDecimal("0.10"), AIModel.GPT_6_LUNA.getInputPricePerMillionTokens());
        assertEquals(new BigDecimal("0.50"), AIModel.GPT_6_LUNA.getOutputPricePerMillionTokens());

        assertEquals("deepseek-flash", AIModel.DEEPSEEK_FLASH.getModelName());
        assertEquals(AIProvider.DEEPSEEK, AIModel.DEEPSEEK_FLASH.getProvider());
        assertEquals(new BigDecimal("0.30"), AIModel.DEEPSEEK_FLASH.getInputPricePerMillionTokens());
        assertEquals(new BigDecimal("1.20"), AIModel.DEEPSEEK_FLASH.getOutputPricePerMillionTokens());

        assertEquals("gemini-3.5-flash-lite", AIModel.GEMINI_3_5_FLASH_LITE.getModelName());
        assertEquals(AIProvider.GOOGLE, AIModel.GEMINI_3_5_FLASH_LITE.getProvider());
        assertEquals(new BigDecimal("0.30"), AIModel.GEMINI_3_5_FLASH_LITE.getInputPricePerMillionTokens());
        assertEquals(new BigDecimal("2.50"), AIModel.GEMINI_3_5_FLASH_LITE.getOutputPricePerMillionTokens());
    }

    @Test
    void legacyModels_keepHistoricalIdsAndPrices() {
        assertEquals("gpt-4o-mini", AIModel.GPT_4O_MINI.getModelName());
        assertEquals(new BigDecimal("0.15"), AIModel.GPT_4O_MINI.getInputPricePerMillionTokens());
        assertEquals("deepseek-chat", AIModel.DEEPSEEK_CHAT.getModelName());
        assertEquals(new BigDecimal("0.27"), AIModel.DEEPSEEK_CHAT.getInputPricePerMillionTokens());
        assertEquals("gemini-3.1-flash-lite", AIModel.GEMINI_FLASH.getModelName());
        assertEquals(new BigDecimal("0.25"), AIModel.GEMINI_FLASH.getInputPricePerMillionTokens());
    }

    @Test
    void selectableForNewSettings_excludesLegacyModels() {
        List<AIModel> selectable = AIModel.selectableForNewSettings();
        assertEquals(List.of(
                AIModel.GEMINI_FLASH,
                AIModel.GEMINI_3_5_FLASH_LITE,
                AIModel.GPT_6_LUNA,
                AIModel.DEEPSEEK_FLASH
        ), selectable);

        assertTrue(AIModel.GEMINI_FLASH.isSelectableForNewSettings());
        assertFalse(AIModel.GPT_4O_MINI.isSelectableForNewSettings());
        assertFalse(AIModel.DEEPSEEK_CHAT.isSelectableForNewSettings());
        assertFalse(AIModel.GEMINI_PRO.isSelectableForNewSettings());
    }

    @Test
    void selectableForNewSettingsIncluding_keepsLegacyCurrent() {
        List<AIModel> withLegacy = AIModel.selectableForNewSettingsIncluding(AIModel.GEMINI_PRO);
        assertEquals(AIModel.GEMINI_PRO, withLegacy.get(0));
        assertTrue(withLegacy.contains(AIModel.GEMINI_FLASH));
        assertTrue(withLegacy.contains(AIModel.GPT_6_LUNA));
    }

    @Test
    void applyRequestParameters_onlyForLunaAndDeepSeekFlash() {
        Map<String, Object> luna = new HashMap<>();
        AIModel.GPT_6_LUNA.applyRequestParameters(luna);
        assertEquals("none", luna.get("reasoning_effort"));
        assertFalse(luna.containsKey("thinking"));

        Map<String, Object> flash = new HashMap<>();
        AIModel.DEEPSEEK_FLASH.applyRequestParameters(flash);
        assertEquals(Map.of("type", "disabled"), flash.get("thinking"));
        assertFalse(flash.containsKey("reasoning_effort"));

        Map<String, Object> mini = new HashMap<>();
        AIModel.GPT_4O_MINI.applyRequestParameters(mini);
        assertTrue(mini.isEmpty());

        Map<String, Object> gemini = new HashMap<>();
        AIModel.GEMINI_FLASH.applyRequestParameters(gemini);
        assertTrue(gemini.isEmpty());

        Map<String, Object> chat = new HashMap<>();
        AIModel.DEEPSEEK_CHAT.applyRequestParameters(chat);
        assertTrue(chat.isEmpty());
    }
}
