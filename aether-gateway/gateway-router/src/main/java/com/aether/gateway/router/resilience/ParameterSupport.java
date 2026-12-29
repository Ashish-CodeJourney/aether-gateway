package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.BuiltByItsFirstCall;
import com.aether.gateway.router.routing.RoutingSource;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Which parameters of one request the members of a chain would ignore. */
final class ParameterSupport {

    private static final System.Logger LOG = System.getLogger(ParameterSupport.class.getName());

    private final RoutingSource routingSource;

    ParameterSupport(RoutingSource routingSource) {
        this.routingSource = routingSource;
    }

    /**
     * What a provider is known to ignore of a request. {@code guessed}
     * when the provider was yet to be built, which its first call does:
     * it then had to be taken to ignore nothing.
     */
    record Ignored(Set<RequestParameter> parameters, boolean guessed) {
    }

    /** Whether it is a guess is looked at first: a provider that is built between the two questions gives a true answer. */
    Ignored asFarAsKnown(ProviderAdapter adapter, ChainMember member, ChatCompletionRequest request) {
        boolean guessed = BuiltByItsFirstCall.isYetToBeBuilt(adapter);
        return new Ignored(ignoredBy(adapter, member, request), guessed);
    }

    /** Asked again only after a guess: the call made since may have built the provider. */
    Ignored nowThatItWasCalled(Ignored before, ProviderAdapter adapter, ChainMember member, ChatCompletionRequest request) {
        return before.guessed() ? asFarAsKnown(adapter, member, request) : before;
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
            ChatCompletionRequest sent = request.withModel(member.model());
            Set<RequestParameter> ignored = adapter.ignoredParameters(sent);
            if (LOG.isLoggable(System.Logger.Level.DEBUG)) {
                log(member, sent.options().strict() ? "cannot apply as asked" : "has no equivalent for", ignored);
                log(member, "is sent a changed value for", changedBy(adapter, sent, ignored));
            }
            return ignored;
        } catch (RuntimeException e) {
            return Set.of();
        }
    }

    /** What a strict request would be refused for on top of {@code ignored}: values outside the provider's range. */
    private static Set<RequestParameter> changedBy(ProviderAdapter adapter, ChatCompletionRequest request, Set<RequestParameter> ignored) {
        return request.options().strict() ? Set.of()
                : adapter.ignoredParameters(request.withOptions(request.options().withStrict(true))).stream()
                        .filter(Predicate.not(ignored::contains)).collect(Collectors.toUnmodifiableSet());
    }

    private static void log(ChainMember member, String what, Set<RequestParameter> parameters) {
        if (!parameters.isEmpty()) {
            LOG.log(System.Logger.Level.DEBUG, "Provider " + member.provider() + " " + what + " "
                    + String.join(", ", RequestParameter.wireNames(parameters)) + " with model " + member.model());
        }
    }

    /** The members a request may be sent to: all of them, or with strict parameters those that ignore none of them. */
    List<ChainMember> eligible(ChatCompletionRequest request, List<ChainMember> order) {
        return request.options().strict()
                ? order.stream().filter(member -> ignoredBy(member, request).isEmpty()).toList()
                : order;
    }

    /**
     * Whether it is certain that the request may be sent to this member.
     * For a strict one it is not while the provider is yet to be built. A
     * lookup that fails is met again when the member's turn comes.
     */
    boolean isKnownToBeEligible(ChatCompletionRequest request, ChainMember member) {
        if (!request.options().strict() || RequestParameter.askedForBy(request).isEmpty()) {
            return true;
        }
        try {
            return routingSource.adapterFor(member.provider())
                    .map(adapter -> asFarAsKnown(adapter, member, request))
                    .map(ignored -> !ignored.guessed() && ignored.parameters().isEmpty())
                    .orElse(true);
        } catch (RuntimeException unknown) {
            return true;
        }
    }

    ProviderResponse.ProviderError refusal(ChatCompletionRequest request, List<ChainMember> order) {
        String ignored = order.stream()
                .map(member -> member.provider() + ": " + String.join(", ", RequestParameter.wireNames(ignoredBy(member, request))))
                .distinct()
                .collect(Collectors.joining("; "));
        return new ProviderResponse.ProviderError("unsupported_parameter",
                "Strict parameters: no provider for model " + request.model() + " supports every parameter of the request as asked ("
                        + ignored + ")", 400, false, 0, List.of(), 0);
    }

    /** A provider that cannot be looked up is taken to ignore nothing: the request fails with the real reason when its turn comes. */
    private Set<RequestParameter> ignoredBy(ChainMember member, ChatCompletionRequest request) {
        try {
            return routingSource.adapterFor(member.provider()).map(found -> ignoredBy(found, member, request)).orElseGet(Set::of);
        } catch (RuntimeException unknown) {
            return Set.of();
        }
    }
}
