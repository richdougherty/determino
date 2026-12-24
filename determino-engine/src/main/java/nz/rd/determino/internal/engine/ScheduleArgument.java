package nz.rd.determino.internal.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/**
 * A schedule as a command line or a system property gives it ({@code --replay}, {@code -Ddetermino.replay}): the name of
 * a file that holds one, or the schedule's own text, as it is or on one line.
 */
public final class ScheduleArgument {
    private ScheduleArgument() {}

    /** The text of the schedule that {@code given} is or names. */
    public static String text(String given) throws IOException {
        if (given.contains("\n")) {
            return given;
        }
        if (given.length() < 4096) {
            try {
                Path file = Path.of(given.strip());
                if (Files.isRegularFile(file)) {
                    return Files.readString(file);
                }
            } catch (InvalidPathException e) {
                // A schedule, not a name this system takes for a file.
            }
        }
        return ofOneLine(given);
    }

    /** {@code text} on one line: a backslash as {@code \\\\}, a line's end as {@code \\n}. */
    public static String oneLine(String text) {
        return text.replace("\\", "\\\\").replace("\n", "\\n");
    }

    /** What {@link #oneLine} made back into the text; and what a Java string literal's inside is: {@code \"} too, and {@code \t}. */
    public static String ofOneLine(String line) {
        StringBuilder sb = new StringBuilder(line.length());
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '\\' && i + 1 < line.length()) {
                char e = line.charAt(++i);
                sb.append(e == 'n' ? '\n' : e == 't' ? '\t' : e); // and \\ and \"
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }
}
