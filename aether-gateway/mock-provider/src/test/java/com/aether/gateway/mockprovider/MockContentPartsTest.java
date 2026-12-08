package com.aether.gateway.mockprovider;

import com.aether.gateway.mockprovider.web.ChatMessageDto;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class MockContentPartsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void anArrayOfContentPartsFlattensToTextAndCountsTheImageAndFileParts() {
        ChatMessageDto message = JSON.readValue("""
                {"role":"user","content":[
                  {"type":"text","text":"what "},{"type":"text","text":"is this?"},
                  {"type":"image_url","image_url":{"url":"data:image/png;base64,AAAA"}},
                  {"type":"file","file":{"file_data":"data:application/pdf;base64,AAAA"}}]}
                """, ChatMessageDto.class);

        assertThat(message.content()).isEqualTo("what is this?");
        assertThat(message.attachmentCount()).isEqualTo(2);
    }

    @Test
    void aPlainStringContentHasNoAttachments() {
        ChatMessageDto message = JSON.readValue("{\"role\":\"user\",\"content\":\"hi\"}", ChatMessageDto.class);

        assertThat(message.content()).isEqualTo("hi");
        assertThat(message.attachmentCount()).isZero();
    }

    @Test
    void theReplyNamesHowManyAttachmentsTheLastTurnCarried() {
        assertThat(MockToolCalling.replyToAttachments("mock", 2)).isEqualTo("Mock response for model mock seeing 2 attachment(s)");
    }
}
