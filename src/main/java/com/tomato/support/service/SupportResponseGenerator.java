package com.tomato.support.service;

import com.tomato.support.dto.SupportToolContext;

public interface SupportResponseGenerator {

    GeneratedAnswer generate(SupportToolContext context);

    record GeneratedAnswer(String answer, String responseSource, boolean fallbackUsed, String warning) {
    }
}
