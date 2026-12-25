package probe;

import java.io.File;

/** What the operating system of the run says of itself. */
public class OsFacts {
    public static Object run() {
        String nl = System.lineSeparator().replace("\r", "\\r").replace("\n", "\\n");
        return System.getProperty("os.name") + " " + File.separator + " " + File.pathSeparator + " " + nl + " " + new File("a", "b").getPath();
    }
}
