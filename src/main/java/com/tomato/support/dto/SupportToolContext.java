package com.tomato.support.dto;

import com.tomato.support.enums.SupportIntent;
import java.util.List;

public record SupportToolContext(
        SupportIntent intent,
        String sanitizedQuestion,
        OrderLookupResult orderLookup,
        OrderTimelineResult orderTimeline,
        RiderLocationResult riderLocation,
        EtaToolResult eta,
        DispatchHistoryResult dispatchHistory,
        DelayAnalysisResponse delayAnalysis,
        List<String> sources,
        List<String> warnings
) {
}
