package com.tomato.security.ratelimit;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.support.BasePostgresIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "tomato.eval.enabled=false",
        "tomato.rate-limit.enabled=true",
        "tomato.rate-limit.key-prefix=tomato:rl:evaloff",
        "tomato.rate-limit.eval-actors.limit=1",
        "tomato.rate-limit.eval-actors.window-seconds=60"
})
class DistributedRateLimitEvalDisabledIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void alwaysReturns404WhenEvalEndpointIsDisabledEvenPastRateLimit() throws Exception {
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/api/eval/actors")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isNotFound());
        }
    }
}
