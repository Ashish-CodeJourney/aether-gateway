package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/** A request is written one named setting at a time, and one that cannot be sent is refused with what is missing. */
class ChatCompletionRequestBuilderTest {

    private static final String LOOKUP = "{\"type\":\"function\",\"function\":{\"name\":\"lookup_order\"}}";
    private static final ToolCall CALL = new ToolCall("call_1", "function", "lookup_order", "{\"id\":42}");

    private static ChatCompletionRequestBuilder asking() {
        return ChatCompletionRequest.builder("support").user("Where is my order?");
    }

    @Test
    void theSmallestRequestIsAModelAndAMessage() {
        assertThat(asking().build())
                .isEqualTo(new ChatCompletionRequest("support", List.of(new ChatMessage("user", "Where is my order?")), false));
    }

    @Test
    void everythingARequestCarriesCanBeSet() {
        ResponseFormat format = new ResponseFormat.JsonObject();
        RequestAttribution attribution = new RequestAttribution("customer-1", "support-chat");

        ChatCompletionRequest request = ChatCompletionRequest.builder()
                .model("support")
                .system("Be brief.")
                .user("Where is my order?")
                .streamed()
                .temperature(0.2)
                .maxTokens(500)
                .topP(0.9)
                .topK(40)
                .seed(7)
                .stop("END", "STOP")
                .frequencyPenalty(0.5)
                .presencePenalty(-0.5)
                .logitBias(Map.of("50256", -100))
                .parallelToolCalls(false)
                .strictParameters()
                .tool(LOOKUP)
                .toolChoice(ToolChoice.REQUIRED)
                .reasoningEffort("low")
                .responseFormat(format)
                .attribution(attribution)
                .build();

        assertThat(request).isEqualTo(new ChatCompletionRequest("support",
                List.of(new ChatMessage("system", "Be brief."), new ChatMessage("user", "Where is my order?")),
                true, 0.2, List.of(LOOKUP), "\"required\"", new ThinkingConfig(2048),
                new GenerationOptions(500, List.of("END", "STOP"), 0.9, 40, 7L)
                        .withFrequencyPenalty(0.5).withPresencePenalty(-0.5).withLogitBias(Map.of("50256", -100))
                        .withParallelToolCalls(false).withStrict(true),
                format, attribution));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void aRequestWithoutAModelIsRefused(String model) {
        assertThatIllegalStateException().isThrownBy(() -> ChatCompletionRequest.builder(model).user("Hi").build())
                .withMessage("The request has no model. Name a route alias from routing.yaml: ChatCompletionRequest.builder(\"smart\")");
    }

    @Test
    void aRequestWithoutMessagesIsRefused() {
        assertThatIllegalStateException().isThrownBy(() -> ChatCompletionRequest.builder("support").build())
                .withMessage("The request for model 'support' has no messages. Add at least one, for example user(\"...\")");
    }

    @Test
    void everythingThatIsMissingIsSaidAtOnce() {
        assertThatIllegalStateException().isThrownBy(() -> ChatCompletionRequest.builder().build())
                .withMessageContaining("no model").withMessageContaining("no messages");
    }

    @Test
    void aToolChoiceWithoutAToolIsRefused() {
        assertThatIllegalStateException().isThrownBy(() -> asking().toolChoice(ToolChoice.AUTO).build())
                .withMessageContaining("tool choice").withMessageContaining("no tools");
    }

    @Test
    void aBadValueIsRefusedWhereItIsWritten() {
        assertThatIllegalArgumentException().isThrownBy(() -> asking().temperature(2.1))
                .withMessage("temperature must be between 0 and 2 (got 2.1)");
        assertThatIllegalArgumentException().isThrownBy(() -> asking().temperature(-0.1));
        assertThatIllegalArgumentException().isThrownBy(() -> asking().temperature(Double.NaN));
        assertThatIllegalArgumentException().isThrownBy(() -> asking().maxTokens(0)).withMessageContaining("max_tokens");
        assertThatIllegalArgumentException().isThrownBy(() -> asking().reasoningEffort("extreme")).withMessageContaining("extreme");
        assertThatIllegalArgumentException().isThrownBy(() -> asking().user(null)).withMessageContaining("content");
    }

    @Test
    void theEndsOfTheTemperatureRangeAreAccepted() {
        assertThat(asking().temperature(0).build().temperature()).isZero();
        assertThat(asking().temperature(2).build().temperature()).isEqualTo(2.0);
    }

    @Test
    void aBuilderIsNeverChangedSoOneCanStartSeveralRequests() {
        ChatCompletionRequestBuilder common = ChatCompletionRequest.builder("support").system("Be brief.").tool(LOOKUP);

        ChatCompletionRequest first = common.user("first").temperature(0.1).build();
        ChatCompletionRequest second = common.user("second").build();

        assertThat(first.messages()).extracting(ChatMessage::content).containsExactly("Be brief.", "first");
        assertThat(second.messages()).extracting(ChatMessage::content).containsExactly("Be brief.", "second");
        assertThat(second.temperature()).isNull();
        assertThat(second.tools()).containsExactly(LOOKUP);
    }

    @Test
    void aToolIsDescribedByItsNameWhatItDoesAndItsParameters() {
        ChatCompletionRequest request = asking()
                .tool("lookup_order", "Look up an \"order\"\nby its id", "{\"type\":\"object\"}")
                .tool("list_orders", "List the orders", "{\"type\":\"object\",\"properties\":{}}")
                .build();

        assertThat(request.tools()).containsExactly(
                "{\"type\":\"function\",\"function\":{\"name\":\"lookup_order\","
                        + "\"description\":\"Look up an \\\"order\\\"\\nby its id\",\"parameters\":{\"type\":\"object\"}}}",
                "{\"type\":\"function\",\"function\":{\"name\":\"list_orders\","
                        + "\"description\":\"List the orders\",\"parameters\":{\"type\":\"object\",\"properties\":{}}}}");
    }

    @Test
    void aToolThatIsNotAJsonObjectIsRefused() {
        assertThatIllegalArgumentException().isThrownBy(() -> asking().tool("lookup_order"))
                .withMessage("A tool definition must be a JSON object in the chat completions format (got: lookup_order)");
        assertThatIllegalArgumentException().isThrownBy(() -> asking().tool("lookup_order", "Look up an order", "string"))
                .withMessage("The parameters of tool 'lookup_order' must be a JSON Schema object (got: string)");
        assertThatIllegalArgumentException().isThrownBy(() -> asking().tool("lookup_order", "Look up an order", null));
        assertThatIllegalArgumentException().isThrownBy(() -> asking().tool(" ", "Look up an order", "{}"))
                .withMessage("A tool must have a name");
    }

    @Test
    void aToolNeedsNoDescription() {
        assertThat(asking().tool("ping", null, "{}").build().tools())
                .containsExactly("{\"type\":\"function\",\"function\":{\"name\":\"ping\",\"parameters\":{}}}");
    }

    @Test
    void aToolChoiceIsTheJsonTheChatCompletionsApiTakes() {
        assertThat(ToolChoice.AUTO.json()).isEqualTo("\"auto\"");
        assertThat(ToolChoice.NONE.json()).isEqualTo("\"none\"");
        assertThat(ToolChoice.REQUIRED.json()).isEqualTo("\"required\"");
        assertThat(ToolChoice.function("lookup_order").json())
                .isEqualTo("{\"type\":\"function\",\"function\":{\"name\":\"lookup_order\"}}");
        assertThatIllegalArgumentException().isThrownBy(() -> ToolChoice.function(" "));
        assertThatIllegalArgumentException().isThrownBy(() -> new ToolChoice(""));
    }

    @Test
    void anAnsweredToolCallIsAddedToTheRequestThatAskedForIt() {
        ChatCompletionRequest first = asking().tool(LOOKUP).temperature(0.2).build();
        ChatMessage answer = ChatMessage.assistant("One moment.", List.of(CALL));

        ChatCompletionRequest next = first.toBuilder().message(answer).toolResult(CALL, "{\"status\":\"shipped\"}").build();

        assertThat(next.messages()).containsExactly(first.messages().getFirst(), answer,
                new ChatMessage("tool", "{\"status\":\"shipped\"}", List.of(), "call_1"));
        assertThat(next.withMessages(first.messages())).isEqualTo(first);
    }

    @Test
    void everyToolCallOfAnAnswerIsRunAndAnsweredInOneStep() {
        ToolCall other = new ToolCall("call_2", "function", "list_orders", "{}");
        ChatMessage answer = ChatMessage.assistant("One moment.", List.of(CALL, other));

        ChatCompletionRequest next = asking().toolResults(answer, call -> "result of " + call.functionName()).build();

        assertThat(next.messages()).containsExactly(ChatMessage.user("Where is my order?"), answer,
                ChatMessage.toolResult(CALL, "result of lookup_order"), ChatMessage.toolResult(other, "result of list_orders"));
    }

    @Test
    void anAnswerThatCalledNoToolHasNoResultsToAdd() {
        assertThatIllegalArgumentException().isThrownBy(() -> asking().toolResults(ChatMessage.assistant("Done"), call -> ""))
                .withMessage("The answer called no tool, so there are no results to add");
    }

    @Test
    void aRequestTakenApartAndPutTogetherIsTheSameRequest() {
        ChatCompletionRequest request = asking().tool(LOOKUP).toolChoice(ToolChoice.AUTO).streamed().topK(3).build()
                .withToolResultFlags(List.of("a-rule")).withCacheTemplate(CacheTemplate.SYSTEM_PROMPT);

        assertThat(request.toBuilder().build()).isEqualTo(request);
    }

    @Test
    void aConversationSoFarIsAddedInOrder() {
        List<ChatMessage> history = List.of(ChatMessage.user("Hi"), ChatMessage.assistant("Hello"));

        assertThat(ChatCompletionRequest.builder("support").system("Be brief.").messages(history).user("Where is it?").build().messages())
                .containsExactly(new ChatMessage("system", "Be brief."), new ChatMessage("user", "Hi"),
                        new ChatMessage("assistant", "Hello"), new ChatMessage("user", "Where is it?"));
    }

    @Test
    void aQuestionCanCarryImagesAndDocuments() {
        Attachment photo = Attachment.fromUrl(Attachment.Kind.IMAGE, "https://example.com/box.png");

        assertThat(ChatCompletionRequest.builder("support").user("What is broken?", photo).build().messages())
                .containsExactly(new ChatMessage("user", "What is broken?").withAttachments(List.of(photo)));
    }

    @Test
    void reasoningIsSetByEffortOrByBudgetAndSwitchedOffWithNone() {
        assertThat(asking().reasoningBudget(4096).build().thinking()).isEqualTo(new ThinkingConfig(4096));
        assertThat(asking().reasoningBudget(4096).reasoningEffort("none").build().thinking()).isNull();
    }

    @Test
    void generationOptionsHeldElsewhereAreTakenWhole() {
        GenerationOptions options = GenerationOptions.NONE.withSeed(7L).withStrict(true);

        assertThat(asking().maxTokens(3).options(options).build().options()).isEqualTo(options);
        assertThat(asking().options(options).maxTokens(3).build().options()).isEqualTo(options.withMaxTokens(3));
    }

    @Test
    void aToolWhoseParametersAreNotCompleteJsonIsRefusedByName() {
        assertThatIllegalArgumentException().isThrownBy(() -> asking().tool("lookup_order", "Look up an order", "{\"type\": }").build())
                .withMessage("The parameters of tool 'lookup_order' must be a JSON Schema object (got: {\"type\": })");
        assertThatIllegalArgumentException().isThrownBy(() -> asking().tool("{\"type\":\"function\",}").build())
                .withMessageContaining("must be a JSON object");
    }

    @Test
    void twoToolsOfOneNameAreRefused() {
        assertThatIllegalStateException().isThrownBy(() -> asking().tool("ping", null, "{}").tool("lookup_order", null, "{}")
                        .tool("{\"type\":\"function\",\"function\":{\"name\":\"ping\"}}").build())
                .withMessage("The request offers more than one tool named 'ping'. A model calls a tool by its name, so each needs its own");
    }

    @Test
    void aToolThatIsNoFunctionHasNoNameToRepeat() {
        String search = "{\"type\":\"web_search\"}";

        assertThat(asking().tool(search).tool(search).build().tools()).containsExactly(search, search);
    }

    @Test
    void aResultOfACallNobodyMadeIsRefused() {
        assertThatIllegalStateException().isThrownBy(() -> asking().toolResult(CALL, "{}").build())
                .withMessageContaining("result for the tool call 'call_1'").withMessageContaining("no earlier message made that call");
        assertThatIllegalStateException().isThrownBy(() -> asking().toolResult(CALL, "{}").message(ChatMessage.assistant("", List.of(CALL))).build())
                .withMessageContaining("'call_1'");
    }

    @Test
    void aToolThatReturnsNothingIsNamed() {
        ChatMessage answer = ChatMessage.assistant("", List.of(CALL));

        assertThatIllegalArgumentException().isThrownBy(() -> asking().toolResults(answer, call -> null))
                .withMessage("The tool 'lookup_order' returned null for call 'call_1'. Return a text, such as {} for nothing to say");
        assertThatIllegalArgumentException().isThrownBy(() -> asking().toolResult(CALL, null)).withMessageContaining("'lookup_order'");
    }

    @Test
    void otherMessagesAreNeverAnsweredWithWhatWasCachedForTheFirstOnes() {
        ChatCompletionRequest first = asking().build()
                .withCacheTemplate(CacheTemplate.registered("support", 3, Map.of("question", "Where is my order?")))
                .withToolResultFlags(List.of("a-rule"));

        ChatCompletionRequest next = first.toBuilder().user("And my refund?").build();
        ChatCompletionRequest rewritten = first.withMessages(List.of(ChatMessage.user("Cancel it")));

        assertThat(List.of(next, rewritten)).allSatisfy(changed -> {
            assertThat(CacheKey.exactHash(changed)).isNotEqualTo(CacheKey.exactHash(first));
            assertThat(changed.toolResultFlags()).isEmpty();
        });
        assertThat(CacheKey.exactHash(next)).isNotEqualTo(CacheKey.exactHash(rewritten));
        assertThat(first.withMessages(first.messages())).isEqualTo(first);
    }

    @Test
    void aRouteThatCachesByItsSystemPromptStillDoesAfterTheMessagesChange() {
        ChatCompletionRequest first = asking().build().withCacheTemplate(CacheTemplate.SYSTEM_PROMPT);

        ChatCompletionRequest next = first.toBuilder().user("And my refund?").build();

        assertThat(next.cacheTemplate()).isEqualTo(CacheTemplate.SYSTEM_PROMPT);
        assertThat(CacheKey.exactHash(next)).isNotEqualTo(CacheKey.exactHash(first));
    }
}
