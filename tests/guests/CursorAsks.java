import java.io.IOException;

/** Asks the terminal what programs ask it, and prints the answers. */
public class CursorAsks {
    public static void main(String[] args) throws Exception {
        stty("-icanon", "-echo");
        System.out.print("one\n\u001b[32mtwo\u001b[0m");
        System.out.println(" " + asks("\u001b[6n", 'R'));
        System.out.println(asks("\u001b[999;999H\u001b[6n", 'R'));
        System.out.println(asks("\u001b[c", 'c') + " " + asks("\u001b[18t", 't') + " " + asks("\u001b[5n", 'n'));
        // In two parts.
        System.out.print("\u001b[2J\u001b[2;3H\u001b[");
        System.out.println(asks("6n", 'R'));
        stty("sane");
    }

    static String asks(String question, char last) throws IOException {
        System.out.print(question);
        System.out.flush();
        StringBuilder answer = new StringBuilder();
        while (answer.isEmpty() || answer.charAt(answer.length() - 1) != last) answer.append((char) System.in.read());
        return answer.substring(1);
    }

    static void stty(String... modes) throws Exception {
        var command = new java.util.ArrayList<>(java.util.List.of("stty"));
        command.addAll(java.util.List.of(modes));
        new ProcessBuilder(command).redirectInput(ProcessBuilder.Redirect.INHERIT).start().waitFor();
    }
}
