import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;

/** Reads a class's name and a variant of it from its input, runs that, and says what came of it. */
public class Runs {
    public static void main(String[] args) throws Throwable {
        byte[] line = new byte[200];
        int n = System.in.read(line);
        String[] words = new String(line, 0, n, StandardCharsets.US_ASCII).trim().split(" ");
        try {
            Object result = Class.forName("examples." + words[0]).getMethod(words[1], String.class).invoke(null, words[2]);
            System.out.println("gave " + result);
        } catch (InvocationTargetException e) {
            System.out.println("threw " + e.getCause());
        }
    }
}
