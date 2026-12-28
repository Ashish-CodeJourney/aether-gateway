package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.providers.UpstreamFailureFixtures.Fixture;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.aether.gateway.core.domain.RequestParameter.FREQUENCY_PENALTY;
import static com.aether.gateway.core.domain.RequestParameter.LOGIT_BIAS;
import static com.aether.gateway.core.domain.RequestParameter.MAX_TOKENS;
import static com.aether.gateway.core.domain.RequestParameter.PARALLEL_TOOL_CALLS;
import static com.aether.gateway.core.domain.RequestParameter.PRESENCE_PENALTY;
import static com.aether.gateway.core.domain.RequestParameter.REASONING_EFFORT;
import static com.aether.gateway.core.domain.RequestParameter.SEED;
import static com.aether.gateway.core.domain.RequestParameter.STOP;
import static com.aether.gateway.core.domain.RequestParameter.TEMPERATURE;
import static com.aether.gateway.core.domain.RequestParameter.TOP_K;
import static com.aether.gateway.core.domain.RequestParameter.TOP_P;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * A request that worked before the gateway carried the penalties,
 * {@code logit_bias}, {@code parallel_tool_calls} and {@code top_k} must
 * not start failing because a provider now receives one of them. So on a
 * hosted provider type, whatever the model is called, only what was
 * always sent is sent, unless the name is on this list with a page that
 * says the model takes the parameter.
 *
 * <p>The list is written out here a second time on purpose: widening a
 * pattern in the adapter has to be a decision made in two places.
 */
class NewlySentParametersTest {

    private static final Set<RequestParameter> OPENAI_FORMAT = EnumSet.of(TEMPERATURE, TOP_P, MAX_TOKENS, STOP, SEED, REASONING_EFFORT);
    private static final Set<RequestParameter> GEMINI = EnumSet.of(TEMPERATURE, TOP_P, TOP_K, MAX_TOKENS, STOP, SEED, REASONING_EFFORT);
    private static final Set<RequestParameter> CLAUDE = EnumSet.of(TEMPERATURE, TOP_P, TOP_K, MAX_TOKENS, STOP, REASONING_EFFORT);

    private static final Map<String, Set<RequestParameter>> ALWAYS_SENT = Map.ofEntries(
            Map.entry("openai", OPENAI_FORMAT), Map.entry("azure-openai", OPENAI_FORMAT), Map.entry("openrouter", OPENAI_FORMAT),
            Map.entry("mistral", OPENAI_FORMAT), Map.entry("deepseek", OPENAI_FORMAT), Map.entry("xai", OPENAI_FORMAT),
            Map.entry("together", OPENAI_FORMAT), Map.entry("groq", OPENAI_FORMAT), Map.entry("cohere", OPENAI_FORMAT),
            Map.entry("gemini", GEMINI), Map.entry("vertex (publisher: google)", GEMINI),
            Map.entry("anthropic", CLAUDE), Map.entry("bedrock", CLAUDE), Map.entry("vertex", CLAUDE),
            Map.entry("bedrock-converse", EnumSet.of(TEMPERATURE, TOP_P, MAX_TOKENS, STOP)));

    private record Allowed(String type, Pattern models, Set<RequestParameter> parameters, String source) {
    }

    private static Allowed allow(String type, String models, String source, RequestParameter... parameters) {
        return new Allowed(type, Pattern.compile(models), Set.of(parameters), source);
    }

    private static final String ANY = "(?s).*";
    private static final String DATE = "(-20\\d\\d-\\d\\d-\\d\\d)?";
    /** Spelled as any of the platforms does; a spelling of another platform still names the same model. */
    private static final String CLAUDE_WITH_PARALLEL_TOOLS = "(([a-z]+\\.)?anthropic\\.)?claude-((fable|mythos)-5(-[12])?|mythos-preview"
            + "|opus-(5(-[56])?|4-[5678])|sonnet-(5(-[56])?|4-6)|haiku-(5-5|4-5))([-@]\\d{8}|@default)?(-v\\d+(:\\d+)?)?";
    private static final String CLAUDE_PARALLEL = "https://platform.claude.com/docs/en/agents-and-tools/tool-use/parallel-tool-use";

