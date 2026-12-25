package probe.io;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;

/** Are "Readme" and "README" one file? By the file system: two on Linux, one on macOS and Windows. */
public class CaseNames {
    public static Object run() throws Exception {
        try (FileOutputStream out = new FileOutputStream("Readme")) {
            out.write('1');
        }
        boolean seen = new File("README").exists();
        boolean made = new File("README").createNewFile();
        return "other case seen: " + seen + ", made anew: " + made + ", names: " + Arrays.toString(new File(".").list())
                + ", equal as File: " + new File("Readme").equals(new File("README"));
    }
}
