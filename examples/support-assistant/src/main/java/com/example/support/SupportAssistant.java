package com.example.support;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.CostCalculator;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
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
    private final CostModelPort prices;
    private final SupportProperties properties;

    public SupportAssistant(
            ChatCompletionUseCase chat,
            ChatStreamUseCase chatStream,
            OrderLookupTool orderLookup,
            CostModelPort prices,
            SupportProperties properties) {
        this.chat = chat;
        this.chatStream = chatStream;
        this.orderLookup = orderLookup;
        this.prices = prices;
        this.properties = properties;
    }

    public SupportAnswer answer(String question) {
        return converse(openingMessages(question), List.of(), this::complete);
    }

    /**
     * The same conversation, streamed: {@code onText} receives each piece of
     * the answer as it arrives, on the calling thread, and the summary is
     * returned once the answer is complete.
     */
    public SupportAnswer stream(String question, Consumer<String> onText) {
        return converse(openingMessages(question), List.of(), messages -> streamed(messages, onText));
    }

    /** The tool loop: run the tools the model asks for and ask again, until it answers in text. */
    private SupportAnswer converse(List<ChatMessage> messages, List<Turn> earlierTurns, Function<List<ChatMessage>, Turn> ask) {
        Turn turn = ask.apply(messages);
        List<Turn> turns = Stream.concat(earlierTurns.stream(), Stream.of(turn)).toList();
        if (turn.toolCalls().isEmpty()) {
            return summarise(turns);
        }
        if (turns.size() > properties.maxToolRounds()) {
            throw AssistantUnavailableException.toolLoop(properties.maxToolRounds());
        }
        return converse(withToolResults(messages, turn), turns, ask);
    }

    private Turn complete(List<ChatMessage> messages) {
        AttemptLog attempts = new AttemptLog();
        return switch (chat.complete(request(messages, false), attempts)) {
            case ProviderResponse.Completion completion -> Turn.of(completion, attempts);
            case ProviderResponse.ProviderError error -> throw new AssistantUnavailableException(error.errorCode(), error.message());
            case ProviderResponse.StreamChunk chunk -> throw new IllegalStateException("A call that was not streamed returned a stream chunk");
        };
    }

    private Turn streamed(List<ChatMessage> messages, Consumer<String> onText) {
        AttemptLog attempts = new AttemptLog();
        return StreamedReply.read(chatStream.stream(request(messages, true), attempts), attempts, properties.streamTimeout(), onText);
    }

    private ChatCompletionRequest request(List<ChatMessage> messages, boolean stream) {
        return new ChatCompletionRequest(properties.model(), messages, stream, null, List.of(orderLookup.definition()));
    }

    private static List<ChatMessage> openingMessages(String question) {
        return List.of(new ChatMessage("system", INSTRUCTIONS), new ChatMessage("user", question));
    }

    private List<ChatMessage> withToolResults(List<ChatMessage> messages, Turn turn) {
        Stream<ChatMessage> results = turn.toolCalls().stream()
                .map(call -> new ChatMessage("tool", orderLookup.run(call), null, call.id()));
        return Stream.of(messages.stream(), Stream.of(turn.asAssistantMessage()), results).flatMap(Function.identity()).toList();
    }

    private SupportAnswer summarise(List<Turn> turns) {
        Turn last = turns.getLast();
        SupportAnswer answer = new SupportAnswer(
                last.text(),
                last.provider(),
                last.model(),
                turns.size(),
                turns.stream().flatMap(turn -> turn.toolCalls().stream()).map(ToolCall::functionName).toList(),
                turns.stream().map(turn -> TokenUsage.of(turn.usage())).reduce(TokenUsage.NONE, TokenUsage::plus),
                estimatedCost(turns));
        log.info("Answered by {}/{} in {} model call(s), tools {}: {} prompt + {} completion tokens, estimated cost {}",
                answer.provider(), answer.model(), answer.llmCalls(), answer.toolsUsed(),
                answer.usage().promptTokens(), answer.usage().completionTokens(),
                answer.estimatedCostUsd().map(cost -> cost.toPlainString() + " USD").orElse("unknown (no price for a model used)"));
        return answer;
    }

    /** Each call is priced by the provider and model that served it; one unpriced call makes the total unknown. */
    private Optional<BigDecimal> estimatedCost(List<Turn> turns) {
        List<Optional<BigDecimal>> costs = turns.stream()
                .map(turn -> prices.pricingFor(turn.provider(), turn.model()).map(pricing -> CostCalculator.costUsd(pricing, turn.usage())))
                .toList();
        return costs.stream().allMatch(Optional::isPresent)
                ? Optional.of(costs.stream().flatMap(Optional::stream).reduce(BigDecimal.ZERO, BigDecimal::add))
                : Optional.empty();
    }
}
