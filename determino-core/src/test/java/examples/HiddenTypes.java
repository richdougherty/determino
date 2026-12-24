package examples;

import examples.hidden.Functions;
import examples.hidden.Machine;
import examples.hidden.Shapes;

/** Reads fields whose type is a package-private interface in another package, and passes them on. */
public class HiddenTypes {
    public static String main0() {
        return Shapes.describe(Shapes.SQUARE) + "," + Shapes.describe(Shapes.current);
    }

    /** Its fields' type is a class that this package can't name. */
    static class Own extends Machine {
        String after() {
            setPart();
            String field = part == null ? "none" : "part";
            Object[] before = parts;
            setElement();
            return field + ", " + (parts[1] == null ? "none" : "part") + (before == parts ? "" : ", another array");
        }

        void set() {
            setPart();
            setSpare();
        }

        String saw() {
            return (spare == null ? "0" : "1") + (part == null ? "0" : "1");
        }

        void element() {
            setPart();
            setElement();
        }

        String sawElement() {
            return (parts[1] == null ? "0" : "1") + (part == null ? "0" : "1");
        }
    }

    /** Static members that a class this package can't name declares: its initialisation alone. */
    public static String inherited(boolean fieldFirst) {
        int first = fieldFirst ? Functions.calls : Functions.next();
        Functions.calls += 10;
        return Functions.order + "" + first + " " + Functions.next();
    }

    /** A thread reads what it has just written. */
    public static String own() {
        return new Own().after();
    }

    /** The same, of classes that the program's own class loader defines, though the class path has them too. */
    public static String ownInAnotherLoader() throws Exception {
        ClassLoader childFirst = new ClassLoader(HiddenTypes.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.startsWith("examples.")) {
                    return super.loadClass(name, resolve);
                }
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) {
                    return loaded;
                }
                try (java.io.InputStream in = HiddenTypes.class.getResourceAsStream("/" + name.replace('.', '/') + ".class")) {
                    byte[] file = in.readAllBytes();
                    return defineClass(name, file, 0, file.length);
                } catch (java.io.IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        };
        return (String) childFirst.loadClass("examples.HiddenTypes").getMethod("own").invoke(null);
    }

    /** One thread writes two fields, or a field and an element; another reads them, the later one first. */
    public static String race(boolean element) throws InterruptedException {
        Own shared = new Own();
        String[] saw = new String[1];
        Thread writer = new Thread(element ? shared::element : shared::set);
        Thread reader = new Thread(() -> saw[0] = element ? shared.sawElement() : shared.saw());
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return saw[0];
    }
}
