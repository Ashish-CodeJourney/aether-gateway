package com.example.support;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionRequestBuilder;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.Completion;
import com.aether.gateway.core.domain.StreamCollector;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.cost.CostEstimate;
import com.aether.gateway.core.domain.cost.CostEstimator;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Answers a customer's question through Aether's in-process router. The
 * route alias in {@link SupportProperties#model()} names a chain of
 * providers in routing.yaml; which of them answers, and after how many
 * retries, is the router's business and not this class's.
 */
@Service
public class SupportAssistant {

    private static final Logger log = LoggerFactory.getLogger(SupportAssistant.class);

    private static final String INSTRUCTIONS = """
            You are the customer support assistant of an online shop. Answer briefly and politely. \
            When the customer asks about an order, call lookup_order with the order id and answer from its result; \
            never guess the state of an order. Ask for the order id if you need it.""";

    private final ChatCompletionUseCase chat;
    private final ChatStreamUseCase chatStream;
    private final OrderLookupTool orderLookup;
    private final CostEstimator costs;
    private final SupportProperties properties;
    private final AttemptLog attemptLog = new AttemptLog();

    public SupportAssistant(
            ChatCompletionUseCase chat,
            ChatStreamUseCase chatStream,
            OrderLookupTool orderLookup,
            CostEstimator costs,
            SupportProperties properties) {
        this.chat = chat;
        this.chatStream = chatStream;
        this.orderLookup = orderLookup;
        this.costs = costs;
        this.properties = properties;
    }

    public SupportAnswer answer(String question) {
        return converse(opening(question).build(), List.of(), request -> chat.complete(request, attemptLog));
    }

    /**
     * The same conversation, streamed: {@code onText} receives each piece of
     * the answer as it arrives, on the calling thread, and the summary is
     * returned once the answer is complete. When {@code onText} throws, the
     * provider call is cancelled and the exception is passed on.
     */
    public SupportAnswer stream(String question, Consumer<String> onText) {
        StreamCollector collector = StreamCollector.onText(onText).within(properties.streamTimeout());
        return converse(opening(question).streamed().build(), List.of(),
                request -> collector.collect(chatStream.stream(request, attemptLog)));
    }

    private ChatCompletionRequestBuilder opening(String question) {
        return ChatCompletionRequest.builder(properties.model())
                .system(INSTRUCTIONS)
                .user(question)
                .tool(OrderLookupTool.NAME, OrderLookupTool.DESCRIPTION, OrderLookupTool.PARAMETERS);
    }

    /** The tool loop: run the tools the model asks for and ask again, until it answers in text. */
    private SupportAnswer converse(
            ChatCompletionRequest request, List<Completion> earlierReplies, Function<ChatCompletionRequest, ProviderResponse> model) {
        Completion reply = completionOf(model.apply(request));
        List<Completion> replies = Stream.concat(earlierReplies.stream(), Stream.of(reply)).toList();
        if (reply.message().toolCalls().isEmpty()) {
            return summarise(replies);
        }
        if (replies.size() > properties.maxToolRounds()) {
            throw AssistantUnavailableException.toolLoop(properties.maxToolRounds());
        }
        return converse(request.toBuilder().toolResults(reply.message(), orderLookup::run).build(), replies, model);
    }

    private static Completion completionOf(ProviderResponse response) {
        return switch (response) {
            case Completion completion -> completion;
            case ProviderResponse.ProviderError error -> throw new AssistantUnavailableException(error.errorCode(), error.message());
            case ProviderResponse.StreamChunk chunk -> throw new IllegalStateException("Only a stream has chunks");
        };
    }

    private SupportAnswer summarise(List<Completion> replies) {
        Completion last = replies.getLast();
        SupportAnswer answer = new SupportAnswer(
                last.message().content(),
                last.servedByProvider(),
                last.servedModel(),
                replies.size(),
                replies.stream().flatMap(reply -> reply.message().toolCalls().stream()).map(ToolCall::functionName).toList(),
                replies.stream().map(reply -> TokenUsage.of(reply.response().usage())).reduce(TokenUsage.NONE, TokenUsage::plus),
                CostEstimate.total(replies.stream().map(costs::estimate).toList()).amountUsd());
        log.info("Answered by {}/{} in {} model call(s), tools {}: {} prompt + {} completion tokens, estimated cost {}",
                answer.provider(), answer.model(), answer.llmCalls(), answer.toolsUsed(),
                answer.usage().promptTokens(), answer.usage().completionTokens(),
                answer.estimatedCostUsd().map(cost -> cost.toPlainString() + " USD").orElse("unknown (no price for a model used)"));
        return answer;
    }
}
