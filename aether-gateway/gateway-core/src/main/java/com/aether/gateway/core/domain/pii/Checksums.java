package com.aether.gateway.core.domain.pii;

import java.math.BigInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

final class Checksums {

    private static final BigInteger NINETY_SEVEN = BigInteger.valueOf(97);

    private Checksums() {
    }

    static boolean passesLuhn(String digits) {
        int length = digits.length();
        int sum = IntStream.range(0, length)
                .map(offsetFromRight -> luhnValue(Character.digit(digits.charAt(length - 1 - offsetFromRight), 10), offsetFromRight % 2 == 1))
                .sum();
        return sum % 10 == 0;
    }

    private static int luhnValue(int digit, boolean doubled) {
        if (!doubled) {
            return digit;
        }
        int twice = digit * 2;
        return twice > 9 ? twice - 9 : twice;
    }

    static boolean passesIbanMod97(String iban) {
        String rearranged = iban.substring(4) + iban.substring(0, 4);
        String numeric = rearranged.chars()
                .mapToObj(c -> String.valueOf(Character.digit(c, 36)))
                .collect(Collectors.joining());
        return new BigInteger(numeric).mod(NINETY_SEVEN).intValue() == 1;
    }
}
