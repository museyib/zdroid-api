package az.inci.zdroid.api.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** OpenAPI document at /v3/api-docs; the Android client is generated from it. */
@Configuration
public class OpenApiConfig {

    @Bean
    OpenAPI zdroidOpenApi() {
        return new OpenAPI()
                .info(new Info().title("ZDroid API").version("v1")
                        .description("REST API for the ZDroid field-sales app, on top of the BMS ERP."))
                .components(new Components().addSecuritySchemes("bearer",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer"));
    }
}
