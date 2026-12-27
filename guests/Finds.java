import java.io.File;
import java.io.IOException;

/** Which of these programs are there to be started, and why the others aren't. Before a semicolon stands a directory for it. */
public class Finds {
    public static void main(String[] args) {
        for (String arg : args) {
            String[] parts = arg.split(";", -1);
            ProcessBuilder b = new ProcessBuilder(parts[parts.length - 1]);
            if (parts.length > 1) {
                b.directory(new File(parts[0]));
            }
            String how = "starts";
            try {
                b.start();
            } catch (IOException e) {
                how = e.getCause().getMessage().replaceAll("CreateProcess error=([0-9]+),.*", "$1");
            }
            System.out.println("<" + arg + ">: " + how);
        }
    }
}
