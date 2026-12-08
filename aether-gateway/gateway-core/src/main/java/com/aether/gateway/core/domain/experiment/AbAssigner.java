package com.aether.gateway.core.domain.experiment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Issue #29: deterministic arm assignment. The bucket is a hash of the route
 * alias and the sticky value, so a caller keeps its arm across requests and
 * gateway restarts, and two A/B routes split the same callers independently.
 */
public final class AbAssigner {

    private AbAssigner() {
    }

    public static AbArm assign(AbPolicy policy, String routeAlias, String stickyValue) {
        long bucket = Long.remainderUnsigned(hash(routeAlias + "\u0000" + stickyValue), policy.totalWeight());
        long upper = 0;
        for (AbArm arm : policy.arms()) {
            upper += arm.weight();
            if (bucket < upper) {
                return arm;
            }
        }
        throw new IllegalStateException("unreachable: bucket outside total weight");
    }

    private static long hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            long result = 0;
            for (int i = 0; i < Long.BYTES; i++) {
                result = (result << 8) | (digest[i] & 0xFF);
            }
            return result;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
