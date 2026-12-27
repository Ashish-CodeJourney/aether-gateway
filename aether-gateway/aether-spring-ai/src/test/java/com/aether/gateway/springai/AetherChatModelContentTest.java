package com.aether.gateway.springai;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.AdvisorParams;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.model.tool.StructuredOutputChatOptions;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.util.MimeType;
import org.springframework.util.MimeTypeUtils;

import java.net.URI;
import java.util.Base64;
import java.util.List;

import static com.aether.gateway.springai.Gateways.chatModelOn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class AetherChatModelContentTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G'};
    private static final String SCHEMA = "{\"type\":\"object\",\"properties\":{\"status\":{\"type\":\"string\"}},\"required\":[\"status\"]}";

    record OrderStatus(String status) {
    }

    @Test
    void anImageInAUserMessageTravelsAsAnInlineAttachment() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("A cat");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));
        UserMessage withImage = UserMessage.builder()
                .text("What is in this picture?")
                .media(new Media(MimeTypeUtils.IMAGE_PNG, new ByteArrayResource(PNG)))
                .build();

        model.call(new Prompt(withImage));

        assertThat(primary.lastRequest().messages().getFirst().content()).isEqualTo("What is in this picture?");
        assertThat(primary.lastRequest().messages().getFirst().attachments()).containsExactly(
                Attachment.inline(Attachment.Kind.IMAGE, "image/png", Base64.getEncoder().encodeToString(PNG)));
    }

    @Test
    void mediaGivenByUrlTravelsAsAUrlAndAPdfAsADocument() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));
        UserMessage withMedia = UserMessage.builder()
                .text("Compare these")
                .media(new Media(MimeTypeUtils.IMAGE_JPEG, URI.create("https://example.com/cat.jpg")),
                        new Media(MimeType.valueOf("application/pdf"), new ByteArrayResource(PNG)))
                .build();

        model.call(new Prompt(withMedia));

        assertThat(primary.lastRequest().messages().getFirst().attachments()).containsExactly(
                Attachment.fromUrl(Attachment.Kind.IMAGE, "https://example.com/cat.jpg"),
                Attachment.inline(Attachment.Kind.DOCUMENT, "application/pdf", Base64.getEncoder().encodeToString(PNG)));
    }

    @Test
    void mediaAetherCannotCarryIsRefusedInsteadOfDropped() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));
        UserMessage withAudio = UserMessage.builder()
                .text("Transcribe this")
                .media(new Media(MimeType.valueOf("audio/mpeg"), new ByteArrayResource(PNG)))
                .build();
        AssistantMessage withImage = AssistantMessage.builder()
                .content("Here is a picture")
                .media(List.of(new Media(MimeTypeUtils.IMAGE_PNG, new ByteArrayResource(PNG))))
                .build();

        assertThatIllegalArgumentException()
                .isThrownBy(() -> model.call(new Prompt(withAudio)))
                .withMessageContaining("audio/mpeg");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> model.call(new Prompt(List.of(new UserMessage("hello"), withImage, new UserMessage("again")))))
                .withMessageContaining("assistant");
        assertThat(primary.callCount()).isZero();
    }

    @Test
    void anOutputSchemaAsksTheProviderForStrictJson() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("{\"status\":\"shipped\"}");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));
        AetherChatOptions options = AetherChatOptions.builder().outputSchema(SCHEMA).build();

        model.call(new Prompt("Where is order 42?", options));

        assertThat(options.getOutputSchema()).isEqualTo(SCHEMA);
        assertThat(primary.lastRequest().responseFormat()).isEqualTo(new ResponseFormat.JsonSchema("response", SCHEMA, true));
    }

    @Test
    void aResponseFormatCanAskForAnyJsonObject() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("{}");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));
        AetherChatOptions options = AetherChatOptions.builder().responseFormat(new ResponseFormat.JsonObject()).build();

        model.call(new Prompt("Answer in JSON", options));

        assertThat(options.getOutputSchema()).isNull();
        assertThat(primary.lastRequest().responseFormat()).isEqualTo(new ResponseFormat.JsonObject());
    }

    @Test
    void withoutAResponseFormatTheProviderIsAskedForText() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");

        chatModelOn(AetherTestGateway.of(primary)).call(new Prompt("hello"));

        assertThat(primary.lastRequest().responseFormat()).isEqualTo(ResponseFormat.TEXT);
    }

    @Test
    void aPortableOutputSchemaIsLaidOverTheModelsDefaults() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("{\"status\":\"shipped\"}");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        model.call(new Prompt("Where is order 42?", StructuredOutputChatOptions.builder().outputSchema(SCHEMA).build()));

        assertThat(primary.lastRequest().responseFormat()).isEqualTo(new ResponseFormat.JsonSchema("response", SCHEMA, true));
    }

    @Test
    void chatClientsNativeStructuredOutputUsesTheResponseFormat() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("{\"status\":\"shipped\"}");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        OrderStatus status = ChatClient.create(model).prompt()
                .advisors(AdvisorParams.ENABLE_NATIVE_STRUCTURED_OUTPUT)
                .user("Where is order 42?")
                .call()
                .entity(OrderStatus.class);

        assertThat(status).isEqualTo(new OrderStatus("shipped"));
        assertThat(primary.lastRequest().responseFormat()).isInstanceOfSatisfying(ResponseFormat.JsonSchema.class, format -> {
            assertThat(format.strict()).isTrue();
            assertThat(format.schemaJson()).contains("\"status\"");
        });
        assertThat(primary.lastRequest().messages().getLast().content()).isEqualTo("Where is order 42?");
    }
}
