package com.aether.gateway.providers.cloudauth;

import com.aether.gateway.core.domain.context.CallerContext;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.concurrent.Callable;
import java.util.function.Function;

/**
 * A streamed call that needs a credential which may have to be fetched
 * over the network first. It is fetched when the stream is subscribed to
 * and away from the subscriber's thread, so that the wait is part of the
 * stream, held to its limits and given up on with it. Both the fetch and
 * the call are made in the context of the subscriber, so they belong to
 * its trace.
 */
public final class CredentialFirst {

    private CredentialFirst() {
    }

    public static <C, T> Flux<T> stream(Callable<C> credential, Function<C, Flux<T>> call) {
        return Flux.defer(() -> {
            CallerContext caller = CallerContext.capture();
            return Mono.fromCallable(() -> caller.call(credential))
                    .subscribeOn(Schedulers.boundedElastic())
                    .flatMapMany(fetched -> subscribedToInContextOf(caller, call.apply(fetched)));
        });
    }

    private static <T> Publisher<T> subscribedToInContextOf(CallerContext caller, Flux<T> call) {
        return subscriber -> caller.get(() -> {
            call.subscribe(subscriber);
            return null;
        });
    }
}
