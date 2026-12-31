import java.lang.module.ModuleFinder;

import com.sun.management.UnixOperatingSystemMXBean;

/** The files of one of the JDK's modules, in the order in which its reader has them. To read them opens none of the machine's. */
public class Listed {
    public static void main(String[] a) throws Exception {
        var system = (UnixOperatingSystemMXBean) java.lang.management.ManagementFactory.getOperatingSystemMXBean();
        long open = system.getOpenFileDescriptorCount();
        try (var reader = ModuleFinder.ofSystem().find("java.logging").get().open()) {
            var names = reader.list().toList();
            System.out.println(names.size() + " files, hash " + names.hashCode() + ": " + names.subList(0, 3));
            System.out.println(names.stream().allMatch(n -> reader(reader, n)));
            for (String n : new String[] {"/module-info.class", "module-info.class/", "java//util/logging/Level.class",
                    "java/./util/logging/Level.class", "java/util/../util/logging/Level.class", "java/util/logging/Level.class"}) {
                System.out.println(n + " " + reader.find(n) + " " + reader.open(n).isPresent() + " " + reader.read(n).isPresent());
            }
            System.out.println(system.getOpenFileDescriptorCount() - open + " more open files");
            reader.close();
            reader.list();
        } catch (java.io.IOException e) {
            System.out.println(e);
        }
    }

    static boolean reader(java.lang.module.ModuleReader r, String name) {
        try {
            return r.find(name).isPresent() && r.open(name).get().readAllBytes().length > 0;
        } catch (java.io.IOException e) {
            return false;
        }
    }
}
