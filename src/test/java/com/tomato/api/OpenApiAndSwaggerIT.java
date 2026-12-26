package com.tomato.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.support.BasePostgresIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class OpenApiAndSwaggerIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void shouldExposeOpenApiDocsWithJwtSecuritySchemeAndSwaggerUi() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.openapi").isNotEmpty())
                .andExpect(jsonPath("$.paths['/api/auth/register']").exists())
                .andExpect(jsonPath("$.paths['/api/auth/login']").exists())
                .andExpect(jsonPath("$.paths['/api/auth/me']").exists())
                .andExpect(jsonPath("$.paths['/api/orders']").exists())
                .andExpect(jsonPath("$.paths['/api/orders/{id}']").exists())
                .andExpect(jsonPath("$.paths['/api/orders/{id}/status']").exists())
                .andExpect(jsonPath("$.paths['/api/orders/{id}/track']").exists())
                .andExpect(jsonPath("$.paths['/api/payments/initiate']").exists())
                .andExpect(jsonPath("$.paths['/api/payments/orders/{orderId}']").exists())
                .andExpect(jsonPath("$.paths['/api/payments/webhook']").exists())
                .andExpect(jsonPath("$.paths['/api/riders/{id}/location']").exists())
                .andExpect(jsonPath("$.paths['/api/riders/me/availability']").exists())
                .andExpect(jsonPath("$.paths['/api/riders/{id}/offers']").exists())
                .andExpect(jsonPath("$.paths['/api/riders/{id}/offers/{offerId}/accept']").exists())
                .andExpect(jsonPath("$.paths['/api/riders/{id}/offers/{offerId}/reject']").exists())
                .andExpect(jsonPath("$.paths['/api/admin/riders/nearby']").exists())
                .andExpect(jsonPath("$.paths['/api/admin/dispatch/orders/{orderId}']").exists())
                .andExpect(jsonPath("$.paths['/api/support/ask']").exists())
                .andExpect(jsonPath("$.paths['/api/admin/orders/{id}/delay-analysis']").exists())
                .andExpect(jsonPath("$.paths['/api/eval/actors']").exists())
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.type").value("http"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"));

        mockMvc.perform(get("/docs"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/swagger-ui/index.html"));

        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML));
    }

    @Test
    void shouldExposeActuatorHealthEndpoint() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }
}
