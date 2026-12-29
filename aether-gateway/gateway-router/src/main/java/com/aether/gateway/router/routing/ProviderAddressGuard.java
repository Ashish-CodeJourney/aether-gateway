package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.provider.ProviderProblem;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * The private-address check of one
 * provider's base URL, kept current for as long as the routing policy
 * that names it is in force. Loading a routing file used to be the only
 * time a host was checked; this runs the same check
 * ({@link ProviderBaseUrlValidator}, same allow-list, same hard deny of
 * link-local and metadata addresses) again before calls, at most once
 * per {@link #RECHECK_AFTER}.
 *
 * <ul>
 * <li>A host that has never resolved is <em>unverified</em>: not called,
 *     and looked up again every {@link #RETRY_AFTER}.</li>
 * <li>A host whose addresses fail the check is <em>refused</em>: not
 *     called, with one warning per change, until they pass again.</li>
 * <li>A lookup that fails after the host was verified leaves it
 *     verified: a DNS outage says nothing new about the addresses, and
 *     the HTTP client's own lookup decides whether the call can be made.</li>
 * </ul>
 */
final class ProviderAddressGuard {

    static final Duration RECHECK_AFTER = Duration.ofSeconds(30);
    static final Duration RETRY_AFTER = Duration.ofSeconds(5);

    enum State { VERIFIED, UNVERIFIED, REFUSED }

    record Verdict(State state, String detail) {

        static final Verdict VERIFIED = new Verdict(State.VERIFIED, null);

        boolean allowsCalls() {
            return state == State.VERIFIED;
        }
    }

    private record Checked(Verdict verdict, Instant nextCheck) {
    }

    private final String providerName;
    private final String baseUrl;
    private final ProviderBaseUrlValidator validator;
    private final InstantSource clock;
    private final Consumer<String> warnings;
    private final ReentrantLock rechecking = new ReentrantLock();
    private volatile Checked last;

    private ProviderAddressGuard(String providerName, String baseUrl, ProviderBaseUrlValidator validator, InstantSource clock,
                                 Consumer<String> warnings, Verdict atLoad) {
        this.providerName = providerName;
        this.baseUrl = baseUrl;
        this.validator = validator;
        this.clock = clock;
        this.warnings = warnings;
        this.last = new Checked(atLoad, clock.instant().plus(atLoad.allowsCalls() ? RECHECK_AFTER : RETRY_AFTER));
    }

    /** For a host the load has just checked and accepted. */
    static ProviderAddressGuard verifiedAtLoad(String providerName, String baseUrl, ProviderBaseUrlValidator validator,
                                               InstantSource clock, Consumer<String> warnings) {
        return new ProviderAddressGuard(providerName, baseUrl, validator, clock, warnings, Verdict.VERIFIED);
    }

    /** For a host the load could not resolve. */
    static ProviderAddressGuard unverifiedAtLoad(String providerName, String baseUrl, ProviderBaseUrlValidator validator,
                                                 InstantSource clock, Consumer<String> warnings, String detail) {
        return new ProviderAddressGuard(providerName, baseUrl, validator, clock, warnings, new Verdict(State.UNVERIFIED, detail));
    }

    // One caller at a time makes the lookup; the others go by the last
    // verdict instead of queueing behind a resolver that may be slow. For
    // a host that was never verified that verdict is "not callable", so
    // waiting is never what lets a call through.
    Verdict check() {
        Checked current = last;
        if (clock.instant().isBefore(current.nextCheck()) || !rechecking.tryLock()) {
            return current.verdict();
        }
        try {
            Instant now = clock.instant();
            if (!now.isBefore(last.nextCheck())) {
                last = recheck(last.verdict(), now);
            }
            return last.verdict();
        } finally {
            rechecking.unlock();
        }
    }

    /** The verdict a call would get without waiting for a lookup; empty when the call would make one. Never waits. */
    Optional<Verdict> withoutLookup() {
        Checked current = last;
        return clock.instant().isBefore(current.nextCheck()) || rechecking.isLocked()
                ? Optional.of(current.verdict())
                : Optional.empty();
    }

    Optional<ProviderProblem> problem() {
        Verdict verdict = check();
        return switch (verdict.state()) {
            case VERIFIED -> Optional.empty();
            case UNVERIFIED -> Optional.of(new ProviderProblem(providerName, ProviderProblem.Kind.ADDRESS_UNVERIFIED, verdict.detail()));
            case REFUSED -> Optional.of(new ProviderProblem(providerName, ProviderProblem.Kind.ADDRESS_REFUSED, verdict.detail()));
        };
    }

    private Checked recheck(Verdict previous, Instant now) {
        try {
            validator.validate(providerName, baseUrl);
            return new Checked(Verdict.VERIFIED, now.plus(RECHECK_AFTER));
        } catch (UnresolvableProviderHostException e) {
            Verdict kept = previous.allowsCalls() ? previous : new Verdict(State.UNVERIFIED, e.getMessage());
            return new Checked(kept, now.plus(RETRY_AFTER));
        } catch (SsrfProtectionException e) {
            Verdict refused = new Verdict(State.REFUSED, e.getMessage());
            if (!refused.equals(previous)) {
                warnings.accept(e.getMessage() + ". The provider is not called: requests routed to it fail with provider_unreachable"
                        + " and move to the next provider in the chain until its addresses pass the check.");
            }
            return new Checked(refused, now.plus(RETRY_AFTER));
        }
    }
}