    private static final List<Allowed> ALLOWED = List.of(
            allow("openai", "(ft:)?(gpt-4o(-mini)?|gpt-4\\.1(-mini|-nano)?|gpt-4(-turbo)?|gpt-3\\.5-turbo)" + DATE + "(-\\d{4})?(:.*)?",
                    "https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create",
                    FREQUENCY_PENALTY, PRESENCE_PENALTY, LOGIT_BIAS),
            allow("openai", "(ft:)?(gpt-4o(-mini)?|gpt-4\\.1(-mini|-nano)?)" + DATE + "(:.*)?",
                    "https://developers.openai.com/cookbook/examples/gpt4-1_prompting_guide", PARALLEL_TOOL_CALLS),
            allow("openai", "gpt-5(-mini|-nano|\\.[1245]|\\.4-nano|\\.6-(sol|terra|luna))?" + DATE,
                    "https://developers.openai.com/api/docs/guides/function-calling", PARALLEL_TOOL_CALLS),
            allow("azure-openai", "(gpt-4o(-mini)?|gpt-4\\.1(-mini|-nano)?|gpt-4(-turbo)?|gpt-35-turbo)" + DATE + "(-\\d{4})?",
                    "https://learn.microsoft.com/en-us/rest/api/microsoft-foundry/azureopenai/chat",
                    FREQUENCY_PENALTY, PRESENCE_PENALTY, LOGIT_BIAS),
            allow("azure-openai", "(gpt-4o(-mini)?|gpt-5(-mini|-nano|\\.[1245]|\\.4-nano|\\.6-(sol|terra|luna))?)" + DATE,
                    "https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning", PARALLEL_TOOL_CALLS),
            allow("vertex (publisher: google)", "gemini-3\\.1-(pro-preview|flash-lite)",
                    "https://docs.cloud.google.com/vertex-ai/generative-ai/docs/model-reference/inference", FREQUENCY_PENALTY, PRESENCE_PENALTY),
            allow("anthropic", CLAUDE_WITH_PARALLEL_TOOLS, CLAUDE_PARALLEL, PARALLEL_TOOL_CALLS),
            allow("vertex", CLAUDE_WITH_PARALLEL_TOOLS, CLAUDE_PARALLEL, PARALLEL_TOOL_CALLS),
            allow("bedrock", CLAUDE_WITH_PARALLEL_TOOLS, CLAUDE_PARALLEL, PARALLEL_TOOL_CALLS),
            allow("xai", "grok-4\\.([3567](-latest)?|20-0309-(non-)?reasoning)", "https://docs.grok.com/docs/guides/function-calling",
                    PARALLEL_TOOL_CALLS),
            allow("groq", "qwen/qwen3\\.8-27b|minimaxai/minimax-m2\\.7|meta-models/muse-spark-open|llama-3\\.3-70b-versatile|llama-3\\.1-8b-instant",
                    "https://console.groq.com/docs/tool-use/overview", PARALLEL_TOOL_CALLS),
            allow("openrouter", ANY, "https://openrouter.ai/docs/api/reference/overview: a parameter the model does not support is ignored",
                    TOP_K, FREQUENCY_PENALTY, PRESENCE_PENALTY, LOGIT_BIAS, PARALLEL_TOOL_CALLS),
            allow("mistral", ANY, "https://docs.mistral.ai/api/endpoint/chat: listed for the endpoint, without a limit to some models",
                    TOP_K, FREQUENCY_PENALTY, PRESENCE_PENALTY, PARALLEL_TOOL_CALLS),
            allow("together", ANY, "https://docs.together.ai/reference/chat-completions-1: listed for the endpoint, without a limit to some models",
                    TOP_K, FREQUENCY_PENALTY, PRESENCE_PENALTY, LOGIT_BIAS),
            allow("cohere", ANY, "https://docs.cohere.com/reference/chat: listed for the endpoint, without a limit to some models",
                    FREQUENCY_PENALTY, PRESENCE_PENALTY));

    static Stream<String> hostedTypes() {
        return ALWAYS_SENT.keySet().stream().sorted();
    }

    @ParameterizedTest
    @MethodSource("hostedTypes")
    void onlyADocumentedModelIsSentAParameterItWasNotSentBefore(String type) {
        Fixture fixture = fixture(type);

        assertThat(names()).allSatisfy(model -> {
            Set<RequestParameter> permitted = permitted(type, model);
            assertThat(onTheWire(fixture, base(model))).as(type + " " + model).isSubsetOf(permitted);
            assertThat(onTheWire(fixture, base(model).withThinking(new ThinkingConfig(2048)))).as(type + " thinking " + model).isSubsetOf(permitted);
        });
    }

    /** The other way round: a name that only resembles a model with restrictions keeps everything it was sent. */
    @ParameterizedTest
    @MethodSource("hostedTypes")
    void aNameTheProviderDoesNotDocumentLosesNothingItWasSentBefore(String type) {
        Set<RequestParameter> expected = EnumSet.copyOf(ALWAYS_SENT.get(type));
        expected.remove(REASONING_EFFORT);
        if ("deepseek".equals(type)) {
            expected.remove(SEED);
        }

        assertThat(UNDOCUMENTED).allSatisfy(model ->
                assertThat(onTheWire(fixture(type), base(model))).as(type + " " + model).containsAll(expected));
    }

    private static final List<String> UNDOCUMENTED = List.of("prod-chat", "o3x-local", "lmsys/o1-style", "o1ympics", "gpt-oss-20b", "gpt-5x",
            "my-gpt-5", "openai/o3", "models/gemini-3.8-flash", "gemini-flash-latest", "gemini-9-pro", "my-gemini-3.8-flash", "claude-sonnet-latest",
            "claude-opus-9", "my-claude-opus-5", "grok-latest", "grok-9", "chat-latest", "gpt-chat-latest", "x", "\u00fcber-modell", "a/b:c@d");

