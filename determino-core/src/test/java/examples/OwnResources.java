package examples;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarFile;
import java.util.jar.JarInputStream;
import java.util.zip.ZipFile;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.SAXParserFactory;

/** The ways a program reads its own resources, from a directory of the class path and from a jar. */
public class OwnResources {
    private static String text(InputStream in) throws IOException {
        if (in == null) {
            return "none";
        }
        try (in) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        }
    }

    /** Of a class, of loaders, and through a URL, opened by the program or connected to first. */
    public static String directory() throws Exception {
        ClassLoader context = Thread.currentThread().getContextClassLoader();
        URL url = OwnResources.class.getResource("resource.xml");
        URLConnection plain = url.openConnection();
        plain.setUseCaches(false);
        StringBuilder s = new StringBuilder();
        s.append(text(OwnResources.class.getResourceAsStream("resource.xml"))).append(' ');
        s.append(text(OwnResources.class.getResourceAsStream("/examples/resource.xml"))).append(' ');
        s.append(text(context.getResourceAsStream("examples/resource.xml"))).append(' ');
        s.append(text(ClassLoader.getSystemResourceAsStream("examples/resource.xml"))).append(' ');
        s.append(text(url.openStream())).append(' ');
        s.append(text(plain.getInputStream())).append(' ');
        s.append(plain.getContentLength()).append(' ');
        s.append(text(OwnResources.class.getResourceAsStream("absent.xml")));
        return s.toString();
    }

    /** From a jar: the library's of {@code org.junit.jupiter.api.Test}. */
    public static String jar() throws Exception {
        String entry = "/org/junit/jupiter/api/Test.class";
        URL url = org.junit.jupiter.api.Test.class.getResource(entry);
        JarURLConnection jar = (JarURLConnection) url.openConnection();
        jar.setUseCaches(false);
        int size = jar.getInputStream().readAllBytes().length;
        boolean same = size == org.junit.jupiter.api.Test.class.getResourceAsStream(entry).readAllBytes().length
                && size == jar.getContentLength();
        try (var file = ((JarURLConnection) url.openConnection()).getJarFile()) {
            return (size > 100) + " " + same + " " + (file.getEntry(jar.getEntryName()).getSize() == size);
        }
    }

    /** The JDK's code opens it by the URL's text. */
    public static String parsed() throws Exception {
        String url = OwnResources.class.getResource("resource.xml").toString();
        StringBuilder s = new StringBuilder();
        s.append(DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(url)
                .getDocumentElement()
                .getTextContent());
        SAXParserFactory.newInstance().newSAXParser().parse(url, new org.xml.sax.helpers.DefaultHandler() {
            @Override
            public void startElement(String uri, String local, String name, org.xml.sax.Attributes attributes) {
                s.append(' ').append(name);
            }
        });
        return s.toString();
    }

    /** A URL of the run's own disk, opened by the JDK's code, is no file of the host's. */
    public static String ownDisk() throws Exception {
        File file = new File("/tmp/resources-own-disk.xml");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write("<mine>1</mine>".getBytes(StandardCharsets.UTF_8));
        }
        String name = DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(file.toURI().toString())
                .getDocumentElement()
                .getTagName();
        file.delete();
        return name;
    }

    /** A file the host has and the run hasn't, through the JDK's code. */
    public static String hostsFile() throws Exception {
        try {
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse("file:/etc/passwd");
            return "read";
        } catch (java.io.FileNotFoundException e) {
            return "not there";
        }
    }

    private static File file() throws Exception {
        return new File(OwnResources.class.getResource("resource.xml").toURI());
    }

    /** As files: a library that scans the class path makes a {@code File} or {@code Path} of a resource's URL. */
    public static String files() throws Exception {
        File file = file();
        File directory = file.getParentFile();
        StringBuilder s = new StringBuilder();
        s.append(file.isFile()).append(' ').append(file.length()).append(' ');
        s.append(directory.isDirectory()).append(' ');
        s.append(List.of(directory.list()).contains("resource.xml")).append(' ');
        s.append(directory.getParentFile().getParentFile().isDirectory()).append(' ');
        s.append(new File(directory, "absent.xml").exists()).append(' ');
        s.append(text(new FileInputStream(file))).append(' ');
        s.append(Files.readAllBytes(file.toPath()).length).append(' ');
        try (var walk = Files.walk(directory.toPath())) {
            s.append(walk.anyMatch(p -> p.endsWith("resource.xml")));
        }
        return s.toString();
    }

    /** What the run writes there is the run's: a new file, and one of the class path's changed and deleted. */
    public static String written() throws Exception {
        File file = file();
        File made = new File(file.getParentFile(), "made-by-the-run.txt");
        Files.writeString(made.toPath(), "made");
        Files.writeString(file.toPath(), "<changed/>");
        String s = Files.readString(made.toPath()) + " " + text(new FileInputStream(file)) + " " + file.delete() + " "
                + file.exists();
        return s + " " + List.of(file.getParentFile().list()).contains("resource.xml");
    }

    /** A jar of the class path's, by the JDK's own classes for one. */
    public static String jarFile() throws Exception {
        String path = org.junit.jupiter.api.Test.class.getResource("Test.class").getPath();
        File jar = new File(new URI(path.substring(0, path.indexOf('!'))));
        String entry = "org/junit/jupiter/api/Test.class";
        try (JarFile j = new JarFile(jar);
                ZipFile z = new ZipFile(jar.getPath(), StandardCharsets.UTF_8);
                JarInputStream in = new JarInputStream(new FileInputStream(jar))) {
            return j.stream().anyMatch(e -> e.getName().equals(entry)) + " "
                    + (z.getInputStream(z.getEntry(entry)).readAllBytes().length > 100) + " "
                    + (in.getNextEntry() != null);
        }
    }

    /** A jar of the class path's as a file system, by its URI and by its path; and what is written there is refused. */
    public static String jarFileSystem() throws Exception {
        String url = org.junit.jupiter.api.Test.class.getResource("Test.class").toString();
        URI uri = new URI(url.substring(0, url.indexOf('!')));
        Path jar = Path.of(new URI(uri.getRawSchemeSpecificPart()));
        String entry = "/org/junit/jupiter/api/Test.class";
        List<String> found = new java.util.ArrayList<>();
        try (FileSystem fs = FileSystems.newFileSystem(uri, java.util.Map.of())) {
            Files.walkFileTree(fs.getPath("/org/junit/jupiter/api"), new java.nio.file.SimpleFileVisitor<Path>() {
                @Override
                public java.nio.file.FileVisitResult visitFile(
                        Path p, java.nio.file.attribute.BasicFileAttributes a) {
                    if (p.toString().endsWith("/Test.class")) {
                        found.add(p + " " + (a.size() > 100));
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
            found.add("the same " + (FileSystems.getFileSystem(uri) == fs));
            try {
                FileSystems.newFileSystem(uri, java.util.Map.of());
            } catch (java.nio.file.FileSystemAlreadyExistsException e) {
                found.add("open already");
            }
            Path copy = Path.of("/tmp/from-a-jar.class");
            Files.deleteIfExists(copy);
            Files.copy(fs.getPath(entry), copy);
            found.add("copied " + (Files.size(copy) == Files.size(fs.getPath(entry))));
            Files.delete(copy);
        }
        try {
            FileSystems.getFileSystem(uri);
        } catch (java.nio.file.FileSystemNotFoundException e) {
            found.add("closed");
        }
        try (FileSystem fs = FileSystems.newFileSystem(jar)) {
            found.add("by its path " + Files.exists(fs.getPath(entry)) + " " + Files.exists(fs.getPath("/absent")));
        }
        return String.join(", ", found);
    }

    /** What a program writes into a jar of the class path's doesn't reach it: the host's jar is read-only in a run. */
    public static String writeIntoAJar(String jar) throws Exception {
        try (FileSystem fs = FileSystems.newFileSystem(Path.of(jar))) {
            if (!fs.isReadOnly()) {
                return "writable"; // And not tried: the jar is the developer's.
            }
            Files.writeString(fs.getPath("/mine.txt"), "mine");
            return "written";
        } catch (java.nio.file.ReadOnlyFileSystemException e) {
            return "read-only";
        }
    }

    public static String absentJar() throws Exception {
        try (JarFile j = new JarFile(new File("/tmp/absent.jar"))) {
            return j.getName();
        } catch (NoSuchFileException e) {
            return e.getMessage();
        }
    }

    /** A class loader that looks in a directory of the host's, off the class path. */
    public static String hostsDirectory(String url) throws Exception {
        try (URLClassLoader l = new URLClassLoader(new URL[] {new URL(url)}, null)) {
            return "" + (l.getResource("a.txt") != null);
        }
    }

    /** One that looks in a directory the run made. */
    public static String ownDirectory() throws Exception {
        File directory = new File("/tmp/resources-own");
        directory.mkdir();
        Files.writeString(new File(directory, "a.txt").toPath(), "a");
        try (URLClassLoader l = new URLClassLoader(new URL[] {directory.toURI().toURL()}, null)) {
            return text(l.getResourceAsStream("a.txt"));
        }
    }

    /** One that looks where there is nothing. */
    public static String nowhere() throws Exception {
        try (URLClassLoader l = new URLClassLoader(new URL[] {new URL("file:/tmp/no-such-directory/")}, null)) {
            return text(l.getResourceAsStream("a.txt"));
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println(directory());
        System.out.println(jar());
        System.out.println(parsed());
        System.out.println(ownDisk());
    }

    /** Spring Boot asks each entry of the class path whether it is a jar with web resources, a directory too. */
    public static String directoryAsAJar() {
        try {
            new java.util.jar.JarFile(new java.io.File("/tmp")).close();
            return "opened";
        } catch (java.io.IOException e) {
            return e.toString();
        }
    }
}
