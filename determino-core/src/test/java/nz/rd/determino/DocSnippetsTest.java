package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The docs' code blocks are copies of code that compiles and runs, so they can't drift from the API.
 *
 * <p>A block copied from code has a marker on the line before its fence: {@code <!-- snippet: PATH#NAME -->}. PATH is
 * from the checkout's root. In a {@code .java} file the copy is the lines between {@code // doc:begin NAME} and
 * {@code // doc:end NAME}, less their common indent; the test around them runs the code and asserts what the doc says
 * of it. In a {@code .md} file it is the block whose fence follows {@code <!-- doc:name NAME -->} (the README's example,
 * which {@code PublicReadmeTest} runs, can be copied into another page this way).
 *
 * <p>In the pages under {@code docs/} every {@code java} block is either a snippet, or named ({@code PublicReadmeTest}
 * runs those of the README and docs/start.md), or says why it isn't, with {@code <!-- fragment: REASON -->} (a part of a
 * class, a body left out), so a new example can't go untested by accident.
 *
 * <p>To copy the code into the docs after changing it: {@code scripts/snippets.sh}, which runs this test with
 * {@code -Ddetermino.internal.snippets.write=true}.
 */
class DocSnippetsTest {
    private static final Pattern SNIPPET = Pattern.compile("^<!-- snippet: (\\S+)#(\\S+) -->$");
    private static final Pattern FRAGMENT = Pattern.compile("^<!-- fragment: .+ -->$");
    private static final Pattern NAME = Pattern.compile("^<!-- doc:name (\\S+) -->$");

    private static final List<String> PAGES = List.of("start.md", "guide.md", "memory.md", "reference.md", "internals.md");

    /** The checkout's root. */
    private static Path root() {
        return Files.isRegularFile(Path.of("docs", "start.md")) ? Path.of("") : Path.of("..");
    }

    /** The documents whose blocks may be snippets: the README and the pages. */
    private static List<Path> docs() throws IOException {
        List<Path> out = new ArrayList<>();
        out.add(root().resolve("README.md"));
        for (String page : PAGES) {
            out.add(root().resolve(Path.of("docs", page)));
        }
        return out;
    }

    /** The documents where every java block must be a snippet or a fragment. */
    private static boolean strict(Path doc) {
        return PAGES.stream().anyMatch(p -> doc.endsWith(Path.of("docs", p)));
    }

    /** The region NAME of a source file, as the doc should show it. */
    static String region(Path file, String name) throws IOException {
        List<String> lines = Files.readAllLines(file);
        if (file.toString().endsWith(".md")) {
            for (int i = 0; i + 1 < lines.size(); i++) {
                Matcher m = NAME.matcher(lines.get(i));
                if (m.matches() && m.group(1).equals(name)) {
                    return String.join("\n", body(lines, i + 1)) + "\n";
                }
            }
            throw new AssertionError(file + ": no <!-- doc:name " + name + " --> before a fence");
        }
        int begin = -1;
        int end = -1;
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i).strip();
            if (l.equals("// doc:begin " + name)) {
                begin = i + 1;
            } else if (l.equals("// doc:end " + name)) {
                end = i;
            }
        }
        if (begin < 0 || end < begin) {
            throw new AssertionError(file + ": no // doc:begin " + name + " ... // doc:end " + name);
        }
        List<String> region = lines.subList(begin, end);
        int indent = region.stream()
                .filter(l -> !l.isBlank())
                .mapToInt(l -> l.length() - l.stripLeading().length())
                .min()
                .orElse(0);
        StringBuilder b = new StringBuilder();
        for (String l : region) {
            b.append(l.isBlank() ? "" : l.substring(indent).stripTrailing()).append('\n');
        }
        return b.toString();
    }

    /** The lines of the block whose fence is at {@code fence}, without the fences. */
    private static List<String> body(List<String> lines, int fence) {
        if (!lines.get(fence).startsWith("```")) {
            throw new AssertionError("no fence at line " + (fence + 1));
        }
        int close = fence + 1;
        while (close < lines.size() && !lines.get(close).startsWith("```")) {
            close++;
        }
        return lines.subList(fence + 1, close);
    }

    @Test
    void everySnippetIsACopyOfTheCodeItNames() throws IOException {
        boolean write = Boolean.getBoolean("determino.internal.snippets.write");
        List<String> problems = new ArrayList<>();
        int snippets = 0;
        for (Path doc : docs()) {
            List<String> lines = new ArrayList<>(Files.readAllLines(doc));
            boolean changed = false;
            for (int i = 0; i < lines.size(); i++) {
                if (!lines.get(i).startsWith("```")) {
                    continue;
                }
                String before = i > 0 ? lines.get(i - 1) : "";
                Matcher m = SNIPPET.matcher(before);
                int close = i + 1 + body(lines, i).size();
                if (m.matches()) {
                    snippets++;
                    String want = region(root().resolve(m.group(1)), m.group(2));
                    String have = String.join("\n", body(lines, i)) + "\n";
                    if (!want.equals(have)) {
                        if (write) {
                            List<String> next = new ArrayList<>(lines.subList(0, i + 1));
                            next.addAll(List.of(want.split("\n", -1)).subList(0, want.split("\n", -1).length - 1));
                            next.addAll(lines.subList(close, lines.size()));
                            lines = next;
                            changed = true;
                            close = i + 1 + body(lines, i).size();
                        } else {
                            problems.add(doc + ":" + (i + 1) + ": not a copy of " + m.group(1) + "#" + m.group(2)
                                    + " (scripts/snippets.sh copies it)\n--- doc\n" + have + "--- code\n" + want);
                        }
                    }
                } else if (strict(doc) && lines.get(i).equals("```java") && !FRAGMENT.matcher(before).matches()
                        && !NAME.matcher(before).matches()) {
                    problems.add(doc + ":" + (i + 1)
                            + ": a java block that is neither <!-- snippet: PATH#NAME --> nor <!-- fragment: REASON -->");
                }
                i = close; // past the closing fence
            }
            if (changed) {
                Files.writeString(doc, String.join("\n", lines) + "\n");
            }
        }
        assertEquals(List.of(), problems);
        if (snippets == 0) {
            throw new AssertionError("no snippets found: the markers have stopped being seen");
        }
    }
}
