package examples.jdk;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.io.Serializable;
import java.security.Security;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** A collection that the JDK made, written to an {@code ObjectOutputStream}: by itself, in a field, and through {@code replaceObject}. */
public final class WrittenViews {
    private WrittenViews() {}

    static final class Holder implements Serializable {
        private static final long serialVersionUID = 1;
        final Set<String> names;

        Holder(Set<String> names) {
            this.names = names;
        }
    }

    /** As the marshaller of Apache Ignite's, which replaces what it leaves out and asks its superclass for the rest. */
    static final class Replacing extends ObjectOutputStream {
        Replacing(OutputStream out) throws IOException {
            super(out);
            enableReplaceObject(true);
        }

        @Override
        protected Object replaceObject(Object o) throws IOException {
            return super.replaceObject(o);
        }
    }

    /** What each reads back as. */
    public static String written() throws Exception {
        Set<String> names = Security.getAlgorithms("KeyStore"); // An unmodifiable set, which is serializable.
        StringBuilder wrong = new StringBuilder();
        for (boolean replacing : new boolean[] {false, true}) {
            same(wrong, names, (Set<?>) read(names, replacing));
            same(wrong, names, ((Holder) read(new Holder(names), replacing)).names);
            same(wrong, names, (Set<?>) ((List<?>) read(new ArrayList<>(List.of(names)), replacing)).get(0));
        }
        return (names instanceof Serializable) + " " + (wrong.length() == 0 ? "all read back" : wrong);
    }

    /** An exception with a cause and suppressed ones, one of each class outside and the program's, read back. */
    public static String exceptions() throws Exception {
        Exception e = new IllegalStateException("thrown", new Own("cause"));
        e.addSuppressed(new IOException("first"));
        e.addSuppressed(new Own("second"));
        Exception plain = (Exception) read(new IllegalStateException("plain"), false);
        Exception r = (Exception) read(e, false);
        return plain.getMessage() + " " + plain.getSuppressed().length + ", " + r.getMessage() + " " + r.getCause().getMessage() + " "
                + r.getSuppressed()[0].getMessage() + " " + r.getSuppressed()[1].getMessage() + " " + ((Own) r.getSuppressed()[1]).when;
    }

    static final class Own extends Exception {
        private static final long serialVersionUID = 1;
        final Integer when = 7;

        Own(String message) {
            super(message);
        }
    }

    private static void same(StringBuilder wrong, Set<String> names, Set<?> read) {
        if (!new TreeSet<>(names).equals(new TreeSet<>(read))) {
            wrong.append(read).append(';');
        }
    }

    private static Object read(Object o, boolean replacing) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = replacing ? new Replacing(bytes) : new ObjectOutputStream(bytes)) {
            out.writeObject(o);
        }
        return new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).readObject();
    }
}
