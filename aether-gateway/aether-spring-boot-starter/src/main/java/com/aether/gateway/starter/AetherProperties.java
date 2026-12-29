package com.aether.gateway.starter;

import com.aether.gateway.router.routing.ResilienceSetting;
import com.aether.gateway.router.routing.ResilienceSettings;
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
     * are the limits on calls to providers; {@code retries},
     * {@code circuitBreaker} and {@code bulkhead} say how a provider that
     * fails or is busy is treated, and {@code retryAfter} how long a wait
     * it asks for is honoured.
     */
    public record Routing(@DefaultValue("classpath:routing.yaml") String location,
                          @DefaultValue("false") boolean failOnMissingCredentials,
                          @DefaultValue Timeouts timeouts,
                          @DefaultValue Retries retries,
                          @DefaultValue CircuitBreaker circuitBreaker,
                          @DefaultValue Bulkhead bulkhead,
                          @DefaultValue RetryAfter retryAfter) {

        @org.springframework.boot.context.properties.bind.ConstructorBinding
        public Routing {
            timeouts = timeouts == null ? Timeouts.DEFAULTS : timeouts;
            retries = retries == null ? Retries.DEFAULTS : retries;
            circuitBreaker = circuitBreaker == null ? CircuitBreaker.DEFAULTS : circuitBreaker;
            bulkhead = bulkhead == null ? Bulkhead.DEFAULTS : bulkhead;
            retryAfter = retryAfter == null ? RetryAfter.DEFAULTS : retryAfter;
        }

        public Routing(String location, boolean failOnMissingCredentials, Timeouts timeouts, Retries retries,
                       CircuitBreaker circuitBreaker, Bulkhead bulkhead) {
            this(location, failOnMissingCredentials, timeouts, retries, circuitBreaker, bulkhead, RetryAfter.DEFAULTS);
        }

        public Routing(String location, boolean failOnMissingCredentials, Timeouts timeouts) {
            this(location, failOnMissingCredentials, timeouts, Retries.DEFAULTS, CircuitBreaker.DEFAULTS, Bulkhead.DEFAULTS,
                    RetryAfter.DEFAULTS);
        }

        public Routing(String location, boolean failOnMissingCredentials) {
            this(location, failOnMissingCredentials, Timeouts.DEFAULTS);
        }

        public Routing(String location) {
            this(location, false, Timeouts.DEFAULTS);
        }

        /**
         * The retries, circuit breaker, bulkhead and longest wait in
         * force; throws naming the property when one cannot be used.
         */
        public ResilienceSettings resilience() {
            return ResilienceSettings.of(this::written);
        }

        private String written(ResilienceSetting setting) {
            return switch (setting) {
                case RETRIES_PER_PROVIDER -> retries.perProvider();
                case BACKOFF_BASE -> retries.backoffBase();
                case BACKOFF_MAX -> retries.backoffMax();
                case BREAKER_WINDOW -> circuitBreaker.window();
                case BREAKER_MINIMUM_CALLS -> circuitBreaker.minimumCalls();
                case BREAKER_FAILURE_RATE -> circuitBreaker.failureRate();
                case BREAKER_OPEN_TIME -> circuitBreaker.openTime();
                case BREAKER_HALF_OPEN_CALLS -> circuitBreaker.halfOpenCalls();
                case MAX_CONCURRENT_CALLS -> bulkhead.maxConcurrentCalls();
                case RETRY_AFTER_MAX_WAIT -> retryAfter.maxWait();
            };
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
     * How often a provider that failed is asked again before the router
     * moves on: {@code per-provider} times (1), after a random wait of up
     * to {@code backoff-base} (30ms) doubled for each retry and never more
     * than {@code backoff-max} (2s). Like the timeouts, each value is kept
     * as it was written, so that a bad one is reported by name.
     */
    public record Retries(String perProvider, String backoffBase, String backoffMax) {
        static final Retries DEFAULTS = new Retries(null, null, null);
    }

    /**
     * When a provider's model is given a rest: once {@code failure-rate}
     * percent (50) of its latest {@code window} calls (5) have failed, and
     * it has had at least {@code minimum-calls} (3), it is not called for
     * {@code open-time} (5s), and then {@code half-open-calls} (2) decide
     * whether it is back.
     */
    public record CircuitBreaker(String window, String minimumCalls, String failureRate, String openTime, String halfOpenCalls) {
        static final CircuitBreaker DEFAULTS = new CircuitBreaker(null, null, null, null, null);
    }

    /** How many calls one provider may have in flight ({@code max-concurrent-calls}, 50); the next one goes to the next provider. */
    public record Bulkhead(String maxConcurrentCalls) {
        static final Bulkhead DEFAULTS = new Bulkhead(null);
    }

    /**
     * {@code max-wait} is the longest wait a provider may ask for
     * ({@code Retry-After}) and have it honoured: 10s unless set, zero
     * to turn waiting off.
     */
    public record RetryAfter(String maxWait) {
        static final RetryAfter DEFAULTS = new RetryAfter(null);
    }

    /**
     * {@code location} is a file of the application's own prices, in the
     * format of the gateway's cost-model.yaml. They take precedence over
     * the built-in list, which still prices every model the file leaves
     * out; with no file the built-in list is used alone.
     */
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
