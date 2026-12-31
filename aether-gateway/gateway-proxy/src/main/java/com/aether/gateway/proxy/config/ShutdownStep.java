package com.aether.gateway.proxy.config;

import org.springframework.context.SmartLifecycle;

/** Work to do while the gateway stops, in the order of the phases: the higher ones first. */
final class ShutdownStep implements SmartLifecycle {

    private final int phase;
    private final Runnable atStart;
    private final Runnable work;
    private volatile boolean running;

    ShutdownStep(int phase, Runnable work) {
        this(phase, () -> { }, work);
    }

    /** @param atStart takes back what {@code work} did, for a gateway that is started again; runs at the first start too */
    ShutdownStep(int phase, Runnable atStart, Runnable work) {
        this.phase = phase;
        this.atStart = atStart;
        this.work = work;
    }

    @Override
    public void start() {
        atStart.run();
        running = true;
    }

    @Override
    public void stop() {
        running = false;
        work.run();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return phase;
    }
}
