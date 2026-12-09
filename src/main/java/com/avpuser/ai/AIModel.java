package com.avpuser.ai;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Enumeration of supported AI models and their associated pricing.
 *
 * <p>Sources for pricing information:
 * <ul>
 *   <li>OpenAI: https://platform.openai.com/docs/pricing</li>
 *   <li>Google Gemini: https://ai.google.dev/gemini-api/docs/pricing</li>
 *   <li>DeepSeek: https://api-docs.deepseek.com/quick_start/pricing/</li>
 * </ul>
 *
 * <p>Legacy enum constants keep historical API IDs and prices for Mongo deserialization
 * and historical cost display. Prefer {@link #selectableForNewSettings()} for admin
 * configuration of new settings.
 */
public enum AIModel {

    // Legacy OpenAI (kept for history; not selectable for new settings)
    GPT_4("gpt-4.1", AIProvider.OPENAI, new BigDecimal("2.00"), new BigDecimal("8.00")),
    GPT_4O("gpt-4o", AIProvider.OPENAI, new BigDecimal("2.50"), new BigDecimal("10.00")),
    GPT_4O_MINI("gpt-4o-mini", AIProvider.OPENAI, new BigDecimal("0.15"), new BigDecimal("0.60")),

    // Current OpenAI fallback
    GPT_6_LUNA("gpt-6-luna", AIProvider.OPENAI, new BigDecimal("0.10"), new BigDecimal("0.50")),

    // Legacy DeepSeek (kept for history; not selectable for new settings)
    DEEPSEEK_CHAT("deepseek-chat", AIProvider.DEEPSEEK, new BigDecimal("0.27"), new BigDecimal("1.10")),
    DEEPSEEK_REASONER("deepseek-reasoner", AIProvider.DEEPSEEK, new BigDecimal("0.55"), new BigDecimal("2.19")),

    // Current DeepSeek fallback (peak rates used for cost accounting)
    DEEPSEEK_FLASH("deepseek-flash", AIProvider.DEEPSEEK, new BigDecimal("0.30"), new BigDecimal("1.20")),

    // Legacy Google (kept for history; not selectable for new settings)
    GEMINI_PRO(
            "gemini-2.5-pro",
            AIProvider.GOOGLE,
            new BigDecimal("1.25"),
            new BigDecimal("10.00")
    ),

    // Current Google primary
    GEMINI_FLASH(
            "gemini-3.1-flash-lite",
            AIProvider.GOOGLE,
            new BigDecimal("0.25"),
            new BigDecimal("1.50")
    ),

    // Optional Google model for admin selection (not default)
    GEMINI_3_5_FLASH_LITE(
            "gemini-3.5-flash-lite",
            AIProvider.GOOGLE,
            new BigDecimal("0.30"),
            new BigDecimal("2.50")
    )

    ;

    private static final List<AIModel> SELECTABLE_FOR_NEW_SETTINGS = List.of(
            GEMINI_FLASH,
            GEMINI_3_5_FLASH_LITE,
            GPT_6_LUNA,
            DEEPSEEK_FLASH
    );

    private final String modelName;
    private final AIProvider provider;
    private final BigDecimal inputPricePerMillionTokens;
    private final BigDecimal outputPricePerMillionTokens;

    AIModel(String modelName, AIProvider provider, BigDecimal inputPricePerMillionTokens, BigDecimal outputPricePerMillionTokens) {
        this.modelName = modelName;
        this.provider = provider;
        this.inputPricePerMillionTokens = inputPricePerMillionTokens;
        this.outputPricePerMillionTokens = outputPricePerMillionTokens;
    }

    public String getModelName() {
        return modelName;
    }

    public AIProvider getProvider() {
        return provider;
    }

    public BigDecimal getInputPricePerMillionTokens() {
        return inputPricePerMillionTokens;
    }

    public BigDecimal getOutputPricePerMillionTokens() {
        return outputPricePerMillionTokens;
    }

    /**
     * Models offered when configuring new settings in admin UI.
     */
    public static List<AIModel> selectableForNewSettings() {
        return SELECTABLE_FOR_NEW_SETTINGS;
    }

    public boolean isSelectableForNewSettings() {
        return SELECTABLE_FOR_NEW_SETTINGS.contains(this);
    }

    /**
     * Selectable models plus {@code current} when it is a legacy value still stored in settings.
     */
    public static List<AIModel> selectableForNewSettingsIncluding(AIModel current) {
        if (current == null || current.isSelectableForNewSettings()) {
            return selectableForNewSettings();
        }
        Set<AIModel> models = new LinkedHashSet<>();
        models.add(current);
        models.addAll(SELECTABLE_FOR_NEW_SETTINGS);
        return List.copyOf(models);
    }

    /**
     * Applies provider-specific request parameters required by this model.
     * Only GPT_6_LUNA and DEEPSEEK_FLASH add fields; other models are unchanged.
     */
    public void applyRequestParameters(Map<String, Object> requestBody) {
        if (requestBody == null) {
            return;
        }
        if (this == GPT_6_LUNA) {
            requestBody.put("reasoning_effort", "none");
        }
        if (this == DEEPSEEK_FLASH) {
            requestBody.put("thinking", Map.of("type", "disabled"));
        }
    }

    /**
     * Human-readable label for admin UI (Russian product UI may wrap this further).
     */
    public String getDisplayLabel() {
        return name() + " (" + modelName + ")";
    }

    /**
     * Names of selectable models (for JSON/admin lists).
     */
    public static List<String> selectableNamesForNewSettings() {
        List<String> names = new ArrayList<>(SELECTABLE_FOR_NEW_SETTINGS.size());
        for (AIModel model : SELECTABLE_FOR_NEW_SETTINGS) {
            names.add(model.name());
        }
        return Collections.unmodifiableList(names);
    }
}
