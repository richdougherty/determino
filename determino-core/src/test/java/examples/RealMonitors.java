package examples;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Vector;

/** Real JDK classes whose synchronized methods run guest code: a guest that gives up the baton inside them. */
public final class RealMonitors {
    /** A key whose hashCode is guest code, with scheduling points in it. */
    static final class Key {
        volatile int h = 7;

        @Override
        public int hashCode() {
            int x = 0;
            for (int i = 0; i < 20; i++) {
                x += h;
            }
            return x;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key;
        }
    }

    static String twoThreads(Map<Object, Object> m) throws Exception {
        Key k = new Key();
        Thread[] ts = new Thread[3];
        for (int t = 0; t < ts.length; t++) {
            ts[t] = new Thread(() -> {
                for (int i = 0; i < 20; i++) {
                    m.merge(k, 1, (a, b) -> (Integer) a + (Integer) b);
                }
            });
            ts[t].start();
        }
        for (Thread t : ts) {
            t.join();
        }
        return String.valueOf(m.get(k));
    }

    public static String synchronizedMap() throws Exception {
        return twoThreads(Collections.synchronizedMap(new HashMap<>()));
    }

    public static String properties() throws Exception {
        return twoThreads(new Properties());
    }

    public static String vector() throws Exception {
        Vector<Object> v = new Vector<>();
        Key k = new Key();
        Thread[] ts = new Thread[3];
        for (int t = 0; t < ts.length; t++) {
            ts[t] = new Thread(() -> {
                for (int i = 0; i < 20; i++) {
                    v.add(k);
                    v.removeIf(x -> x.hashCode() < 0);
                    v.indexOf(new Key());
                }
            });
            ts[t].start();
        }
        for (Thread t : ts) {
            t.join();
        }
        return String.valueOf(v.size());
    }

    /** A guest subclass of Properties, as Spring and log4j have. */
    public static String propertiesSubclass() throws Exception {
        return twoThreads(new Properties() {
            private static final long serialVersionUID = 1L;
        });
    }

    public static String stringBuffer() throws Exception {
        StringBuffer sb = new StringBuffer();
        Object o = new Object() {
            volatile int n;

            @Override
            public String toString() {
                n++;
                n++;
                return "x";
            }
        };
        Thread[] ts = new Thread[3];
        for (int t = 0; t < ts.length; t++) {
            ts[t] = new Thread(() -> {
                for (int i = 0; i < 20; i++) {
                    sb.append(o);
                }
            });
            ts[t].start();
        }
        for (Thread t : ts) {
            t.join();
        }
        return String.valueOf(sb.length());
    }

    /** A synchronizedMap's views lock the map (its mutex), not themselves. */
    public static String synchronizedMapViews() throws Exception {
        Map<Object, Object> m = Collections.synchronizedMap(new HashMap<>());
        Key k = new Key();
        Thread reader = new Thread(() -> {
            for (int i = 0; i < 20; i++) {
                m.keySet().contains(k);
                m.values().size();
            }
        });
        reader.start();
        String r = twoThreads(m);
        reader.join();
        return r;
    }

    /** Vector's iterators lock their Vector. */
    public static String vectorIterator() throws Exception {
        Vector<Object> v = new Vector<>();
        Key k = new Key();
        v.add(k);
        int[] seen = new int[1];
        Thread reader = new Thread(() -> {
            for (int i = 0; i < 20; i++) {
                for (java.util.Iterator<Object> it = v.iterator(); it.hasNext(); ) {
                    try {
                        it.next();
                    } catch (java.util.ConcurrentModificationException e) {
                        break;
                    }
                }
            }
        });
        reader.start();
        Thread[] ts = new Thread[3];
        for (int t = 0; t < ts.length; t++) {
            ts[t] = new Thread(() -> {
                for (int i = 0; i < 20; i++) {
                    v.indexOf(new Key());
                    v.add(k);
                }
            });
            ts[t].start();
        }
        for (Thread t : ts) {
            t.join();
        }
        reader.join();
        return String.valueOf(v.size() - 1);
    }

    /** Properties.store locks the table in a block, around writes to the guest's Writer. */
    public static String propertiesStore() throws Exception {
        Properties p = new Properties();
        java.io.Writer slow = new java.io.Writer() {
            volatile int n;

            @Override
            public void write(char[] c, int off, int len) {
                for (int i = 0; i < len; i++) {
                    n++;
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Thread storer = new Thread(() -> {
            for (int i = 0; i < 5; i++) {
                try {
                    p.store(slow, "c");
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
        });
        storer.start();
        Thread[] ts = new Thread[3];
        for (int t = 0; t < ts.length; t++) {
            int id = t;
            ts[t] = new Thread(() -> {
                for (int i = 0; i < 20; i++) {
                    p.setProperty(id + "." + i, "v");
                }
            });
            ts[t].start();
        }
        for (Thread t : ts) {
            t.join();
        }
        storer.join();
        return String.valueOf(p.size());
    }
}
