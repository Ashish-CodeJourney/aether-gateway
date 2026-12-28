package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.providers.UpstreamFailureFixtures.Fixture;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ParameterContractTest} covers the provider types. These rows
 * name models, what is sent to each, and the page that says so. Each
 * parameter is asked for on its own: one in "sent" has to change what the
 * provider receives, one in "ignored" must not, and has to be reported.
 *
 * <p>On a hosted provider a parameter the gateway did not always send
 * goes only to a model documented as taking it. Any other name gets what
 * it always got; {@link NewlySentParametersTest} holds that for names
 * nobody thought of.
 */
class ModelParameterRulesTest {

    private static final Map<String, String> SOURCES = Map.ofEntries(
            Map.entry("openai-chat", "https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create"),
            Map.entry("openai-tools", "https://developers.openai.com/api/docs/guides/function-calling"),
            Map.entry("openai-4.1", "https://developers.openai.com/cookbook/examples/gpt4-1_prompting_guide"),
            Map.entry("openai-chat-latest", "https://developers.openai.com/api/docs/models/chat-latest"),
            Map.entry("azure-reasoning", "https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning"),
            Map.entry("azure-models", "https://learn.microsoft.com/en-us/azure/foundry/foundry-models/concepts/models-sold-directly-by-azure"),
            Map.entry("azure-chat", "https://learn.microsoft.com/en-us/rest/api/microsoft-foundry/azureopenai/chat"),
            Map.entry("gemini-redirects", "https://aistudio.google.com/docs/deprecations"),
            Map.entry("gemini-3.6", "https://aistudio.google.com/docs/whats-new-gemini-3.6"),
            Map.entry("firebase", "https://firebase.google.com/docs/ai-logic/model-parameters"),
            Map.entry("vertex-inference", "https://docs.cloud.google.com/vertex-ai/generative-ai/docs/model-reference/inference"),
            Map.entry("vertex-2.5", "https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/gemini/2-5-flash"),
            Map.entry("vertex-3.1", "https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/gemini/3-1-pro"),
            Map.entry("vertex-3.5", "https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/gemini/3-5-flash"),
            Map.entry("vertex-3.5-lite", "https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/gemini/3-5-flash-lite"),
            Map.entry("claude", "https://platform.claude.com/docs/en/build-with-claude/thinking/reference/configuration"),
            Map.entry("claude-parallel", "https://platform.claude.com/docs/en/agents-and-tools/tool-use/parallel-tool-use"),
            Map.entry("grok", "https://docs.grok.com/docs/guides/reasoning"),
            Map.entry("grok-tools", "https://docs.grok.com/docs/guides/function-calling"),
            Map.entry("groq-tools", "https://console.groq.com/docs/tool-use/overview"),
            Map.entry("as-before", "same as before these parameters were carried; the provider documents nothing for this name"),
            Map.entry("own-server", "the operator chose the server, so its API's general mapping applies whatever the model is called"));

