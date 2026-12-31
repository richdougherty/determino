import java.lang.module.ModuleFinder;

/** The files of one of the JDK's modules, in the order in which its reader has them. */
public class Listed {
    public static void main(String[] a) throws Exception {
        try (var reader = ModuleFinder.ofSystem().find("java.logging").get().open()) {
            var names = reader.list().toList();
            System.out.println(names.size() + " files, hash " + names.hashCode() + ": " + names.subList(0, 3));
            System.out.println(names.stream().allMatch(n -> reader(reader, n)));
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
