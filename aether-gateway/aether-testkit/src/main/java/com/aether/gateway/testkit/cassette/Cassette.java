package com.aether.gateway.testkit.cassette;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * Recorded exchanges with providers, and the JSON file that holds them
 * (format version {@value #FORMAT_VERSION}). The file is meant
 * to be reviewed in a pull request: {@link #toJson()} always produces
 * the same bytes for the same interactions.
 *
 * <p>Compatibility rule: this TestKit reads every format version up to
 * its own and always writes its own. A cassette with a higher version is
 * refused, and so is a field the cassette's version does not have, so
 * recorded data is never silently dropped.
 *
 * @param maskedSettings the names of the settings of the application whose
 *                       values were masked while recording, never the values
 */
public record Cassette(List<RecordedInteraction> interactions, List<String> maskedSettings) {

    /** The format version this TestKit writes, and the newest it reads. */
    public static final int FORMAT_VERSION = 2;

    static final String FORMAT = "aether-cassette";

    private static final String MASKED_SETTINGS = "maskedSettings";
    private static final int MASKED_SETTINGS_SINCE = 2;

    public Cassette {
        interactions = List.copyOf(interactions);
        maskedSettings = List.copyOf(maskedSettings);
    }

    public Cassette(List<RecordedInteraction> interactions) {
        this(interactions, List.of());
    }

    public static Cassette of(List<RecordedInteraction> interactions) {
        return new Cassette(interactions);
    }

    /** Reads a cassette file's content. Fails with a {@link CassetteFormatException} that says what is wrong and where. */
    public static Cassette parse(String json) {
        Json.Document document;
        try {
            document = Json.read(json);
        } catch (Json.SyntaxException invalid) {
            throw new CassetteFormatException("Not valid JSON: " + invalid.getMessage() + ".", invalid);
        }
        if (!(document.value() instanceof Map<?, ?> top)) {
            throw new CassetteFormatException("Not an Aether cassette: the file must hold a JSON object.");
        }
        requireReadableVersion(top);
        Fields root = Fields.of(document.value(), "", document.positions(), versionOf(top));
        root.integer("version");
        root.string("format");
        List<Object> recorded = root.list("interactions");
        List<String> settings = root.reads(MASKED_SETTINGS_SINCE) ? root.strings(MASKED_SETTINGS) : List.of();
        root.done();
        return new Cassette(IntStream.range(0, recorded.size())
                .mapToObj(index -> InteractionCodec.decode(root.within(recorded.get(index), root.elementPath("interactions", index))))
                .toList(), settings);
    }

    /** The cassette file's content: pretty-printed, version first, fields in a fixed order, ending with a newline. */
    public String toJson() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", Json.Num.of(FORMAT_VERSION));
        root.put("format", FORMAT);
        if (!maskedSettings.isEmpty()) {
            root.put(MASKED_SETTINGS, new ArrayList<>(maskedSettings));
        }
        root.put("interactions", interactions.stream().map(InteractionCodec::encode).collect(java.util.stream.Collectors.toCollection(ArrayList::new)));
        return Json.pretty(root) + "\n";
    }

    private static int versionOf(Map<?, ?> top) {
        return ((Json.Num) top.get("version")).decimal().intValue();
    }

    private static void requireReadableVersion(Map<?, ?> top) {
        Object version = top.get("version");
        if (version == null) {
            throw new CassetteFormatException("Not an Aether cassette: the \"version\" field is missing.");
        }
        if (!(version instanceof Json.Num number) || number.decimal().stripTrailingZeros().scale() > 0) {
            throw new CassetteFormatException("Not an Aether cassette: \"version\" must be a whole number, but is " + Json.compact(version) + ".");
        }
        Object format = top.get("format");
        if (!FORMAT.equals(format)) {
            throw new CassetteFormatException(format == null
                    ? "Not an Aether cassette: the \"format\" field is missing."
                    : "Not an Aether cassette: \"format\" is " + Json.compact(format) + ", expected \"" + FORMAT + "\".");
        }
        if (number.decimal().signum() <= 0) {
            throw new CassetteFormatException("Cassette format version " + number + " is not valid: versions start at 1.");
        }
        Json.Num written = number;
        if (number.decimal().compareTo(BigDecimal.valueOf(FORMAT_VERSION)) > 0) {
            throw new CassetteFormatException("Cassette format version " + written + " is newer than this aether-testkit reads (version "
                    + FORMAT_VERSION + "). Upgrade aether-testkit, or record the cassette again.");
        }
    }
}