    private static final String RULES = """
            types | model | thinking | sent | ignored | source
            openai,azure-openai | o1 | no | seed stop max_tokens | parallel_tool_calls temperature top_p frequency_penalty presence_penalty logit_bias | azure-reasoning
            openai,azure-openai | o3 | no | seed | parallel_tool_calls temperature top_p frequency_penalty presence_penalty logit_bias | azure-reasoning
            openai,azure-openai | o3-mini-2025-01-31 | yes | seed | parallel_tool_calls temperature top_p frequency_penalty logit_bias | azure-reasoning
            openai,azure-openai | o4-mini | no | seed | parallel_tool_calls temperature top_p presence_penalty logit_bias | azure-reasoning
            openai | ft:o4-mini-2025-04-16:my-org::abc123 | no | seed | parallel_tool_calls temperature frequency_penalty | azure-reasoning
            openai,azure-openai | codex-mini | no | seed | parallel_tool_calls temperature frequency_penalty | azure-reasoning
            openai | gpt-5 | no | parallel_tool_calls | frequency_penalty | openai-tools
            openai,azure-openai | gpt-5 | no | parallel_tool_calls seed | temperature top_p frequency_penalty presence_penalty logit_bias | azure-reasoning
            openai,azure-openai | gpt-5-nano-2025-08-07 | yes | parallel_tool_calls | temperature top_p frequency_penalty | azure-reasoning
            openai,azure-openai | gpt-5.1 | no | parallel_tool_calls temperature top_p | frequency_penalty presence_penalty logit_bias | azure-reasoning
            openai,azure-openai | gpt-5.4 | yes | parallel_tool_calls | temperature top_p frequency_penalty | azure-reasoning
            openai,azure-openai | gpt-5.4-mini | no | temperature | parallel_tool_calls frequency_penalty | azure-reasoning
            openai,azure-openai | gpt-5.4-nano | no | parallel_tool_calls temperature | frequency_penalty | azure-reasoning
            openai,azure-openai | gpt-5.6-sol | no | parallel_tool_calls temperature | frequency_penalty | azure-reasoning
            openai,azure-openai | gpt-6-sol | yes | seed | parallel_tool_calls temperature top_p frequency_penalty presence_penalty logit_bias | azure-reasoning
            openai,azure-openai | gpt-6-astra | yes | temperature top_p | parallel_tool_calls frequency_penalty presence_penalty logit_bias | azure-reasoning
            openai | chat-latest | yes | temperature top_p seed | parallel_tool_calls frequency_penalty presence_penalty logit_bias | openai-chat-latest
            azure-openai | gpt-chat-latest | yes | temperature top_p seed | parallel_tool_calls frequency_penalty presence_penalty logit_bias | as-before
            openai,azure-openai | gpt-5-chat-latest | no | temperature top_p | parallel_tool_calls frequency_penalty logit_bias | as-before
            openai,azure-openai | gpt-7 | yes | temperature top_p seed | parallel_tool_calls frequency_penalty presence_penalty logit_bias | as-before
            openai,azure-openai | chatgpt-4o-latest | no | temperature | parallel_tool_calls frequency_penalty presence_penalty logit_bias | as-before
            openai,azure-openai | gpt-4o-search-preview | no | temperature | parallel_tool_calls frequency_penalty presence_penalty logit_bias | as-before
            openai,azure-openai | prod-chat | yes | temperature top_p stop seed max_tokens | parallel_tool_calls frequency_penalty presence_penalty logit_bias top_k | as-before
            openai | gpt-4o | no | parallel_tool_calls temperature top_p frequency_penalty presence_penalty logit_bias | top_k | openai-chat
            azure-openai | gpt-4o | no | parallel_tool_calls | top_k | azure-models
            azure-openai | gpt-4o | no | frequency_penalty presence_penalty logit_bias | top_k | azure-chat
            openai | gpt-4o-mini-2024-07-18 | no | parallel_tool_calls frequency_penalty logit_bias | top_k | openai-chat
            openai | ft:gpt-4o-mini-2024-07-18:my-org::abc123 | no | parallel_tool_calls frequency_penalty logit_bias | top_k | openai-chat
            openai | gpt-4.1 | no | parallel_tool_calls | top_k | openai-4.1
            openai | gpt-4.1-nano-2025-04-14 | no | parallel_tool_calls | top_k | openai-tools
            openai | gpt-4.1-mini | no | frequency_penalty presence_penalty logit_bias | top_k | openai-chat
            azure-openai | gpt-4.1 | no | frequency_penalty logit_bias | parallel_tool_calls | azure-chat
            openai | gpt-3.5-turbo | no | temperature frequency_penalty logit_bias | parallel_tool_calls | openai-chat
            azure-openai | gpt-35-turbo | no | temperature frequency_penalty logit_bias | parallel_tool_calls | azure-chat
            openai-compatible | o3x-local | yes | temperature top_p parallel_tool_calls frequency_penalty logit_bias | top_k | own-server
            openai-compatible | lmsys/o1-style | no | temperature top_p parallel_tool_calls frequency_penalty logit_bias | top_k | own-server
            openai-compatible | gpt-oss-20b | no | temperature top_p parallel_tool_calls frequency_penalty logit_bias | top_k | own-server
            openai,azure-openai | o3x-local | yes | temperature top_p | parallel_tool_calls frequency_penalty | as-before
            openai,azure-openai | lmsys/o1-style | no | temperature top_p | parallel_tool_calls frequency_penalty | as-before
            gemini | gemini-2.5-pro | no | seed max_tokens stop | temperature top_p top_k frequency_penalty presence_penalty | gemini-redirects
            gemini | gemini-2.5-flash | no | seed max_tokens stop | temperature top_p top_k frequency_penalty presence_penalty | gemini-redirects
            gemini | gemini-2.5-flash-lite | no | temperature top_p top_k seed | frequency_penalty presence_penalty | gemini-redirects
            gemini | gemini-3.5-flash | no | seed | temperature top_p top_k frequency_penalty presence_penalty | gemini-redirects
            gemini | gemini-3.7-flash | no | seed | temperature top_p top_k frequency_penalty presence_penalty | gemini-redirects
            gemini | gemini-4-argon | no | seed | temperature top_p top_k frequency_penalty presence_penalty | gemini-redirects
            gemini | gemini-3.5-flash-lite | no | seed | temperature top_p top_k | gemini-3.6
            gemini | gemini-3.6-flash | no | seed | temperature top_p top_k frequency_penalty presence_penalty | gemini-3.6
            gemini | gemini-4-carbon | no | seed | temperature top_p top_k frequency_penalty presence_penalty | firebase
            gemini | gemini-3.8-flash-tts | no | seed | temperature top_p top_k frequency_penalty presence_penalty | firebase
            gemini | gemini-3.1-pro-preview | no | temperature top_p top_k | frequency_penalty presence_penalty | as-before
            gemini,vertex (publisher: google) | gemini-flash-latest | no | temperature top_p top_k seed | frequency_penalty presence_penalty | as-before
            gemini,vertex (publisher: google) | gemini-9-flash | no | temperature top_p top_k seed | frequency_penalty presence_penalty | as-before
            gemini | gemma-3-27b-it | no | temperature top_p top_k | frequency_penalty presence_penalty logit_bias | as-before
            vertex (publisher: google) | gemini-2.5-flash | no | seed temperature top_p | top_k frequency_penalty presence_penalty | vertex-2.5
            vertex (publisher: google) | gemini-3.1-pro-preview | no | seed temperature top_p | top_k | vertex-3.1
            vertex (publisher: google) | gemini-3.1-pro-preview | no | frequency_penalty presence_penalty | logit_bias | vertex-inference
            vertex (publisher: google) | gemini-3.1-flash-lite | no | frequency_penalty presence_penalty | logit_bias | vertex-inference
            vertex (publisher: google) | gemini-3.5-flash | no | seed temperature top_p | top_k frequency_penalty presence_penalty | vertex-3.5
            vertex (publisher: google) | gemini-3.5-flash-lite | no | seed max_tokens stop | temperature top_p top_k frequency_penalty presence_penalty | vertex-3.5-lite
            vertex (publisher: google) | gemini-3.6-flash | no | seed | temperature top_p top_k frequency_penalty presence_penalty | vertex-inference
            anthropic,bedrock,vertex | claude-haiku-4-5 | yes | max_tokens | temperature top_p top_k | claude
            anthropic,bedrock,vertex | claude-opus-4-7 | no | stop | temperature top_p top_k | claude
            anthropic,bedrock,vertex | claude-opus-5-6 | no | stop | temperature top_p top_k | claude
            anthropic,bedrock,vertex | claude-mythos-preview | no | stop | temperature top_p top_k | claude
            anthropic,bedrock,vertex | claude-opus-5-6 | no | parallel_tool_calls | seed | claude-parallel
            anthropic,bedrock,vertex | claude-opus-4-5-20251101 | no | parallel_tool_calls | seed | claude-parallel
            bedrock | us.anthropic.claude-sonnet-4-6-v1:0 | no | parallel_tool_calls | seed | claude-parallel
            vertex | claude-opus-5-6@default | no | parallel_tool_calls | temperature | claude-parallel
            vertex | claude-haiku-4-5@20251001 | no | parallel_tool_calls | seed | claude-parallel
            anthropic,bedrock,vertex | claude-3-5-sonnet-latest | no | temperature top_p top_k | seed parallel_tool_calls | as-before
            anthropic,bedrock,vertex | claude-opus-4-1 | yes | top_p | temperature top_k parallel_tool_calls | as-before
            anthropic,bedrock,vertex | claude-opus-4-1 | no | temperature top_p top_k | seed parallel_tool_calls | as-before
            anthropic,bedrock,vertex | claude-sonnet-latest | no | temperature top_p top_k | seed parallel_tool_calls | as-before
            anthropic,bedrock,vertex | claude-opus-9 | no | temperature top_p top_k | seed parallel_tool_calls | as-before
            bedrock | anthropic.claude-v2:1 | no | temperature top_p top_k | seed parallel_tool_calls | as-before
            bedrock-converse | anthropic.claude-opus-5-5-v1:0 | no | stop | temperature top_p | claude
            bedrock-converse | amazon.nova-pro-v1:0 | no | temperature top_p stop | top_k parallel_tool_calls | as-before
            xai | grok-4.7 | no | temperature seed | stop frequency_penalty presence_penalty | grok
            xai | grok-4.7 | no | parallel_tool_calls | frequency_penalty | grok-tools
            xai | grok-4.20-0309-non-reasoning | no | stop temperature parallel_tool_calls | frequency_penalty | grok
            xai | grok-3-mini | no | temperature stop | parallel_tool_calls frequency_penalty | as-before
            xai | grok-5 | no | temperature stop | parallel_tool_calls frequency_penalty | as-before
            groq | openai/gpt-oss-120b | no | temperature seed | parallel_tool_calls | groq-tools
            groq | llama-3.3-70b-versatile | no | parallel_tool_calls temperature | frequency_penalty | groq-tools
            groq | some-new-model | no | temperature seed stop | parallel_tool_calls frequency_penalty | as-before
            """;

