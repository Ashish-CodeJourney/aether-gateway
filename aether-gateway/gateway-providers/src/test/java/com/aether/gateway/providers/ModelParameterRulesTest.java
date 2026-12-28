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
 * {@link ParameterContractTest} asks with a model no provider knows. These
 * rows name real models whose provider documents something else for them,
 * and the page that says so. Each parameter is asked for on its own: one
 * in "sent" has to change what the provider receives, one in "ignored"
 * must not, and has to be reported.
 *
 * <p>A model gets a parameter it is not known to reject only when a page
 * documents support for it. An alias without a version, and a version
 * newer than any listed, get the newest rule of their family.
 */
class ModelParameterRulesTest {

    private static final Map<String, String> SOURCES = Map.ofEntries(
            Map.entry("azure-reasoning", "https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning"),
            Map.entry("azure-models", "https://learn.microsoft.com/en-us/azure/foundry/foundry-models/concepts/models-sold-directly-by-azure"),
            Map.entry("openai-tools", "https://developers.openai.com/api/docs/guides/function-calling"),
            Map.entry("openai-4.1", "https://developers.openai.com/cookbook/examples/gpt4-1_prompting_guide"),
            Map.entry("openai-chat", "https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create"),
            Map.entry("gemini-3.6", "https://aistudio.google.com/docs/whats-new-gemini-3.6"),
            Map.entry("vertex-3.5-lite", "https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/gemini/3-5-flash-lite"),
            Map.entry("vertex-3.5", "https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/gemini/3-5-flash"),
            Map.entry("vertex-2.5", "https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/gemini/2-5-flash"),
            Map.entry("vertex-3.1", "https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/gemini/3-1-pro"),
            Map.entry("vertex-inference", "https://docs.cloud.google.com/vertex-ai/generative-ai/docs/model-reference/inference"),
            Map.entry("firebase", "https://firebase.google.com/docs/ai-logic/model-parameters"),
            Map.entry("claude", "https://platform.claude.com/docs/en/build-with-claude/thinking/reference/configuration"),
            Map.entry("grok", "https://docs.grok.com/docs/guides/reasoning"),
            Map.entry("groq-tools", "https://console.groq.com/docs/tool-use/overview"),
            Map.entry("newest", "the newest rule of the family, for a name that gives no version or one not known yet"),
            Map.entry("general", "a name outside every known family keeps the provider's general mapping"));

