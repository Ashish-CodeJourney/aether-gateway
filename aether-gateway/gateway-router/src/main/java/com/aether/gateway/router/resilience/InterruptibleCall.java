package com.aether.gateway.router.resilience;

/**
 * Interrupts the thread of a call that is given up on. The call is run by
 * an executor, which does not say on which thread, so the thread makes
 * itself known as it begins, and the call may have been given up on by
 * then. Each side writes its own field before it reads the other's, and
 * both are volatile, so at least one of them sees both: the call is always
 * interrupted, at worst twice.
 */
final class InterruptibleCall {

    private volatile Thread thread;
    private volatile boolean givenUp;

    /** On the call's own thread, before anything else. */
    void begins() {
        Thread current = Thread.currentThread();
        thread = current;
        if (givenUp) {
            current.interrupt();
        }
    }

    void giveUp() {
        givenUp = true;
        Thread running = thread;
        if (running != null) {
            running.interrupt();
        }
    }
}
