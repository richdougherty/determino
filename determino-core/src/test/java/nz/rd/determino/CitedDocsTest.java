package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Every document the sources and Markdown cite by path is in the repository: the Javadoc ships as it is written, so a
 * pointer to a note that isn't here sends the reader nowhere, as a link in the docs to a page that isn't there does.
 */
class CitedDocsTest {
    /** A document by path, as a source cites it: {@code docs/internals.md}. */
    private static final Pattern CITED = Pattern.compile("docs/[A-Za-z0-9_./-]+\\.md");

    /** A Markdown link's target: {@code (page.md#anchor)}, {@code (../README.md)}. */
    private static final Pattern LINK = Pattern.compile("\\]\\(([^)\\s]+)\\)");

    /** The checkout's root: the directory with the parent pom and the modules. */
    private static Path root() {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
            if (Files.isRegularFile(p.resolve("pom.xml")) && Files.isDirectory(p.resolve("determino-core"))) {
                return p;
            }
        }
        throw new IllegalStateException("no checkout at or above " + Path.of("").toAbsolutePath());
    }

    /** Each document a source cites, main or test, is in the repository. */
    @Test
    void everyDocumentASourceCitesIsHere() throws IOException {
        List<String> missing = new ArrayList<>();
        int cited = 0;
        Map<Path, Path> tree = tree();
        for (Map.Entry<Path, Path> source : tree.entrySet()) {
            String dest = source.getKey().toString().replace('\\', '/');
            if (!dest.endsWith(".java")) {
                continue;
            }
            for (String line : Files.readAllLines(source.getValue())) {
                Matcher m = CITED.matcher(line);
                while (m.find()) {
                    cited++;
                    if (!tree.containsKey(Path.of(m.group()))) {
                        missing.add(dest + ": " + m.group());
                    }
                }
            }
        }
        assertTrue(cited >= 3, "the scan saw " + cited + " citations: it has stopped seeing them");
        assertEquals(List.of(), missing);
    }

    /**
     * A heading, as a link's anchor names it: {@code #what-a-search-costs}. As on GitHub, an underscore inside a word
     * stays ({@code LOST_CONTROL} is {@code #lost_control}); one that marks emphasis goes.
     */
    private static String anchor(String heading) {
        return heading.strip()
                .toLowerCase(java.util.Locale.ROOT)
                .replace("`", "")
                .replace("*", "")
                .replaceAll("(?<![\\p{L}\\p{N}])_|_(?![\\p{L}\\p{N}])", "")
                .replaceAll("[^\\p{L}\\p{N}_ -]", "")
                .replace(" ", "-");
    }

    /**
     * A Javadoc comment is followed by what it describes, not by another Javadoc comment. A member added between a
     * comment and its method leaves the comment to nobody, and the compiler says nothing: 14 had gone that way.
     */
    @Test
    void everyJavadocIsOnADeclaration() throws IOException {
        List<String> orphans = new ArrayList<>();
        int comments = 0;
        for (Map.Entry<Path, Path> f : tree().entrySet()) {
            if (!f.getKey().toString().endsWith(".java")) {
                continue;
            }
            int ended = 0; // The line of the last comment that ended with nothing but blank lines since.
            boolean inside = false;
            List<String> lines = Files.readAllLines(f.getValue());
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i).strip();
                if (!inside && line.startsWith("/**")) {
                    comments++;
                    if (ended > 0) {
                        orphans.add(f.getKey() + ":" + ended);
                    }
                    inside = true;
                }
                if (!line.isEmpty()) {
                    ended = 0;
                }
                if (inside && line.contains("*/")) {
                    inside = false;
                    ended = line.endsWith("*/") ? i + 1 : 0;
                }
            }
        }
        assertTrue(comments > 1000, "the scan saw " + comments + " comments: it has stopped seeing them");
        assertEquals(List.of(), orphans, "comments followed by another: move each to what it describes");
    }

    /** Each heading of a Markdown file, as anchors: outside code fences. */
    private static Set<String> anchors(Path doc) throws IOException {
        Set<String> out = new HashSet<>();
        boolean fenced = false;
        for (String line : Files.readAllLines(doc)) {
            if (line.startsWith("```")) {
                fenced = !fenced;
            } else if (!fenced && line.matches("#{1,6} .*")) {
                out.add(anchor(line.replaceFirst("#{1,6} ", "")));
            }
        }
        return out;
    }

    /** The repository's files, by path from its root, to the file in this checkout. */
    private static Map<Path, Path> tree() throws IOException {
        Path root = root();
        Map<Path, Path> out = new HashMap<>();
        for (Path f : present(root)) {
            Path path = root.relativize(f);
            boolean skipped = false;
            for (Path part : path) {
                skipped |= part.toString().equals("target") || part.toString().equals(".git");
            }
            if (!skipped) {
                out.put(path, f);
            }
        }
        return out;
    }

    /**
     * The regular files under {@code dir}, skipping any that vanish while it is walked: other test JVMs make and
     * delete files in a module's directory as they run ({@code .attach_pid*}, for an agent loaded at run time), and
     * {@link Files#walk} throws on one listed and gone before it is read.
     */
    static List<Path> present(Path dir) throws IOException {
        List<Path> out = new ArrayList<>();
        Files.walkFileTree(dir, new PresentFiles(out));
        return out;
    }

    /** {@link #present}'s visitor: a file gone since it was listed is skipped, any other failure thrown. */
    static final class PresentFiles extends SimpleFileVisitor<Path> {
        private final List<Path> out;

        PresentFiles(List<Path> out) {
            this.out = out;
        }

        @Override
        public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
            if (a.isRegularFile()) {
                out.add(f);
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path f, IOException e) throws IOException {
            if (e instanceof NoSuchFileException) {
                return FileVisitResult.CONTINUE;
            }
            throw e;
        }
    }

    /**
     * A file that vanishes between being listed and being read (seen 2026-12-21: another JVM's
     * {@code .attach_pid*}, while CliTest and SpinsTest ran beside this) is skipped, not an error; a file that can't be
     * read for another reason still is.
     */
    @Test
    void aFileThatVanishesMidWalkIsSkipped() throws IOException {
        List<Path> out = new ArrayList<>();
        PresentFiles v = new PresentFiles(out);
        Path gone = Path.of(".attach_pid1");
        assertEquals(FileVisitResult.CONTINUE, v.visitFileFailed(gone, new NoSuchFileException(gone.toString())));
        assertTrue(out.isEmpty());
        IOException denied = new AccessDeniedException("secret");
        assertEquals(denied, assertThrows(IOException.class, () -> v.visitFileFailed(gone, denied)));
    }

    /**
     * Each Markdown file's links to other files, and to their headings, resolve from where the file is, to files in the
     * repository. A heading is named as GitHub names it (lower case, punctuation
     * dropped, spaces to hyphens); headings that differ only that way would share an anchor there too.
     */
    @Test
    void everyLinkInTheDocsIsToAFileAndHeadingThatIsThere() throws IOException {
        List<String> broken = new ArrayList<>();
        int links = 0;
        Map<Path, Path> tree = tree();
        Set<Path> dirs = new HashSet<>();
        for (Path dest : tree.keySet()) {
            for (Path d = dest.getParent(); d != null; d = d.getParent()) {
                dirs.add(d);
            }
        }
        Map<Path, Set<String>> anchors = new HashMap<>();
        for (Map.Entry<Path, Path> doc : tree.entrySet()) {
            if (!doc.getKey().toString().endsWith(".md")) {
                continue;
            }
            Path from = doc.getKey().getParent() == null ? Path.of("") : doc.getKey().getParent();
            List<String> lines = Files.readAllLines(doc.getValue());
            for (int i = 0; i < lines.size(); i++) {
                Matcher m = LINK.matcher(lines.get(i));
                while (m.find()) {
                    String target = m.group(1);
                    if (target.matches("(https?:|mailto:).*") || target.endsWith("/")) {
                        continue;
                    }
                    links++;
                    String[] parts = target.split("#", 2);
                    Path to = parts[0].isEmpty() ? doc.getKey() : from.resolve(parts[0]).normalize();
                    String at = doc.getKey() + ":" + (i + 1) + ": ";
                    if (!tree.containsKey(to) && !dirs.contains(to)) {
                        broken.add(at + target);
                    } else if (parts.length == 2 && to.toString().endsWith(".md")) {
                        Set<String> there = anchors.computeIfAbsent(to, t -> {
                            try {
                                return anchors(tree.get(t));
                            } catch (IOException e) {
                                throw new java.io.UncheckedIOException(e);
                            }
                        });
                        if (!there.contains(parts[1])) {
                            broken.add(at + "no heading " + target);
                        }
                    }
                }
            }
        }
        assertTrue(links >= 30, "the scan saw " + links + " links: it has stopped seeing them");
        assertEquals(List.of(), broken);
    }
}
