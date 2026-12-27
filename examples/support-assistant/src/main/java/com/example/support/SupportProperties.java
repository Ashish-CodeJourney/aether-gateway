package com.example.support;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param model         the route alias in routing.yaml the assistant asks for
 * @param maxToolRounds how many times the model may ask for tools before the assistant gives up
 * @param streamTimeout how long a streamed reply may take from its request to its last piece
 */
@ConfigurationProperties("support.assistant")
public record SupportProperties(
        @DefaultValue("support") String model, @DefaultValue("3") int maxToolRounds, @DefaultValue("2m") Duration streamTimeout) {
}
