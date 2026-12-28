import java.io.InputStream;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

/** Class files that end too early, or don't begin as one does. */
public class Cut {
    static class Small {
        int x = 1;
    }

    static class Defines extends ClassLoader {
        String says(byte[] b) {
            try {
                return "" + defineClass("Cut$Small", b, 0, b.length).getName();
            } catch (LinkageError e) {
                return "" + e;
            }
        }
    }

    public static void main(String[] args) throws Exception {
        byte[] whole;
        try (InputStream in = Cut.class.getResourceAsStream("Cut$Small.class")) {
            whole = in.readAllBytes();
        }
        Map<String, Integer> said = new TreeMap<>();
        for (int n = 0; n <= whole.length; n++) {
            said.merge(new Defines().says(Arrays.copyOf(whole, n)), 1, Integer::sum);
        }
        System.out.println(said.keySet() + " " + (said.size() == 2 && said.containsValue(1)));
        whole[0] = 1;
        System.out.println(new Defines().says(whole));
    }
}
