package com.aether.gateway.providers.gemini.wire;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * One part of a turn: text, a {@code functionCall} the model made, or a
 * {@code functionResponse} carrying a call's result. {@code thoughtSignature}
 * is Gemini 3's opaque token tying a function call to the model's
 * reasoning; {@code thought} marks a reasoning-summary part, which is not
 * reply text. {@code inlineData} and {@code fileData} carry an image or
 * document, inline as base64 or by URI.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record WireGeminiPart(
        String text,
        WireGeminiFunctionCall functionCall,
        WireGeminiFunctionResponse functionResponse,
        String thoughtSignature,
        Boolean thought,
        WireGeminiInlineData inlineData,
        WireGeminiFileData fileData) {

    public WireGeminiPart(String text) {
        this(text, null, null, null, null, null, null);
    }

    public WireGeminiPart(String text, WireGeminiFunctionCall functionCall, WireGeminiFunctionResponse functionResponse,
                          String thoughtSignature, Boolean thought) {
        this(text, functionCall, functionResponse, thoughtSignature, thought, null, null);
    }

    public static WireGeminiPart inlineData(String mimeType, String data) {
        return new WireGeminiPart(null, null, null, null, null, new WireGeminiInlineData(mimeType, data), null);
    }

    public static WireGeminiPart fileData(String mimeType, String fileUri) {
        return new WireGeminiPart(null, null, null, null, null, null, new WireGeminiFileData(mimeType, fileUri));
    }

    public static WireGeminiPart functionCall(WireGeminiFunctionCall call, String thoughtSignature) {
        return new WireGeminiPart(null, call, null, thoughtSignature, null);
    }

    public static WireGeminiPart functionResponse(WireGeminiFunctionResponse response) {
        return new WireGeminiPart(null, null, response, null, null);
    }
}
