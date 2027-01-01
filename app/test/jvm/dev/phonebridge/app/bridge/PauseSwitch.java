package dev.phonebridge.app.bridge;

/** Lets the typing tests pause Thumbwire in the middle of a call, as Tools does for a real one. */
public final class PauseSwitch {
    private PauseSwitch() {}

    /** Runs job as a tool call that is paused as soon as paused says so; true: it was stopped. */
    public static boolean stops(java.util.function.BooleanSupplier paused, java.util.concurrent.Callable<?> job) throws Exception {
        Device.halt.set(() -> { if (paused.getAsBoolean()) throw new Device.Stopped(); });
        try {
            job.call();
            return false;
        } catch (Device.Stopped e) {
            return true;
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof Device.Stopped) return true;
            throw e;
        } finally {
            Device.halt.remove();
        }
    }
}
