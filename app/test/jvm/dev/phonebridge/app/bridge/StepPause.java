package dev.phonebridge.app.bridge;

import java.util.function.BooleanSupplier;

/** Lets a test outside this package pause the call on its own thread, as the switch on the phone does. */
public final class StepPause {
    public static void when(BooleanSupplier paused) {
        Device.halt.set(() -> { if (paused.getAsBoolean()) throw new Device.Stopped(); });
    }

    public static void off() { Device.halt.remove(); }
}