    private record Rule(String type, String model, boolean thinking, Set<RequestParameter> sent, Set<RequestParameter> ignored, String source) {

        ChatCompletionRequest base() {
            ChatCompletionRequest request = new ChatCompletionRequest(model, List.of(new ChatMessage("user", "hi")), false, null,
                    ParameterContractTest.TOOLS);
            return thinking ? request.withThinking(new ThinkingConfig(2048)) : request;
        }
    }

    @TestFactory
    Stream<DynamicTest> everyModelIsSentWhatItsProviderDocumentsAndNothingElse() {
        return rules().flatMap(rule -> Stream.concat(
                rule.sent().stream().map(parameter -> DynamicTest.dynamicTest(name(rule, parameter, "sent"), () -> {
                    assertThat(changesTheWire(rule, parameter)).isTrue();
                    assertThat(reported(rule, parameter)).isEmpty();
                })),
                rule.ignored().stream().map(parameter -> DynamicTest.dynamicTest(name(rule, parameter, "ignored"), () -> {
                    assertThat(changesTheWire(rule, parameter)).isFalse();
                    assertThat(reported(rule, parameter)).containsExactly(parameter);
                }))));
    }

    @Test
    void everyRuleNamesItsSource() {
        assertThat(rules()).allSatisfy(rule -> assertThat(SOURCES).containsKey(rule.source()));
    }

