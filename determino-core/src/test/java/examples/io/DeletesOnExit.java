package examples.io;

import java.io.File;
import java.io.IOException;

/** A process that asks for its files to go as it ends, and another on the same machine that looks afterwards. */
public final class DeletesOnExit {
    private DeletesOnExit() {}

    private static final File DIRECTORY = new File("/lock");
    private static final File LOCK = new File(DIRECTORY, "process.lck");
    private static final File LATE = new File("/late");

    /** The directory is named first, so it goes last, when it is empty. A hook still sees the files, and names another. */
    public static void work(String end) throws IOException {
        DIRECTORY.mkdir();
        DIRECTORY.deleteOnExit();
        LOCK.createNewFile();
        LOCK.deleteOnExit();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                LATE.createNewFile();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            LATE.deleteOnExit();
            System.out.println("the hook sees the lock: " + LOCK.exists());
        }));
        switch (end) {
            case "exit" -> System.exit(0);
            case "halt" -> Runtime.getRuntime().halt(0);
            default -> {}
        }
    }

    /** With no hook at all. */
    public static void workWithoutAHook() throws IOException {
        DIRECTORY.mkdir();
        DIRECTORY.deleteOnExit();
        LATE.createNewFile();
        LATE.deleteOnExit();
    }

    public static void look() {
        System.out.println("left: " + DIRECTORY.exists() + " " + LOCK.exists() + " " + LATE.exists());
    }
}
