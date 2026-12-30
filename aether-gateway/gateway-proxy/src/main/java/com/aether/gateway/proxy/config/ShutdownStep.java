package com.aether.gateway.proxy.config;

import org.springframework.context.SmartLifecycle;

/** Work to do while the gateway stops, in the order of the phases: the higher ones first. */
final class ShutdownStep implements SmartLifecycle {

    private final int phase;
    private final Runnable work;
    private volatile boolean running;

    ShutdownStep(int phase, Runnable work) {
        this.phase = phase;
        this.work = work;
    }

    @Override
    public void start() {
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
