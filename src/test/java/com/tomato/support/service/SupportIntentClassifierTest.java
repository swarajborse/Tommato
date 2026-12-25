package com.tomato.support.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomato.support.enums.SupportIntent;
import org.junit.jupiter.api.Test;

class SupportIntentClassifierTest {

    private final SupportIntentClassifier classifier = new SupportIntentClassifier();

    @Test
    void shouldClassifyRequiredCustomerIntentsAndSelectiveFlags() {
        var where = classifier.classify("Where is my order?");
        assertThat(where.intent()).isEqualTo(SupportIntent.ORDER_LOCATION);

        var status = classifier.classify("What is my order status?");
        assertThat(status.intent()).isEqualTo(SupportIntent.ORDER_STATUS);
        assertThat(status.includeDispatchHistory()).isFalse();

        var assigned = classifier.classify("Has my rider been assigned yet?");
        assertThat(assigned.intent()).isEqualTo(SupportIntent.ORDER_STATUS);
        assertThat(assigned.includeDispatchHistory()).isTrue();

        var eta = classifier.classify("When will my order arrive?");
        assertThat(eta.intent()).isEqualTo(SupportIntent.ETA_QUERY);

        var delay = classifier.classify("Why is my order late?");
        assertThat(delay.intent()).isEqualTo(SupportIntent.DELAY_REASON);
        assertThat(delay.includeDispatchHistory()).isTrue();

        var unknown = classifier.classify("Hello, tell me a joke");
        assertThat(unknown.intent()).isEqualTo(SupportIntent.UNKNOWN);
    }
}
