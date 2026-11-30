package com.aether.gateway.core.domain.pii;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class PiiDetector {

    private record Detector(PiiCategory category, Pattern pattern, Predicate<String> accepts) {

        Stream<PiiMatch> scan(String text) {
            return pattern.matcher(text).results()
                    .filter(result -> accepts.test(result.group()))
                    .map(result -> new PiiMatch(category, result.start(), result.end(), result.group()));
        }
    }

    private static final String OCTET = "(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]\\d|\\d)";
    private static final Pattern HEX_GROUP = Pattern.compile("[0-9A-Fa-f]{1,4}");
    private static final Predicate<String> ALWAYS = value -> true;

    private static final List<Detector> DETECTORS = List.of(
            new Detector(PiiCategory.SECRET, Pattern.compile(
                    "-----BEGIN (?:[A-Z]+ )*PRIVATE KEY-----[\\s\\S]*?-----END (?:[A-Z]+ )*PRIVATE KEY-----"), ALWAYS),
            new Detector(PiiCategory.SECRET, Pattern.compile(
                    "(?<![A-Za-z0-9])(?:AKIA|ASIA)[0-9A-Z]{16}(?![A-Za-z0-9])"), ALWAYS),
            new Detector(PiiCategory.SECRET, Pattern.compile(
                    "(?<![A-Za-z0-9_])(?:gh[pousr]_[A-Za-z0-9]{36,255}|github_pat_[A-Za-z0-9_]{22,255})(?![A-Za-z0-9_])"), ALWAYS),
            new Detector(PiiCategory.SECRET, Pattern.compile(
                    "(?<![A-Za-z0-9_-])sk-(?:ant-|proj-|svcacct-)?[A-Za-z0-9_-]{20,}"), ALWAYS),
            new Detector(PiiCategory.SECRET, Pattern.compile(
                    "(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]+\\.eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]{10,}"), ALWAYS),
            new Detector(PiiCategory.EMAIL, Pattern.compile(
                    "(?<![\\w.%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}(?![\\w-])"), ALWAYS),
            new Detector(PiiCategory.IBAN, Pattern.compile(
                    "(?<![A-Za-z0-9])[A-Z]{2}\\d{2}(?: ?[A-Z0-9]{4}){2,7}(?: ?[A-Z0-9]{1,3})?(?![A-Za-z0-9])"), PiiDetector::isIban),
            new Detector(PiiCategory.CREDIT_CARD, Pattern.compile(
                    "(?<![\\w-])\\d(?:[ -]?\\d){12,18}(?![\\w-])"), PiiDetector::isCard),
            new Detector(PiiCategory.SSN, Pattern.compile(
                    "(?<![\\d-])(?!000|666|9\\d\\d)\\d{3}-(?!00)\\d{2}-(?!0000)\\d{4}(?![\\d-])"), ALWAYS),
            new Detector(PiiCategory.IP_ADDRESS, Pattern.compile(
                    "(?<![\\w.])" + OCTET + "(?:\\." + OCTET + "){3}(?!\\w|\\.\\d)"), ALWAYS),
            new Detector(PiiCategory.IP_ADDRESS, Pattern.compile(
                    "(?<![\\w:.])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?![\\w:])"), PiiDetector::isIpv6),
            new Detector(PiiCategory.PHONE, Pattern.compile(
                    "(?<![\\w+])(?:\\+\\d{7,15}|(?:\\+\\d{1,3}[ .-]?)?(?:\\(\\d{2,4}\\)[ .-]?|\\d{2,4}[ .-])\\d{3,4}[ .-]\\d{3,4})(?![\\w-])"),
                    PiiDetector::hasPhoneDigitCount));

    private static final Comparator<PiiMatch> BY_PRECEDENCE = Comparator
            .comparing(PiiMatch::category)
            .thenComparing(Comparator.comparingInt(PiiMatch::length).reversed())
            .thenComparingInt(PiiMatch::start);

    private PiiDetector() {
    }

    public static List<PiiMatch> detect(String text, Set<PiiCategory> categories) {
        List<PiiMatch> candidates = DETECTORS.stream()
                .filter(detector -> categories.contains(detector.category()))
                .flatMap(detector -> detector.scan(text))
                .sorted(BY_PRECEDENCE)
                .toList();
        return withoutOverlaps(candidates).stream()
                .sorted(Comparator.comparingInt(PiiMatch::start))
                .toList();
    }

    private static List<PiiMatch> withoutOverlaps(List<PiiMatch> byPrecedence) {
        List<PiiMatch> accepted = new ArrayList<>();
        byPrecedence.stream()
                .filter(candidate -> accepted.stream().noneMatch(candidate::overlaps))
                .forEachOrdered(accepted::add);
        return List.copyOf(accepted);
    }

    private static String withoutSeparators(String value) {
        return value.replaceAll("[ -]", "");
    }

    private static boolean isCard(String value) {
        String digits = withoutSeparators(value);
        return digits.length() >= 13 && digits.length() <= 19 && Checksums.passesLuhn(digits);
    }

    private static boolean isIban(String value) {
        String compact = withoutSeparators(value);
        return compact.length() >= 15 && compact.length() <= 34 && Checksums.passesIbanMod97(compact);
    }

    private static boolean hasPhoneDigitCount(String value) {
        long digits = value.chars().filter(Character::isDigit).count();
        return digits >= 10 && digits <= 15;
    }

    private static boolean isIpv6(String value) {
        if (value.contains(":::")) {
            return false;
        }
        String[] halves = value.split("::", -1);
        if (halves.length > 2) {
            return false;
        }
        List<String> groups = halves.length == 1 ? List.of(value.split(":", -1)) : compressedGroups(halves);
        boolean wellFormed = groups.stream().allMatch(group -> HEX_GROUP.matcher(group).matches());
        boolean rightCount = halves.length == 1 ? groups.size() == 8 : groups.size() <= 7;
        return wellFormed && rightCount;
    }

    private static List<String> compressedGroups(String[] halves) {
        return Stream.of(halves)
                .filter(half -> !half.isEmpty())
                .flatMap(half -> Stream.of(half.split(":", -1)))
                .toList();
    }
}
