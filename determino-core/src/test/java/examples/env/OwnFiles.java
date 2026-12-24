package examples.env;

import java.io.File;
import java.io.FileFilter;
import java.io.FileWriter;
import java.io.IOException;
import java.util.function.Predicate;

/** Files of the program's own classes: subclasses of {@code File}, with and without methods of their own. */
public final class OwnFiles {
    private OwnFiles() {}

    static class Plain extends File {
        private static final long serialVersionUID = 1L;

        Plain(String name) {
            super(name);
        }

        boolean holds(int bytes) {
            return exists() && length() == bytes;
        }
    }

    static class Fake extends File {
        private static final long serialVersionUID = 1L;

        Fake(String name) {
            super(name);
        }

        @Override
        public boolean exists() {
            return true;
        }

        @Override
        public long length() {
            return super.length() + 100;
        }

        @Override
        public File[] listFiles(FileFilter filter) {
            return new File[3];
        }

        @Override
        public boolean setWritable(boolean writable, boolean ownerOnly) {
            return super.setWritable(writable, ownerOnly);
        }
    }

    static class Deeper extends Fake {
        private static final long serialVersionUID = 1L;

        Deeper(String name) {
            super(name);
        }

        @Override
        public long length() {
            return super.length() + 1000;
        }
    }

    private static String ask(File f) {
        return f.exists() + " " + f.length();
    }

    public static String all() throws IOException {
        try (FileWriter w = new FileWriter("/tmp/own")) {
            w.write("hi");
        }
        Predicate<Plain> exists = Plain::exists;
        File fake = new Fake("/tmp/none");
        return new Plain("/tmp/own").holds(2)
                + ", " + ask(new Plain("/tmp/own"))
                + ", " + ask(new Plain("/tmp/none"))
                + ", " + ask(fake)
                + ", " + ask(new Deeper("/tmp/own"))
                + ", " + exists.test(new Plain("/tmp/own"))
                + ", " + fake.listFiles((FileFilter) null).length
                + ", " + (fake.listFiles() == null)
                + ", " + new Fake("/tmp/own").setWritable(true, false);
    }
}
