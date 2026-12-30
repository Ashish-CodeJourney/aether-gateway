package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.context.CallerContext;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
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

    /**
     * A virtual thread for every wait. Many streams may wait for one
     * build, and on Reactor's shared pool they could hold every thread
     * that the build itself needs.
     */
    private static final Scheduler WAITING_THREADS = Schedulers.fromExecutorService(
            Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("aether-stream-preparation-", 1).factory()));

    private PreparedStream() {
    }

    static <T> Flow.Publisher<StreamChunk> after(Callable<T> preparation, Function<T, Flow.Publisher<StreamChunk>> call) {
        return JdkFlowAdapter.publisherToFlowPublisher(Flux.defer(() -> {
            CallerContext caller = CallerContext.capture();
            return Mono.fromCallable(() -> prepared(caller, preparation, call))
                    .subscribeOn(WAITING_THREADS)
                    .flatMapMany(Function.identity());
        }));
    }

    /**
     * A failure is handed on inside a stream, never thrown and never as a
     * bare error: Reactor cancels the task for either, and a cancellation
     * that comes late interrupts whatever the thread does next, which is
     * to call the next provider. That goes for an error such as a missing
     * class too: thrown, it would never reach the reader.
     */
    private static <T> Flux<StreamChunk> prepared(CallerContext caller, Callable<T> preparation, Function<T, Flow.Publisher<StreamChunk>> call) {
        try {
            T prepared = caller.call(preparation);
            return Flux.defer(() -> JdkFlowAdapter.flowPublisherToFlux(caller.around(caller.get(() -> call.apply(prepared)))));
        } catch (Throwable failure) {
            return Flux.defer(() -> Flux.error(failure));
        }
    }
}
