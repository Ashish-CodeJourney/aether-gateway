package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.BuiltByItsFirstCall;
import com.aether.gateway.router.routing.RoutingSource;
import reactor.adapter.JdkFlowAdapter;

import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.function.Consumer;

/**
 * Tells the operator about every call in which a provider refused the
 * gateway's own credentials. The request itself usually succeeds with the
 * next provider, so without this nobody would notice that a key has
 * expired. A caller's own key that is refused is the caller's to fix and
 * is not reported.
 */
public final class CredentialWatch implements RoutingSource {

    /**
     * One refused call. {@code httpStatus} is 401 or 403, and
     * {@code providerCode} the provider's own name for the error when it
     * gave one, which tells a key that is not valid from one that may not
     * use this model.
     */
    public record Refusal(String provider, int httpStatus, Optional<String> providerCode) {

        /** What to log. It names no key and quotes no message of the provider's, which may contain part of one. */
        public String message() {
            return "Provider '" + provider + "' refused the gateway's credentials (status " + httpStatus
                    + providerCode.map(code -> ", " + code).orElse("") + "). Only the other providers of a route can answer until its credentials are replaced.";
        }
    }

    private final RoutingSource routing;
    private final Consumer<Refusal> onRefusal;

    public CredentialWatch(RoutingSource routing, Consumer<Refusal> onRefusal) {
        this.routing = routing;
        this.onRefusal = onRefusal;
    }

    @Override
    public Optional<RouteConfig> routeFor(String alias) {
        return routing.routeFor(alias);
    }

    @Override
    public Optional<ProviderAdapter> adapterFor(String providerName) {
        return routing.adapterFor(providerName).map(Watched::new);
    }

    @Override
    public Map<String, RouteConfig> allRoutes() {
        return routing.allRoutes();
    }

    @Override
    public TimeoutOverrides timeoutsFor(String providerName) {
        return routing.timeoutsFor(providerName);
    }

    private final class Watched implements ProviderAdapter, BuiltByItsFirstCall {

        private final ProviderAdapter adapter;

        private Watched(ProviderAdapter adapter) {
            this.adapter = adapter;
        }

        /** The caller's own refused key is the one that is not retryable. */
        private void look(UpstreamFailure failure) {
            if (failure.retryable() && UpstreamFailure.AUTH_FAILED.equals(failure.errorCode())) {
                onRefusal.accept(new Refusal(providerName(), failure.httpStatus(), failure.providerCode()));
            }
        }

        @Override
        public boolean isYetToBeBuilt() {
            return BuiltByItsFirstCall.isYetToBeBuilt(adapter);
        }

        @Override
        public String providerName() {
            return adapter.providerName();
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            ProviderResponse response = adapter.invoke(request);
            if (response instanceof ProviderResponse.ProviderError error) {
                look(UpstreamFailure.from(error));
            }
            return response;
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(request))
                    .doOnError(ProviderStreamException.class,
                            failure -> look(UpstreamFailure.from(failure))));
        }

        @Override
        public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
            return adapter.ignoredParameters(request);
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            EmbeddingOutcome outcome = adapter.embed(request);
            if (outcome instanceof EmbeddingOutcome.Failure failure) {
                look(UpstreamFailure.from(failure.error()));
            }
            return outcome;
        }

        @Override
        public OptionalInt countInputTokens(ChatCompletionRequest request) {
            return adapter.countInputTokens(request);
        }

        @Override
        public Optional<BatchCapability> batches() {
            return adapter.batches();
        }

        @Override
        public Optional<BatchCapability> batches(String apiKeyId) {
            return adapter.batches(apiKeyId);
        }

        @Override
        public boolean usesKeyOfCaller(String apiKeyId) {
            return adapter.usesKeyOfCaller(apiKeyId);
        }
    }
}
