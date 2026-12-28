package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.RoutingSource;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Which parameters of one request the members of a chain would ignore. */
final class ParameterSupport {

    private static final System.Logger LOG = System.getLogger(ParameterSupport.class.getName());

    private final RoutingSource routingSource;

    ParameterSupport(RoutingSource routingSource) {
        this.routingSource = routingSource;
    }

    /**
     * Logged at debug level. An adapter that cannot say, because the
     * credential it would call with is gone for instance, is taken to
     * ignore nothing: the call itself fails with the real reason.
     */
    Set<RequestParameter> ignoredBy(ProviderAdapter adapter, ChainMember member, ChatCompletionRequest request) {
        if (RequestParameter.askedForBy(request).isEmpty()) {
            return Set.of();
        }
        try {
            Set<RequestParameter> ignored = adapter.ignoredParameters(request.withModel(member.model()));
            if (!ignored.isEmpty()) {
                LOG.log(System.Logger.Level.DEBUG, () -> "Provider " + member.provider() + " has no equivalent for "
                        + String.join(", ", RequestParameter.wireNames(ignored)) + " with model " + member.model());
            }
            return ignored;
        } catch (RuntimeException e) {
            return Set.of();
        }
    }

    /** The members a request may be sent to: all of them, or with strict parameters those that ignore none of them. */
    List<ChainMember> eligible(ChatCompletionRequest request, List<ChainMember> order) {
        return request.options().strict()
                ? order.stream().filter(member -> ignoredBy(member, request).isEmpty()).toList()
                : order;
    }

    ProviderResponse.ProviderError refusal(ChatCompletionRequest request, List<ChainMember> order) {
        String ignored = order.stream()
                .map(member -> member.provider() + ": " + String.join(", ", RequestParameter.wireNames(ignoredBy(member, request))))
                .distinct()
                .collect(Collectors.joining("; "));
        return new ProviderResponse.ProviderError("unsupported_parameter",
                "Strict parameters: no provider for model " + request.model() + " supports every parameter of the request ("
                        + ignored + ")", 400, false, 0, List.of(), 0);
    }

    private Set<RequestParameter> ignoredBy(ChainMember member, ChatCompletionRequest request) {
        Optional<ProviderAdapter> adapter = routingSource.adapterFor(member.provider());
        return adapter.map(found -> ignoredBy(found, member, request)).orElseGet(Set::of);
    }
}
