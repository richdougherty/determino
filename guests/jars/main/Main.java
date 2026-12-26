package main;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.ServiceLoader;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/** A program in a jar, with another beside it that its manifest names. */
public class Main {
    static String root;

    static String shown(Object url) {
        return String.valueOf(url).replace(root, "");
    }

    static void of(Class<?> c) {
        Package p = c.getPackage();
        System.out.println(c.getName() + " " + c.getClassLoader().getName() + " "
            + shown(c.getProtectionDomain().getCodeSource().getLocation()));
        System.out.println(p + " " + p.getImplementationTitle() + " " + p.getImplementationVersion() + " " + p.isSealed());
    }

    static void open() throws IOException {
        try (JarFile jar = new JarFile(new java.io.File(root, "lib/dep.jar"), true, ZipFile.OPEN_READ, JarFile.runtimeVersion())) {
            Manifest m = jar.getManifest();
            System.out.println(m.getMainAttributes().getValue("Implementation-Title") + " " + jar.isMultiRelease());
            for (var e : Collections.list(jar.entries())) {
                System.out.println(e + " " + e.getSize() + " " + (e.getMethod() == 8));
            }
            jar.versionedStream().filter(e -> e.getName().contains("Where")).forEach(e ->
                System.out.println(e.getName() + " " + e.getRealName()));
            System.out.println(jar.getEntry("dep") + " " + jar.getEntry("nothing"));
        }
        Path bad = Files.createTempFile("bad", ".jar");
        for (String s : new String[] {"", "not a jar, but longer than the least that a jar has"}) {
            Files.writeString(bad, s);
            try {
                new ZipFile(bad.toFile()).close();
            } catch (ZipException e) {
                System.out.println(e.getMessage());
            }
        }
        Files.delete(bad);
    }

    static void files() throws IOException {
        Path made = Files.createTempDirectory("made").resolve("new.zip");
        try (var zip = FileSystems.newFileSystem(made, java.util.Map.of("create", "true"))) {
            Files.createDirectory(zip.getPath("/d"));
            Files.writeString(zip.getPath("/d/a.txt"), "within a zip ".repeat(9));
        }
        try (var zip = FileSystems.newFileSystem(made)) {
            System.out.println(Files.readString(zip.getPath("/d/a.txt")).length() + " " + Files.size(zip.getPath("d/a.txt")));
            try (var all = Files.walk(zip.getPath("/"))) {
                all.forEach(System.out::println);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        URL own = Main.class.getProtectionDomain().getCodeSource().getLocation();
        root = own.getPath().substring(0, own.getPath().lastIndexOf('/') + 1);
        of(Main.class);
        of(dep.Where.class);
        System.out.println(dep.Where.of());
        System.out.println(Main.class == Class.forName("main.Main") ? "one" : "two");
        System.out.println(shown(Main.class.getResource("words.txt")));
        try (var in = Main.class.getResourceAsStream("/dep/words.txt")) {
            System.out.print(new String(in.readAllBytes()));
        }
        for (URL u : Collections.list(Main.class.getClassLoader().getResources("META-INF/MANIFEST.MF"))) {
            System.out.println(shown(u));
        }
        for (Runnable r : ServiceLoader.load(Runnable.class)) {
            r.run();
        }
        try {
            Class.forName("dep.Absent");
        } catch (ClassNotFoundException e) {
            System.out.println(e);
        }
        open();
        files();
        URL lib = new URL(own, "lib/dep.jar");
        try (var loader = new URLClassLoader("mine", new URL[] {lib}, null)) {
            Class<?> c = loader.loadClass("dep.Where");
            System.out.println(c.getMethod("of").invoke(null) + " " + (c == dep.Where.class) + " " + c.getClassLoader().getName());
        }
        new dep.Where().fail();
    }
}
