package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.context.CallerContext;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.concurrent.Callable;
import java.util.concurrent.Flow;
import java.util.function.Function;

/**
 * A stream whose provider can be called only after something that may
 * wait for a resolver. The wait is made when the stream is subscribed to
 * and away from the subscriber's thread, so it is held to the limit of
 * the first chunk and given up on with the stream. The provider is then
 * called in the context of the subscriber.
 */
final class PreparedStream {

    private PreparedStream() {
    }

    static <T> Flow.Publisher<StreamChunk> after(Callable<T> preparation, Function<T, Flow.Publisher<StreamChunk>> call) {
        return JdkFlowAdapter.publisherToFlowPublisher(Flux.defer(() -> {
            CallerContext caller = CallerContext.capture();
            return Mono.fromCallable(() -> caller.call(preparation))
                    .subscribeOn(Schedulers.boundedElastic())
                    .flatMapMany(prepared -> JdkFlowAdapter.flowPublisherToFlux(
                            caller.around(caller.get(() -> call.apply(prepared)))));
        }));
    }
}
