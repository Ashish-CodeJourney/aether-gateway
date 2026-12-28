package com.aether.gateway.starter;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("aether")
public record AetherProperties(
        @DefaultValue Routing routing,
        @DefaultValue CostModel costModel,
        @DefaultValue Cache cache,
        @DefaultValue Providers providers,
        @DefaultValue Credentials credentials,
        @DefaultValue Security security) {

    /**
     * With {@code failOnMissingCredentials} the application
     * does not start when a provider in routing.yaml has no credentials
     * (a key variable that is unset or blank, a stored credential that
     * does not resolve); by default it starts, warns once per provider
     * and passes such a provider over at request time. {@code timeouts}
     * are the limits on calls to providers, and {@code retryAfter} says
     * how long a wait a provider asks for is honoured.
     */
    public record Routing(@DefaultValue("classpath:routing.yaml") String location,
                          @DefaultValue("false") boolean failOnMissingCredentials,
                          @DefaultValue Timeouts timeouts,
                          @DefaultValue RetryAfter retryAfter) {

        @org.springframework.boot.context.properties.bind.ConstructorBinding
        public Routing {
            timeouts = timeouts == null ? Timeouts.DEFAULTS : timeouts;
            retryAfter = retryAfter == null ? RetryAfter.DEFAULTS : retryAfter;
        }

        public Routing(String location, boolean failOnMissingCredentials, Timeouts timeouts) {
            this(location, failOnMissingCredentials, timeouts, RetryAfter.DEFAULTS);
        }

        public Routing(String location, boolean failOnMissingCredentials) {
            this(location, failOnMissingCredentials, Timeouts.DEFAULTS);
        }

        public Routing(String location) {
            this(location, false, Timeouts.DEFAULTS);
        }
    }

    /**
     * How long a call to a provider may take, for every provider and
     * route that does not set its own in routing.yaml. A limit left
     * unset keeps its default: {@code connect} 5s, {@code response} 5m,
     * {@code first-chunk} 5m, {@code stream-idle} 2m, {@code request}
     * 10m and {@code batch-transfer} 30m.
     *
     * <p>Each is kept as it was written and read the way a
     * {@code timeouts:} block in routing.yaml reads a duration: a number
     * with a unit ({@code 400ms}, {@code 30s}, {@code 2m}, {@code 1h}) or
     * an ISO-8601 duration. A number without a unit is refused.
     */
    public record Timeouts(String connect, String response, String firstChunk, String streamIdle, String request,
                           String batchTransfer) {

        static final Timeouts DEFAULTS = new Timeouts(null, null, null, null, null, null);

        /**
         * The limits in force; throws naming the property when one is
         * not a duration with a unit, or is zero, negative or longer
         * than an hour.
         */
        public com.aether.gateway.core.domain.timeout.UpstreamTimeouts limits() {
            return com.aether.gateway.router.routing.GlobalTimeouts.of(connect, response, firstChunk, streamIdle, request, batchTransfer);
        }
    }

    /**
     * {@code maxWait} is the longest wait a provider may ask for
     * ({@code Retry-After}) and have it honoured: 10s unless set, zero
     * to turn waiting off, at most an hour. It is written as the
     * {@link Timeouts} are.
     */
    public record RetryAfter(String maxWait) {

        static final RetryAfter DEFAULTS = new RetryAfter(null);

        /** The wait in force; throws naming the property when it is not a duration with a unit or is out of range. */
        public java.time.Duration longestWait() {
            return com.aether.gateway.router.routing.LongestRetryAfterWait.of(maxWait);
        }
    }

    public record CostModel(String location) {
    }

    public record Cache(@DefaultValue("10000") int maxEntries, @DefaultValue("67108864") long maxBytes) {
    }

    public record Providers(@DefaultValue Anthropic anthropic) {
    }

    /** The master key that seals stored provider credentials; unset disables {@code credentialsRef}. */
    public record Credentials(String masterKey, @DefaultValue("primary") String masterKeyId, String retiredMasterKeys,
                              @DefaultValue("PT30S") java.time.Duration cacheTtl) {
        @Override
        public String toString() {
            return "Credentials[masterKeyId=" + masterKeyId + "]";
        }
    }

    /**
     * {@code allowedProviderHosts} lists the host names, IP
     * addresses and CIDR ranges a provider base URL may use even though
     * they are private (a local Ollama or vLLM); empty allows none.
     * {@code allowedRoutingPlaceholders}, when not empty,
     * lists the only variables a placeholder in the routing file may use.
     */
    public record Security(@DefaultValue java.util.List<String> allowedProviderHosts,
                           @DefaultValue java.util.List<String> allowedRoutingPlaceholders) {
    }

    public record Anthropic(@DefaultValue("4096") int defaultMaxTokens, @DefaultValue("0") int autoCacheSystemMinChars) {
    }
}
