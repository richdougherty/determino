// flags: ; seconds: 120
import java.util.*;

/** What a program is told of the words that ProcessBuilder was given: blanks, quotes, backslashes, an empty one. */
public class Words {
    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            for (int i = 1; i < args.length; i++) {
                System.out.print("<" + args[i] + ">");
            }
            System.out.println();
            return;
        }
        String[] words = {"plain", "two words", "", " ", "a\"b", "a \"b\" c", "\"quoted\"", "\"two words\"", "ends in\\", "ends\\", "a\\\\b", "a\\\"b", "tab\there", "%PATH", "*", "ü€"};
        for (String word : words) {
            List<String> all = List.of(ProcessHandle.current().info().command().get(), "-cp", System.getProperty("java.class.path"), "Words", "child", word, "next");
            String said;
            try {
                Process p = new ProcessBuilder(all).redirectErrorStream(true).start();
                said = new String(p.getInputStream().readAllBytes()).strip() + " " + p.waitFor();
            } catch (Exception e) {
                said = e.toString().replaceAll("\"[^\"]*java[^\"]*\"", "java");
            }
            System.out.println("<" + word + ">: " + said);
        }
    }
}
