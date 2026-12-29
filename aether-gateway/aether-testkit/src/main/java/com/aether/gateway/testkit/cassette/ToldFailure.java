package com.aether.gateway.testkit.cassette;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/** Stands in for a failure whose text held a secret: it prints as the original does, with the text masked. */
final class ToldFailure {

    private static final class Failed extends RuntimeException {
        private final String type;

        private Failed(String type, String message) {
            super(message);
            this.type = type;
        }

        @Override
        public String toString() {
            return named(type, getMessage());
        }
    }

    private static final class FailedAssertion extends AssertionError {
        private final String type;

        private FailedAssertion(String type, String message) {
            super(message);
            this.type = type;
        }

        @Override
        public String toString() {
            return named(type, getMessage());
        }
    }

    private static final String ABORTED = "org.opentest4j.TestAbortedException";

    private ToldFailure() {
    }

    /** The failure itself when masking changes nothing that it or a cause of it says. */
    static Throwable of(Throwable failure, UnaryOperator<String> masking) {
        return saysMore(failure, masking, seen()) ? standIn(failure, masking, seen()) : failure;
    }

    private static boolean saysMore(Throwable failure, UnaryOperator<String> masking, Set<Throwable> seen) {
        return failure != null && seen.add(failure)
                && (Stream.of(failure.toString(), failure.getMessage()).filter(Objects::nonNull).anyMatch(text -> !masking.apply(text).equals(text))
                        || saysMore(failure.getCause(), masking, seen)
                        || Stream.of(failure.getSuppressed()).anyMatch(suppressed -> saysMore(suppressed, masking, seen)));
    }

    private static Throwable standIn(Throwable failure, UnaryOperator<String> masking, Set<Throwable> seen) {
        if (failure == null || !seen.add(failure)) {
            return null;
        }
        String type = failure instanceof Failed || failure instanceof FailedAssertion ? failure.toString().split(": ", 2)[0] : failure.getClass().getName();
        String message = failure.getMessage() == null ? null : masking.apply(failure.getMessage());
        Throwable standIn = aborted(failure, message)
                .orElseGet(() -> failure instanceof AssertionError ? new FailedAssertion(type, message) : new Failed(type, message));
        standIn.setStackTrace(failure.getStackTrace());
        standIn.initCause(standIn(failure.getCause(), masking, seen));
        Stream.of(failure.getSuppressed()).map(suppressed -> standIn(suppressed, masking, seen)).filter(Objects::nonNull).forEach(standIn::addSuppressed);
        return standIn;
    }

    /**
     * A test that was given up, not failed, which is told by the type of
     * its exception. That type is found by name, because a cassette can be
     * used without JUnit.
     */
    private static Optional<Throwable> aborted(Throwable failure, String message) {
        return Stream.<Class<?>>iterate(failure.getClass(), Objects::nonNull, Class::getSuperclass)
                .filter(type -> type.getName().equals(ABORTED)).findFirst()
                .map(type -> {
                    try {
                        return (Throwable) type.getConstructor(String.class).newInstance(message);
                    } catch (ReflectiveOperationException another) {
                        return null;
                    }
                });
    }

    private static Set<Throwable> seen() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static String named(String type, String message) {
        return message == null ? type : type + ": " + message;
    }
}
