package android.os;

/** Leer, denn am PC gibt es Android nicht. Compose misst damit nur seine Laufzeit. */
public final class Trace {
    private Trace() {}

    public static void beginSection(String name) {}

    public static void endSection() {}
}
