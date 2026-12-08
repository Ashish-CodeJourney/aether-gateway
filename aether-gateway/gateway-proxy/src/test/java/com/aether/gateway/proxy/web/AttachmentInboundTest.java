package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.proxy.web.anthropic.AnthropicRequestTranslation;
import com.aether.gateway.proxy.web.responses.ResponsesRequestTranslation;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Image and document parts arrive in each client dialect and reach the domain as the same attachments. */
class AttachmentInboundTest {

    private static final JsonMapper SNAKE = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ChatCompletionDtoMapper MAPPER = new ChatCompletionDtoMapper();

    private static final Attachment PNG = Attachment.inline(Attachment.Kind.IMAGE, "image/png", "iVBORw0KGgo=");
    private static final Attachment CAT_URL = Attachment.fromUrl(Attachment.Kind.IMAGE, "https://example.com/cat.jpg");
    private static final Attachment PDF = Attachment.inline(Attachment.Kind.DOCUMENT, "application/pdf", "JVBERi0xLjQ=");

    private static ChatMessage onlyMessage(ChatCompletionRequest request) {
        assertThat(request.messages()).hasSize(1);
        return request.messages().getFirst();
    }

    @Test
    void chatCompletionsImageUrlAndFilePartsBecomeAttachments() {
        ChatCompletionRequest request = MAPPER.toDomain(SNAKE.readValue("""
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"text","text":"compare these"},
                  {"type":"image_url","image_url":{"url":"data:image/png;base64,iVBORw0KGgo="}},
                  {"type":"image_url","image_url":{"url":"https://example.com/cat.jpg","detail":"high"}},
                  {"type":"file","file":{"filename":"r.pdf","file_data":"data:application/pdf;base64,JVBERi0xLjQ="}}
                ]}]}
                """, ChatCompletionRequestDto.class));

        ChatMessage message = onlyMessage(request);
        assertThat(message.content()).isEqualTo("compare these");
        assertThat(message.attachments()).containsExactly(PNG, CAT_URL, PDF);
    }

    @Test
    void anthropicImageAndDocumentBlocksBecomeAttachments() {
        ChatCompletionRequest request = MAPPER.toDomain(AnthropicRequestTranslation.toChatRequest(JSON.readTree("""
                {"model":"m","max_tokens":10,"messages":[{"role":"user","content":[
                  {"type":"image","source":{"type":"base64","media_type":"image/png","data":"iVBORw0KGgo="}},
                  {"type":"image","source":{"type":"url","url":"https://example.com/cat.jpg"}},
                  {"type":"document","source":{"type":"base64","media_type":"application/pdf","data":"JVBERi0xLjQ="}},
                  {"type":"text","text":"compare these"}
                ]}]}
                """)));

        ChatMessage message = onlyMessage(request);
        assertThat(message.content()).isEqualTo("compare these");
        assertThat(message.attachments()).containsExactly(PNG, CAT_URL, PDF);
    }

    @Test
    void anAnthropicImageOnlyTurnIsKept() {
        ChatCompletionRequest request = MAPPER.toDomain(AnthropicRequestTranslation.toChatRequest(JSON.readTree("""
                {"model":"m","max_tokens":10,"messages":[{"role":"user","content":[
                  {"type":"image","source":{"type":"base64","media_type":"image/png","data":"iVBORw0KGgo="}}
                ]}]}
                """)));

        ChatMessage message = onlyMessage(request);
        assertThat(message.content()).isEmpty();
        assertThat(message.attachments()).containsExactly(PNG);
    }

    @Test
    void responsesInputImageAndInputFilePartsBecomeAttachments() {
        ChatCompletionRequest request = MAPPER.toDomain(ResponsesRequestTranslation.toChatRequest(JSON.readTree("""
                {"model":"m","input":[{"role":"user","content":[
                  {"type":"input_text","text":"compare these"},
                  {"type":"input_image","image_url":"data:image/png;base64,iVBORw0KGgo="},
                  {"type":"input_image","image_url":"https://example.com/cat.jpg"},
                  {"type":"input_file","filename":"r.pdf","file_data":"data:application/pdf;base64,JVBERi0xLjQ="}
                ]}]}
                """)));

        ChatMessage message = onlyMessage(request);
        assertThat(message.content()).isEqualTo("compare these");
        assertThat(message.attachments()).containsExactly(PNG, CAT_URL, PDF);
    }

    @Test
    void attachmentsAreNeverEchoedBackInResponseMessages() {
        String json = SNAKE.writeValueAsString(new ChatMessageDto("assistant", "a cat"));

        assertThat(json).doesNotContain("attachments");
    }
}
