/*
 * Derived from Guava's com.google.common.base.FinalizableReferenceQueue (https://github.com/google/guava),
 * Copyright (C) 2007 The Guava Authors, licensed under the Apache License 2.0. Cut down and modified.
 */
package examples.gc;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;

/**
 * Guava's {@code com.google.common.base.FinalizableReferenceQueue}, cut down to the shape its own
 * javadoc gives (the {@code SocketReference} example, still how Guava's caches and interners clean
 * up after themselves): references that implement {@code finalizeReferent()}, a service thread that
 * polls a queue, and removal from a registry when the referent dies. The registry is a plain array:
 * the precise collector sees an array's elements, but not inside a real JDK collection
 * (Guava's own maps are no such thing here, so neither is this). {@code FIXED} drops the
 * connection, so the service thread sees the reference die; {@code BUG} keeps the referent in a
 * static, and it is never cleaned.
 */
public final class Frq {
    private Frq() {}

    interface FinalizableReference {
        void finalizeReferent();
    }

    static final class ConnRef extends WeakReference<byte[]> implements FinalizableReference {
        final String name;

        ConnRef(byte[] referent, String name, ReferenceQueue<byte[]> queue) {
            super(referent, queue);
            this.name = name;
        }

        @Override
        public void finalizeReferent() {
            unregister(this);
        }
    }

    static final ConnRef[] connections = new ConnRef[16];
    static int registered;
    static int cleaned;
    static byte[] held;
    /** Guards the registry, as Guava's examples guard theirs: the cleaner thread races the users. */
    static final Object LOCK = new Object();

    static void register(ConnRef ref) {
        synchronized (LOCK) {
            connections[registered++] = ref;
        }
    }

    static void unregister(ConnRef ref) {
        synchronized (LOCK) {
            for (int i = 0; i < connections.length; i++) {
                if (connections[i] == ref) {
                    connections[i] = null;
                    break;
                }
            }
            cleaned++;
        }
    }

    static boolean registryEmpty() {
        synchronized (LOCK) {
            for (ConnRef ref : connections) {
                if (ref != null) {
                    return false;
                }
            }
            return true;
        }
    }

    static int cleanedSoFar() {
        synchronized (LOCK) {
            return cleaned;
        }
    }

    /** Guava's queue and service thread ({@code Finalizer.startFinalizer}). */
    static final ReferenceQueue<byte[]> QUEUE = new ReferenceQueue<>();

    static {
        Thread service = new Thread(Frq::service, "FinalizableReferenceQueue");
        service.setDaemon(true);
        service.start();
    }

    private static void service() {
        for (;;) {
            try {
                ((FinalizableReference) QUEUE.remove()).finalizeReferent();
            } catch (InterruptedException e) {
                // Like Guava's: keep going.
            }
        }
    }

    /** One connection, registered like Guava's example, then dropped ({@code FIXED}) or kept ({@code BUG}). */
    public static String connection(String variant) throws InterruptedException {
        reset();
        if (variant.equals("BUG")) {
            registerHeld();
        } else {
            registerDropped(); // FIXED: nobody keeps the connection past its registration.
        }
        System.gc();
        for (int i = 0; i < 100 && cleanedSoFar() == 0; i++) {
            Thread.sleep(1);
        }
        String state = (cleanedSoFar() == 1 ? "cleaned" : "never cleaned") + ", registry "
                + (registryEmpty() ? "empty" : "holds " + registeredCount());
        held = null;
        return state;
    }

    private static void registerHeld() {
        byte[] conn = new byte[1024];
        register(new ConnRef(conn, "db", QUEUE));
        held = conn; // Somebody kept it: it never dies, never cleaned.
    }

    private static void registerDropped() {
        byte[] conn = new byte[1024];
        register(new ConnRef(conn, "db", QUEUE));
    }

    /** A swarm of short-lived connections: each one's reference is cleaned exactly once, whenever each dies. */
    public static String churn() throws InterruptedException {
        reset();
        for (int i = 0; i < 8; i++) {
            register(new ConnRef(new byte[1024], "c" + i, QUEUE));
        }
        System.gc(); // All unreachable: all eight go to the queue, and the service thread drains it.
        for (int i = 0; i < 200 && (cleanedSoFar() < 8 || !registryEmpty()); i++) {
            Thread.sleep(1);
        }
        return cleanedSoFar() == 8 && registryEmpty() ? "all 8 cleaned" : "cleaned " + cleanedSoFar();
    }

    private static void reset() {
        synchronized (LOCK) {
            java.util.Arrays.fill(connections, null);
            registered = 0;
            cleaned = 0;
        }
    }

    private static int registeredCount() {
        synchronized (LOCK) {
            return registered;
        }
    }
}
