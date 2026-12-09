package com.aether.gateway.proxy.web.mcp;

import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.domain.pii.PiiRedactor;
import com.aether.gateway.core.domain.pii.Redaction;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

final class McpPiiScreen {

    record Screened(byte[] body, Map<PiiCategory, Long> detections) {
        boolean found() {
            return !detections.isEmpty();
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DATA = "data:";

    private McpPiiScreen() {
    }

    static Screened request(byte[] body, PiiPolicy policy) {
        return readTree(new String(body, StandardCharsets.UTF_8))
                .filter(node -> node.isObject() && node.path("params").isObject() && node.path("params").has("arguments"))
                .map(node -> {
                    ObjectNode copy = (ObjectNode) node.deepCopy();
                    ObjectNode params = (ObjectNode) copy.get("params");
                    var redacted = redactTree(params.get("arguments"), policy);
                    params.set("arguments", redacted.node());
                    return new Screened(JSON.writeValueAsString(copy).getBytes(StandardCharsets.UTF_8), redacted.detections());
                })
                .orElse(new Screened(body, Map.of()));
    }

    static Screened response(byte[] body, boolean sse, PiiPolicy policy) {
        String text = new String(body, StandardCharsets.UTF_8);
        Map<PiiCategory, Long> detections = new EnumMap<>(PiiCategory.class);
        String screened = sse
                ? Arrays.stream(text.replace("\r\n", "\n").split("\n\n", -1))
                .map(event -> screenEvent(event, policy, detections))
                .collect(Collectors.joining("\n\n"))
                : screenPayload(text, policy, detections);
        return new Screened(screened.getBytes(StandardCharsets.UTF_8), Map.copyOf(detections));
    }

    private static String screenEvent(String event, PiiPolicy policy, Map<PiiCategory, Long> detections) {
        List<String> lines = Arrays.asList(event.split("\n"));
        List<String> data = lines.stream().filter(line -> line.startsWith(DATA))
                .map(line -> line.substring(DATA.length()))
                .map(value -> value.startsWith(" ") ? value.substring(1) : value)
                .toList();
        if (data.isEmpty()) {
            return event;
        }
        String screened = screenPayload(String.join("\n", data), policy, detections);
        List<String> kept = new ArrayList<>(lines.stream().filter(line -> !line.startsWith(DATA)).toList());
        kept.add(DATA + " " + screened);
        return String.join("\n", kept);
    }

    private static String screenPayload(String json, PiiPolicy policy, Map<PiiCategory, Long> detections) {
        return readTree(json)
                .filter(node -> node.isObject() && node.has("result"))
                .map(node -> {
                    ObjectNode copy = (ObjectNode) node.deepCopy();
                    var redacted = redactTree(copy.get("result"), policy);
                    redacted.detections().forEach((category, count) -> detections.merge(category, count, Long::sum));
                    copy.set("result", redacted.node());
                    return JSON.writeValueAsString(copy);
                })
                .orElse(json);
    }

    private record RedactedTree(JsonNode node, Map<PiiCategory, Long> detections) {
    }

    private static RedactedTree redactTree(JsonNode node, PiiPolicy policy) {
        List<String> texts = new ArrayList<>();
        collect(node, texts);
        Redaction redaction = PiiRedactor.redact(texts, policy.categories());
        return new RedactedTree(rebuild(node, redaction.texts().iterator()), redaction.detections());
    }

    private static void collect(JsonNode node, List<String> texts) {
        if (node.isString()) {
            texts.add(node.asString());
        } else if (node.isContainer()) {
            node.values().forEach(child -> collect(child, texts));
        }
    }

    private static JsonNode rebuild(JsonNode node, Iterator<String> texts) {
        if (node.isString()) {
            return JsonNodeFactory.instance.stringNode(texts.next());
        }
        if (node.isArray()) {
            ArrayNode array = JsonNodeFactory.instance.arrayNode();
            node.values().forEach(child -> array.add(rebuild(child, texts)));
            return array;
        }
        if (node.isObject()) {
            ObjectNode object = JsonNodeFactory.instance.objectNode();
            node.properties().forEach(entry -> object.set(entry.getKey(), rebuild(entry.getValue(), texts)));
            return object;
        }
        return node;
    }

    private static java.util.Optional<JsonNode> readTree(String json) {
        try {
            return java.util.Optional.of(JSON.readTree(json)).filter(node -> !node.isMissingNode());
        } catch (JacksonException e) {
            return java.util.Optional.empty();
        }
    }
}
