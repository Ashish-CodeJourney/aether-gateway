package com.aether.gateway.testkit.cassette;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * The configured secrets, and where a text holds one or a run of
 * characters taken from anywhere in one. The text can spell it in upper
 * or lower case, inside JSON (and JSON inside JSON), encoded for a URL,
 * or in base64, alone or between other characters as in HTTP's Basic
 * authentication.
 *
 * <p>A secret has {@link #SHORTEST_RUN} characters or more. Every run of
 * the length asked for is looked up in an index of the secrets' own, so
 * the time a text takes does not depend on how many secrets there are.
 */
final class KnownSecrets {

    /** Where a text holds {@code secret}, and whether it holds all of it. */
    record Place(int start, int end, String secret, boolean whole) {
    }

    /** A text a secret is recognised by: itself, or what base64 makes of it. */
    private record Form(String text, String secret, boolean base64) {
    }

    /** Runs of one length, by their characters. The filter rules most positions of a text out without making a string. */
    private record Runs(int length, Map<String, List<Integer>> forms, BitSet filter) {
        void add(String run, int form) {
            forms.computeIfAbsent(run, unseen -> new ArrayList<>()).add(form);
            filter.set(filterKey(run, 0));
        }

        List<Integer> at(String text, int from) {
            return filter.get(filterKey(text, from)) ? forms.getOrDefault(text.substring(from, from + length), List.of()) : List.of();
        }

        private static int filterKey(String text, int from) {
            int key = 0;
            for (int at = from; at < from + SHORTEST_RUN; at++) {
                key = key * 31 + text.charAt(at);
            }
            return key & 0xFFFFF;
        }
    }

    /** No run of a secret this long stays in the text of an error, which often repeats part of a refused key. */
    static final int SHORTEST_RUN = 6;
    /** No run of a secret this long stays anywhere. */
    static final int SHORTEST_TELLING_RUN = 12;

    private static final Pattern BASIC = Pattern.compile("(?i)\\bbasic\\s+([a-z0-9+/_-]{8,}={0,2})");
    private static final String BASE64_SIGNS = "+/_-";

    /** Each secret, and the settings it is the value of. */
    private final Map<String, Set<String>> values;
    private final List<Form> forms;
    private final Map<Integer, List<Runs>> indexes = new ConcurrentHashMap<>();

    private KnownSecrets(Map<String, Set<String>> values) {
        this.values = values;
        this.forms = values.keySet().stream().flatMap(KnownSecrets::formsOf).distinct().toList();
    }

    static KnownSecrets none() {
        return new KnownSecrets(Map.of());
    }

    KnownSecrets and(List<String> more, Set<String> settings) {
        Map<String, Set<String>> all = new LinkedHashMap<>(values);
        more.forEach(value -> all.merge(value, settings, (before, now) -> Stream.concat(before.stream(), now.stream()).collect(Collectors.toUnmodifiableSet())));
        return new KnownSecrets(all);
    }

    /** The names of the settings that have this secret as their value. */
    Set<String> settingsOf(String secret) {
        return values.getOrDefault(secret, Set.of());
    }

    /**
     * Every run of a secret's characters in the text that has the given
     * length or more, {@link #SHORTEST_RUN} or {@link #SHORTEST_TELLING_RUN}.
     * A shorter secret is found when all of it is there.
     */
    List<Place> runsIn(String text, int shortest) {
        if (values.isEmpty()) {
            return List.of();
        }
        List<Place> places = new ArrayList<>();
        for (Reading reading : Reading.of(text)) {
            String read = reading.text();
            runs(read, shortest).forEach(run -> places.add(new Place(reading.start(run.start()), reading.end(run.end() - 1), run.secret(), run.whole())));
            Matcher basic = BASIC.matcher(read);
            while (basic.find()) {
                int start = reading.start(basic.start(1));
                int end = reading.end(basic.end(1) - 1);
                runs(decoded(basic.group(1)), shortest).forEach(run -> places.add(new Place(start, end, run.secret(), run.whole())));
            }
        }
        return places;
    }

    /** Whether no secret has a text of this pattern in it. */
    boolean noneHolds(Pattern pattern) {
        return values.keySet().stream().noneMatch(secret -> pattern.matcher(secret).find());
    }

    private List<Place> runs(String read, int shortest) {
        String text = folded(read);
        Map<Integer, int[]> open = new TreeMap<>();
        List<Place> places = new ArrayList<>();
        for (Runs runs : indexes.computeIfAbsent(shortest, this::index)) {
            for (int at = 0; at + runs.length() <= text.length(); at++) {
                int end = at + runs.length();
                for (int form : runs.at(text, at)) {
                    int[] current = open.get(form);
                    if (current != null && at <= current[1]) {
                        current[1] = end;
                        continue;
                    }
                    if (current != null) {
                        places.add(place(form, current, read));
                    }
                    open.put(form, new int[]{at, end});
                }
            }
        }
        open.forEach((form, range) -> places.add(place(form, range, read)));
        return places;
    }

    private Place place(int index, int[] range, String text) {
        Form form = forms.get(index);
        boolean whole = range[1] - range[0] >= form.text().length();
        if (!form.base64()) {
            return new Place(range[0], range[1], form.secret(), whole);
        }
        int start = range[0];
        int end = range[1];
        while (start > 0 && isBase64(text.charAt(start - 1))) {
            start--;
        }
        while (end < text.length() && isBase64(text.charAt(end))) {
            end++;
        }
        while (end < text.length() && text.charAt(end) == '=') {
            end++;
        }
        return new Place(start, end, form.secret(), whole);
    }

    private List<Runs> index(int shortest) {
        Map<Integer, Runs> byLength = new TreeMap<>();
        IntStream.range(0, forms.size()).forEach(form -> {
            String text = forms.get(form).text();
            int length = Math.min(shortest, text.length());
            Runs runs = byLength.computeIfAbsent(length, unseen -> new Runs(length, new HashMap<>(), new BitSet()));
            IntStream.rangeClosed(0, text.length() - length).mapToObj(at -> text.substring(at, at + length)).distinct()
                    .forEach(run -> runs.add(run, form));
        });
        return List.copyOf(byLength.values());
    }

    /**
     * Base64 writes three bytes as four characters, so there are three
     * ways to write a secret, by where in the encoded text it begins. The
     * characters that also depend on its neighbours are left out.
     */
    private static Stream<Form> formsOf(String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        Stream<String> encoded = IntStream.range(0, 3).boxed().flatMap(before -> {
            byte[] shifted = new byte[before + bytes.length];
            Arrays.fill(shifted, 0, before, (byte) 'x');
            System.arraycopy(bytes, 0, shifted, before, bytes.length);
            int first = (before * 8 + 5) / 6;
            int last = shifted.length * 8 / 6;
            return Stream.of(Base64.getEncoder(), Base64.getUrlEncoder()).map(alphabet -> alphabet.encodeToString(shifted).substring(first, last));
        });
        return Stream.concat(Stream.of(new Form(folded(secret), secret, false)), encoded.map(text -> new Form(folded(text), secret, true)));
    }

    /** One spelling for all cases. A plus is a space in a URL, so the two count as the same. */
    private static String folded(String text) {
        char[] characters = text.toCharArray();
        for (int at = 0; at < characters.length; at++) {
            characters[at] = characters[at] == '+' ? ' ' : Character.toLowerCase(Character.toUpperCase(characters[at]));
        }
        return new String(characters);
    }

    private static boolean isBase64(char character) {
        return character < 0x80 && (Character.isLetterOrDigit(character) || BASE64_SIGNS.indexOf(character) >= 0);
    }

    private static String decoded(String base64) {
        String standard = base64.replace('-', '+').replace('_', '/').replace("=", "");
        String complete = standard.length() % 4 == 1 ? standard.substring(0, standard.length() - 1) : standard;
        return new String(Base64.getDecoder().decode(complete), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
    }
}
