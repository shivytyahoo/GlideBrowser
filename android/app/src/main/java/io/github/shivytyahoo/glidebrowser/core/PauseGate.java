package io.github.shivytyahoo.glidebrowser.core;

/** Global pause gate: download loops wait here while paused. */
public final class PauseGate {
    public static volatile boolean paused;
    public static volatile boolean cancelled;

    private PauseGate() {
    }

    /** Blocks while paused. Returns false if cancelled while waiting. */
    public static boolean await() {
        while (paused && !cancelled) {
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return !cancelled;
    }
}