    private static String name(Rule rule, RequestParameter parameter, String expected) {
        return rule.type() + " " + rule.model() + (rule.thinking() ? " thinking" : "") + ": " + parameter.wireName() + " " + expected
                + " (" + SOURCES.get(rule.source()) + ")";
    }

    private static boolean changesTheWire(Rule rule, RequestParameter parameter) {
        Fixture fixture = fixture(rule.type());
        return !WireCapture.leaves(WireCapture.chat(fixture, ParameterContractTest.with(rule.base(), parameter)))
                .equals(WireCapture.leaves(WireCapture.chat(fixture, rule.base())));
    }

    private static Set<RequestParameter> reported(Rule rule, RequestParameter parameter) {
        return WireCapture.adapter(fixture(rule.type()), "http://unused.test")
                .ignoredParameters(ParameterContractTest.with(rule.base(), parameter));
    }

    private static Fixture fixture(String type) {
        return UpstreamFailureFixtures.all().stream().filter(fixture -> fixture.type().equals(type)).findFirst().orElseThrow();
    }

    private static Stream<Rule> rules() {
        return RULES.lines().skip(1).map(line -> Arrays.stream(line.split("\\|")).map(String::strip).toList())
                .flatMap(cells -> Arrays.stream(cells.getFirst().split(",")).map(type -> new Rule(
                        type, cells.get(1), "yes".equals(cells.get(2)), parameters(cells.get(3)), parameters(cells.get(4)), cells.get(5))));
    }

    private static Set<RequestParameter> parameters(String names) {
        return Arrays.stream(names.split(" ")).map(name -> RequestParameter.named(name).orElseThrow()).collect(Collectors.toSet());
    }
}
