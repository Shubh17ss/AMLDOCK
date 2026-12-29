package nz.amldock.common.config;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.DateTimeFeature;

/**
 * Keeps the API's JSON as it was under Spring Boot 3 and Jackson 2.
 *
 * <p>Jackson 3 changed several defaults: fields come out in alphabetical order, enums are read and
 * written by {@code toString()}, and a number or boolean left out of a request is an error rather
 * than zero or false. The web and mobile apps, and JSON already stored, were built on the old ones.
 *
 * <p>In code rather than {@code spring.jackson.use-jackson2-defaults}, because application.yml is
 * local to each machine.
 */
@Configuration
public class JacksonConfig {

    /** First, so that any {@code spring.jackson.*} setting still wins. */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    JsonMapperBuilderCustomizer sameJsonAsBefore() {
        return builder -> builder
                .configureForJackson2()
                // What Spring Boot 3 changed on top of Jackson 2.
                .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS, DateTimeFeature.WRITE_DURATIONS_AS_TIMESTAMPS)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(MapperFeature.DEFAULT_VIEW_INCLUSION);
    }
}
