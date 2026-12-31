import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.apache.commons.io.*;
import org.apache.commons.io.input.*;

public class CommonsIo {
    public static void main(String[] a) throws Exception {
        File d = Files.createTempDirectory("io").toFile();
        FileUtils.writeLines(new File(d, "x/y/f.txt"), List.of("one", "two", "é"));
        FileUtils.copyDirectory(new File(d, "x"), new File(d, "z"));
        System.out.println(FileUtils.contentEquals(new File(d, "x/y/f.txt"), new File(d, "z/y/f.txt")) + " " + FileUtils.sizeOfDirectory(d) + " " + FileUtils.listFiles(d, new String[] {"txt"}, true).size());
        try (ReversedLinesFileReader r = ReversedLinesFileReader.builder().setFile(new File(d, "x/y/f.txt")).setCharset(StandardCharsets.UTF_8).get()) { System.out.println(r.readLine() + r.readLine()); }
        var lines = Collections.synchronizedList(new ArrayList<String>());
        File g = new File(d, "tail");
        FileUtils.writeStringToFile(g, "a\n", "UTF-8");
        Tailer t = Tailer.builder().setFile(g).setDelayDuration(java.time.Duration.ofMillis(20)).setTailerListener(new TailerListenerAdapter() { @Override public void handle(String l) { lines.add(l); } }).get();
        while (lines.size() < 1) Thread.sleep(10);
        FileUtils.writeStringToFile(g, "b\nc\n", "UTF-8", true);
        while (lines.size() < 3) Thread.sleep(10);
        t.close();
        System.out.println(lines + " " + FilenameUtils.normalize("/a/../b/./c.txt") + " " + FilenameUtils.wildcardMatch("abc.txt", "*c.t?t"));
        FileUtils.deleteDirectory(d);
        System.out.println(d.exists());
        System.exit(0);
    }
}