    private static final List<String> FAMILIES = List.of("gpt-3.5-turbo", "gpt-35-turbo", "gpt-4", "gpt-4-turbo", "gpt-4o", "gpt-4o-mini", "gpt-4.1",
            "gpt-4.1-nano", "gpt-4.5", "gpt-5", "gpt-5-mini", "gpt-5.1", "gpt-5.3", "gpt-5.4", "gpt-5.4-mini", "gpt-5.6-sol", "gpt-6-sol",
            "gpt-6.3-astra", "gpt-7", "gpt", "chatgpt-4o", "chat", "gpt-chat", "o1", "o3", "o4-mini", "o5", "codex-mini", "gemini-2.5-pro",
            "gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-3.1-pro", "gemini-3.1-pro-preview", "gemini-3.1-flash-lite", "gemini-3.5-flash",
            "gemini-3.8-flash", "gemini-4-carbon", "gemini-flash", "gemini-helium", "gemma-3-27b-it", "claude-3-5-sonnet", "claude-opus-4-1",
            "claude-opus-4-5", "claude-sonnet-4-6", "claude-opus-5-6", "claude-haiku-5-5", "claude-opus-9", "claude-v2:1", "claude", "grok-3",
            "grok-4.7", "grok-4.20-0309-reasoning", "grok-4.20-multi-agent-0309", "grok-5", "llama-3.3-70b-versatile", "openai/gpt-oss-120b",
            "qwen/qwen3.8-27b", "mistral-large", "command-a", "amazon.nova-pro-v1:0", "prod", "test-model");
    private static final List<String> PREFIXES = List.of("", "", "", "", "my-", "openai/", "ft:", "models/", "anthropic.", "us.anthropic.", "x");
    private static final List<String> SUFFIXES = List.of("", "", "", "-latest", "-2025-08-07", "-20251101", "@20251101", "@default", "-preview", "-tts", "-chat",
            "-chat-latest", "-search-preview", "-audio-preview", "-0613", "-v1:0", ":my-org::id", "-local", "x", "-prod", " ", "\n");

    private static List<String> names() {
        Random random = new Random(208);
        Stream<String> combined = IntStream.range(0, 250).mapToObj(i -> pick(PREFIXES, random) + pick(FAMILIES, random) + pick(SUFFIXES, random));
        Stream<String> garbage = IntStream.range(0, 40).mapToObj(i -> random.ints(1 + random.nextInt(12), 33, 127)
                .mapToObj(c -> String.valueOf((char) c)).collect(Collectors.joining()));
        return Stream.of(FAMILIES.stream(), UNDOCUMENTED.stream(), combined, garbage).flatMap(names -> names)
                .filter(name -> !name.isBlank()).distinct().toList();
    }

    private static String pick(List<String> values, Random random) {
        return values.get(random.nextInt(values.size()));
    }

    private static Set<RequestParameter> permitted(String type, String model) {
        Set<RequestParameter> permitted = EnumSet.copyOf(ALWAYS_SENT.get(type));
        ALLOWED.stream().filter(row -> row.type().equals(type) && row.models().matcher(model).matches())
                .forEach(row -> permitted.addAll(row.parameters()));
        return permitted;
    }

    /** Each parameter that changes what the provider receives. */
    private static Set<RequestParameter> onTheWire(Fixture fixture, ChatCompletionRequest base) {
        ProviderCall call = new ProviderCall(fixture, base);
        return Arrays.stream(RequestParameter.values())
                .filter(parameter -> parameter != REASONING_EFFORT || base.thinking() == null)
                .filter(call::sends).collect(Collectors.toCollection(() -> EnumSet.noneOf(RequestParameter.class)));
    }

    private record ProviderCall(Fixture fixture, ChatCompletionRequest base, Map<String, String> plain) {

        ProviderCall(Fixture fixture, ChatCompletionRequest base) {
            this(fixture, base, wire(fixture, base));
        }

        boolean sends(RequestParameter parameter) {
            Map<String, String> with = wire(fixture, ParameterContractTest.with(base, parameter));
            return !with.isEmpty() && !with.equals(plain);
        }

        private static Map<String, String> wire(Fixture fixture, ChatCompletionRequest request) {
            var body = WireCapture.chat(fixture, request);
            return body == null ? Map.of() : WireCapture.leaves(body);
        }
    }

    private static ChatCompletionRequest base(String model) {
        return new ChatCompletionRequest(model, List.of(new ChatMessage("user", "hi")), false, null, ParameterContractTest.TOOLS);
    }

    private static Fixture fixture(String type) {
        return UpstreamFailureFixtures.all().stream().filter(fixture -> fixture.type().equals(type)).findFirst().orElseThrow();
    }
}
