package androidx.core.util;

/**
 * Minimal API-compatible pair. The bundled OpenVPN core references
 * this class; GlideBrowser ships this small hand-written version
 * instead of the whole AndroidX core library.
 */
public class Pair<F, S> {
    public final F first;
    public final S second;

    public Pair(F first, S second) {
        this.first = first;
        this.second = second;
    }

    public static <A, B> Pair<A, B> create(A a, B b) {
        return new Pair<A, B>(a, b);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof Pair)) return false;
        Pair<?, ?> that = (Pair<?, ?>) other;
        return equal(first, that.first) && equal(second, that.second);
    }

    @Override
    public int hashCode() {
        return (first == null ? 0 : first.hashCode())
                ^ (second == null ? 0 : second.hashCode());
    }

    private static boolean equal(Object a, Object b) {
        return a == b || (a != null && a.equals(b));
    }
}
