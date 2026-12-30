import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32C;

/** Each method has the JDK do something that a JVM may have code of its own for, and `round` does each once. */
public class Uses {
    static final byte[] BYTES = "Some bytes, and a few more".getBytes(StandardCharsets.ISO_8859_1);
    static final byte[] OTHERS = "Some bytes, and a new more".getBytes(StandardCharsets.ISO_8859_1);
    static final String TEXT = new String(BYTES, StandardCharsets.ISO_8859_1);
    static final String OTHER = new String(OTHERS, StandardCharsets.ISO_8859_1);
    static final String WIDE = TEXT + "\u20ac";

    static int hashes() {
        return Arrays.hashCode(BYTES);
    }

    static int differ() {
        return Arrays.mismatch(BYTES, OTHERS);
    }

    static boolean same() {
        return Arrays.equals(BYTES, OTHERS);
    }

    static long sums() {
        CRC32C sum = new CRC32C();
        sum.update(BYTES, 0, BYTES.length);
        return sum.getValue();
    }

    static int decodes() {
        return new String(BYTES, StandardCharsets.UTF_8).length();
    }

    static int finds() {
        return TEXT.indexOf('w');
    }

    static int findsText() {
        return TEXT.indexOf("few");
    }

    static int findsWide() {
        return WIDE.indexOf('w');
    }

    static int findsWideText() {
        return WIDE.indexOf("e\u20ac");
    }

    static int compares() {
        return TEXT.compareTo(OTHER);
    }

    static int widens() {
        char[] to = new char[TEXT.length()];
        TEXT.getChars(0, to.length, to, 0);
        return to[1];
    }

    static String round() {
        StringBuilder said = new StringBuilder();
        said.append(hashes()).append('\n');
        said.append(differ()).append('\n');
        said.append(same()).append('\n');
        said.append(sums()).append('\n');
        said.append(decodes()).append('\n');
        said.append(finds()).append('\n');
        said.append(findsText()).append('\n');
        said.append(findsWide()).append('\n');
        said.append(findsWideText()).append('\n');
        said.append(compares()).append('\n');
        said.append(widens()).append('\n');
        return said.toString();
    }

    public static void main(String[] args) {
        // The first time links it all.
        String said = round();
        System.out.print(said.equals(again()) ? said : "not the same twice\n");
    }

    static String again() {
        return round();
    }
}
