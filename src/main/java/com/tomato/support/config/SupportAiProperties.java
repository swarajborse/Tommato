package com.tomato.support.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tomato.ai")
public record SupportAiProperties(
        boolean enabled,
        String provider,
        String baseUrl,
        String apiKey,
        String model,
        long timeoutMs,
        int maxOutputTokens,
        int maxQuestionLength,
        int rateLimitPerMinute,
        DelayThresholds delayThresholds
) {
    public SupportAiProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = "https://api.openai.com/v1";
        }
        if (delayThresholds == null) {
            delayThresholds = new DelayThresholds(20L, 5L, 10L, 60L);
        }
    }

    public static SupportAiProperties defaults() {
        return new SupportAiProperties(
                false,
                "",
                "https://api.openai.com/v1",
                "",
                "",
                10000L,
                250,
                500,
                30,
                new DelayThresholds(20L, 5L, 10L, 60L)
        );
    }

    public record DelayThresholds(
            long restaurantPreparationMinutes,
            long dispatchWaitMinutes,
            long deliveryTravelBufferMinutes,
            long riderStaleSeconds
    ) {
    }
}