    private static final String RULES = """
            types | model | thinking | sent | ignored | source
            openai,openai-compatible,azure-openai | o1 | no | seed stop max_tokens | parallel_tool_calls temperature top_p frequency_penalty presence_penalty logit_bias | azure-reasoning
            openai,openai-compatible,azure-openai | o3 | no | seed | parallel_tool_calls temperature top_p frequency_penalty presence_penalty logit_bias | azure-reasoning
            openai,openai-compatible,azure-openai | o3-mini-2025-01-31 | yes | seed | parallel_tool_calls temperature top_p frequency_penalty logit_bias | azure-reasoning
            openai,openai-compatible,azure-openai | o4-mini | no | seed | parallel_tool_calls temperature top_p presence_penalty logit_bias | azure-reasoning
            openai | ft:o4-mini-2025-04-16:my-org::abc123 | no | seed | parallel_tool_calls temperature frequency_penalty | azure-reasoning
            openai,azure-openai | codex-mini | no | seed | parallel_tool_calls temperature frequency_penalty | azure-reasoning
            openai,azure-openai | gpt-5 | no | parallel_tool_calls seed | temperature top_p frequency_penalty presence_penalty logit_bias | azure-reasoning
            openai,azure-openai | gpt-5-nano-2025-08-07 | yes | parallel_tool_calls | temperature top_p frequency_penalty | azure-reasoning
            openai,azure-openai | gpt-5.1 | no | parallel_tool_calls temperature top_p | frequency_penalty presence_penalty logit_bias | azure-reasoning
            openai,azure-openai | gpt-5.1-codex-mini | no | temperature | parallel_tool_calls frequency_penalty | azure-reasoning
            openai,azure-openai | gpt-5.1-chat | no | parallel_tool_calls temperature | frequency_penalty presence_penalty logit_bias | azure-reasoning
            openai,azure-openai | gpt-5.4 | yes | parallel_tool_calls | temperature top_p frequency_penalty | azure-reasoning
            openai,openai-compatible,azure-openai | gpt-5.4-mini | no | temperature | parallel_tool_calls frequency_penalty | azure-reasoning
            openai,azure-openai | gpt-5.4-mini-2026-03-17 | no | temperature | parallel_tool_calls | azure-reasoning
            openai,azure-openai | gpt-5.4-nano | no | parallel_tool_calls temperature | frequency_penalty | azure-reasoning
            openai,azure-openai | gpt-5.6-sol | no | parallel_tool_calls temperature | frequency_penalty | azure-reasoning
            openai,azure-openai | gpt-5-chat-latest | no | temperature top_p | parallel_tool_calls frequency_penalty logit_bias | azure-models
            openai,azure-openai | gpt-6-sol | no | temperature top_p | parallel_tool_calls frequency_penalty presence_penalty logit_bias | azure-reasoning
            openai,azure-openai | gpt-6-astra | yes | temperature top_p | parallel_tool_calls frequency_penalty presence_penalty logit_bias | azure-reasoning
            openai,azure-openai | gpt-6.2-sol | yes | seed | parallel_tool_calls temperature top_p frequency_penalty | azure-reasoning
            openai,azure-openai | gpt-7 | yes | seed | parallel_tool_calls temperature top_p frequency_penalty presence_penalty logit_bias | newest
            openai,azure-openai | gpt-5.9 | no | temperature | parallel_tool_calls frequency_penalty logit_bias | newest
            openai,azure-openai | gpt-chat-latest | yes | seed | parallel_tool_calls temperature frequency_penalty logit_bias | newest
            openai,azure-openai | chatgpt-4o-latest | no | temperature | parallel_tool_calls frequency_penalty presence_penalty logit_bias | newest
            openai,azure-openai | gpt-4o | no | parallel_tool_calls temperature top_p frequency_penalty presence_penalty logit_bias | top_k | azure-models
            openai,azure-openai | gpt-4o-mini-2024-07-18 | no | parallel_tool_calls frequency_penalty logit_bias | top_k | azure-models
            openai | ft:gpt-4o-mini-2024-07-18:my-org::abc123 | no | parallel_tool_calls frequency_penalty logit_bias | top_k | azure-models
            openai,azure-openai | gpt-4.1 | no | parallel_tool_calls frequency_penalty logit_bias | top_k | openai-4.1
            openai,azure-openai | gpt-4.1-nano-2025-04-14 | no | parallel_tool_calls frequency_penalty | top_k | openai-tools
            openai,azure-openai | gpt-3.5-turbo | no | temperature frequency_penalty logit_bias | parallel_tool_calls | openai-chat
            azure-openai | gpt-35-turbo | no | temperature frequency_penalty logit_bias | parallel_tool_calls | openai-chat
            openai | gpt-4o-search-preview | no | temperature | parallel_tool_calls frequency_penalty presence_penalty logit_bias | openai-chat
            openai,openai-compatible | gpt-oss-20b | no | parallel_tool_calls temperature frequency_penalty logit_bias | top_k | general
            openai-compatible,azure-openai | my-deployment | yes | parallel_tool_calls temperature frequency_penalty logit_bias | top_k | general
            gemini,vertex (publisher: google) | gemini-2.5-flash | no | temperature top_p frequency_penalty presence_penalty | logit_bias | vertex-inference
            gemini | gemini-2.5-flash | no | top_k | logit_bias | vertex-inference
            vertex (publisher: google) | gemini-2.5-flash | no | seed | top_k | vertex-2.5
            vertex (publisher: google) | gemini-3.1-pro-preview | no | seed | top_k | vertex-3.1
            gemini,vertex (publisher: google) | gemini-3.1-pro-preview | no | temperature top_p frequency_penalty presence_penalty | logit_bias | vertex-inference
            gemini | gemini-3.5-flash | no | seed | temperature top_p top_k frequency_penalty presence_penalty | gemini-3.6
            vertex (publisher: google) | gemini-3.5-flash | no | seed temperature top_p | top_k frequency_penalty presence_penalty | vertex-3.5
            gemini,vertex (publisher: google) | gemini-3.5-flash-lite | no | seed max_tokens stop | temperature top_p top_k frequency_penalty presence_penalty | vertex-3.5-lite
            gemini,vertex (publisher: google) | gemini-3.6-flash | no | seed | temperature top_p top_k frequency_penalty presence_penalty | gemini-3.6
            gemini,vertex (publisher: google) | gemini-4-carbon | no | seed | temperature top_p top_k frequency_penalty presence_penalty | firebase
            gemini,vertex (publisher: google) | gemini-flash-latest | no | seed | temperature top_p top_k frequency_penalty presence_penalty | newest
            gemini,vertex (publisher: google) | gemini-9-flash | no | seed | temperature top_p top_k frequency_penalty presence_penalty | newest
            gemini,vertex (publisher: google) | gemini-2.5-flash-image | no | temperature | frequency_penalty presence_penalty | firebase
            gemini,vertex (publisher: google) | gemini-2.5-flash-preview-tts | no | seed | temperature top_p top_k frequency_penalty presence_penalty | firebase
            gemini | gemma-3-27b-it | no | temperature top_k frequency_penalty | logit_bias | general
            anthropic,bedrock,vertex | claude-3-5-sonnet-latest | no | temperature top_p top_k | seed | claude
            anthropic,bedrock,vertex | claude-opus-4-1 | no | temperature top_p top_k | seed | claude
            anthropic,bedrock,vertex | claude-haiku-4-5 | yes | max_tokens | temperature top_p top_k | claude
            anthropic,bedrock,vertex | claude-opus-4-7 | no | stop parallel_tool_calls | temperature top_p top_k | claude
            anthropic,bedrock,vertex | claude-opus-5-6 | no | stop | temperature top_p top_k | claude
            anthropic,bedrock,vertex | claude-mythos-preview | no | stop | temperature top_p top_k | claude
            anthropic,bedrock,vertex | claude-sonnet-latest | no | stop | temperature top_p top_k | newest
            anthropic,bedrock,vertex | claude-opus-9 | no | stop | temperature top_p top_k | newest
            bedrock | anthropic.claude-v2:1 | no | temperature top_p top_k | seed | claude
            bedrock-converse | anthropic.claude-opus-5-5-v1:0 | no | stop | temperature top_p | claude
            bedrock-converse | amazon.nova-pro-v1:0 | no | temperature top_p stop | top_k | general
            xai | grok-4.7 | no | temperature seed parallel_tool_calls | stop frequency_penalty presence_penalty | grok
            xai | grok-3-mini | no | temperature | stop | grok
            xai | grok-4.20-non-reasoning | no | stop temperature | frequency_penalty | grok
            xai | grok-3 | no | stop | presence_penalty | grok
            xai | grok-latest | no | temperature | stop frequency_penalty | newest
            groq | openai/gpt-oss-120b | no | temperature seed | parallel_tool_calls | groq-tools
            groq | llama-3.3-70b-versatile | no | parallel_tool_calls temperature | frequency_penalty | groq-tools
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
