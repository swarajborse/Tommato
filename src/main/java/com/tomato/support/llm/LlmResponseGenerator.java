package com.tomato.support.llm;

import com.tomato.support.dto.SupportToolContext;
import java.util.Optional;

public interface LlmResponseGenerator {

    boolean isConfigured();

    Optional<String> generateGroundedResponse(SupportToolContext context);
}
