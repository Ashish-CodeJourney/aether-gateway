package com.aether.gateway.observability.audit;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public record AuditChain(String prefix, int maxRecords, long nextSequence, String previousSha256, Optional<Segment> open) {

    public static final String GENESIS = "0".repeat(64);

    private static final DateTimeFormatter HOUR_PATH = DateTimeFormatter.ofPattern("yyyy/MM/dd/HH").withZone(ZoneOffset.UTC);

    public record Segment(Instant hour, List<String> lines) {
        public Segment {
            lines = List.copyOf(lines);
        }
    }

    public record Step(AuditChain chain, List<AuditFile> sealed) {
        public Step {
            sealed = List.copyOf(sealed);
        }
    }

    public static AuditChain start(String prefix, int maxRecords) {
        return new AuditChain(prefix, maxRecords, 1, GENESIS, Optional.empty());
    }

    public Step offer(String line, Instant at) {
        Instant hour = at.truncatedTo(ChronoUnit.HOURS);
        Step beforeAppend = open.filter(segment -> !segment.hour().equals(hour)).isPresent() ? flush() : new Step(this, List.of());
        AuditChain current = beforeAppend.chain();
        List<String> lines = Stream.concat(
                current.open().map(Segment::lines).orElse(List.of()).stream(), Stream.of(line)).toList();
        AuditChain appended = current.withOpen(Optional.of(new Segment(hour, lines)));
        if (lines.size() < maxRecords) {
            return new Step(appended, beforeAppend.sealed());
        }
        Step full = appended.flush();
        return new Step(full.chain(), Stream.concat(beforeAppend.sealed().stream(), full.sealed().stream()).toList());
    }

    public Step tick(Instant now) {
        boolean hourEnded = open.filter(segment -> !segment.hour().plus(1, ChronoUnit.HOURS).isAfter(now)).isPresent();
        return hourEnded ? flush() : new Step(this, List.of());
    }

    public Step flush() {
        return open.map(segment -> {
            AuditFile file = seal(segment);
            AuditChain next = new AuditChain(prefix, maxRecords, nextSequence + 1, file.sha256(), Optional.empty());
            return new Step(next, List.of(file));
        }).orElseGet(() -> new Step(this, List.of()));
    }

    private AuditChain withOpen(Optional<Segment> segment) {
        return new AuditChain(prefix, maxRecords, nextSequence, previousSha256, segment);
    }

    private AuditFile seal(Segment segment) {
        String header = "{\"type\":\"header\",\"sequence\":" + nextSequence + ",\"hour\":\"" + segment.hour()
                + "\",\"previousSha256\":\"" + previousSha256 + "\"}";
        String covered = Stream.concat(Stream.of(header), segment.lines().stream())
                .map(line -> line + "\n")
                .collect(Collectors.joining());
        String sha256 = sha256(covered.getBytes(StandardCharsets.UTF_8));
        String trailer = "{\"type\":\"trailer\",\"records\":" + segment.lines().size() + ",\"sha256\":\"" + sha256 + "\"}\n";
        String objectKey = prefix + "/" + HOUR_PATH.format(segment.hour()) + "/" + String.format("%010d", nextSequence) + ".jsonl";
        return new AuditFile(objectKey, (covered + trailer).getBytes(StandardCharsets.UTF_8), sha256, previousSha256, segment.lines().size());
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
