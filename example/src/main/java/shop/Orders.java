package shop;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Keeps a list of orders in a file, which is there whole or not at all: if the power fails too. */
public class Orders {
    private static final Path FILE = Path.of("orders"), NEXT = Path.of("orders.new");

    /** {@code sync} false: the fault. The new name can reach the disk before the content does. */
    public static void save(String orders, boolean sync) throws IOException {
        try (FileOutputStream out = new FileOutputStream(NEXT.toFile())) {
            out.write(orders.getBytes());
            if (sync) {
                out.getFD().sync();
            }
        }
        Files.move(NEXT, FILE, StandardCopyOption.ATOMIC_MOVE);
    }

    /** Null: none were saved yet. */
    public static String load() throws IOException {
        return Files.exists(FILE) ? Files.readString(FILE) : null;
    }
}
