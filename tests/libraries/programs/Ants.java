import java.io.*;
import java.nio.file.*;
import java.util.zip.*;
import org.apache.tools.ant.*;

/** A build: folders, copying with a filter, compiling with the JDK's compiler, a jar, a checksum, and one that isn't made again. */
public class Ants {
    public static void main(String[] a) throws Exception {
        Path d = Files.createTempDirectory("ant");
        Files.createDirectories(d.resolve("src"));
        Files.writeString(d.resolve("src/A.java"), "public class A { }\n");
        Files.writeString(d.resolve("src/a.txt"), "for @who@\n");
        Files.writeString(d.resolve("build.xml"), """
                <project default="jar">
                  <target name="copy"><copy todir="out"><fileset dir="src" includes="*.txt"/><filterset><filter token="who" value="ann"/></filterset></copy></target>
                  <target name="compile" depends="copy"><javac srcdir="src" destdir="out" includeantruntime="false" release="21"/></target>
                  <target name="jar" depends="compile"><jar destfile="a.jar" basedir="out"/><checksum file="out/a.txt" property="sum"/><touch file="done"/></target>
                </project>""");
        for (int i = 0; i < 2; i++) {
            Project p = new Project();
            p.setBaseDir(d.toFile());
            p.addBuildListener(new BuildListener() {
                @Override public void targetFinished(BuildEvent e) { System.out.println(e.getTarget().getName() + " " + (e.getException() == null ? "ok" : e.getException())); }
                @Override public void messageLogged(BuildEvent e) { if (e.getPriority() <= Project.MSG_INFO) System.out.println(e.getMessage().replace(d.toString(), "D").replace(File.separatorChar, '/')); }
                @Override public void buildStarted(BuildEvent e) { } @Override public void buildFinished(BuildEvent e) { }
                @Override public void targetStarted(BuildEvent e) { } @Override public void taskStarted(BuildEvent e) { } @Override public void taskFinished(BuildEvent e) { }
            });
            p.init();
            ProjectHelper.configureProject(p, d.resolve("build.xml").toFile());
            p.executeTarget("jar");
            System.out.println(p.getProperty("sum"));
        }
        try (ZipFile z = new ZipFile(d.resolve("a.jar").toFile())) { z.stream().map(ZipEntry::getName).sorted().forEach(System.out::println); }
    }
}
