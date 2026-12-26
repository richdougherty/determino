import java.util.List;
import java.util.ServiceLoader;
import java.util.spi.ToolProvider;

/** The program's class loader, the files beside its classes, and providers of services, its own and the JDK's modules'. */
public class Loads {
    public static class Runs implements Runnable {
        static {
            System.out.println("a provider begins");
        }

        public void run() {}

        public String toString() {
            return "the provider";
        }
    }

    public static void main(String[] args) throws Exception {
        ClassLoader l = Loads.class.getClassLoader();
        System.out.println(l.getClass() + " " + l.getName() + " " + (l == ClassLoader.getSystemClassLoader()));
        System.out.println(l == Thread.currentThread().getContextClassLoader());
        System.out.println(l.getParent().getName() + " " + l.getParent().getParent() + " " + String.class.getClassLoader());
        System.out.println(new Loads[0].getClass().getClassLoader().getName() + " " + int[].class.getClassLoader());
        Runnable r = () -> {};
        System.out.println(r.getClass().getClassLoader().getName());
        System.out.println(l.loadClass("Loads$Runs") + " " + l.loadClass("java.lang.String"));
        for (String none : List.of("Nope", "no.Such", "[I")) {
            try {
                System.out.println(l.loadClass(none));
            } catch (ClassNotFoundException e) {
                System.out.println(e);
            }
        }
        try {
            System.out.println(l.getParent().loadClass("Loads"));
        } catch (ClassNotFoundException e) {
            System.out.println(e);
        }
        for (String name : List.of("int", "java/lang/String", "[I", "[Ljava.lang.String;", "[Nope", "", "void")) {
            try {
                System.out.println(Class.forName(name));
            } catch (ClassNotFoundException e) {
                System.out.println(e);
            }
        }
        System.out.println(String.class.getPackage() + "|" + Loads.class.getPackage() + "|" + near.Near.class.getPackage());

        System.out.print(new String(Loads.class.getResourceAsStream("loads.txt").readAllBytes()));
        System.out.print(new String(l.getResourceAsStream("loads.txt").readAllBytes()));
        System.out.println(l.getResource("loads.txt").getProtocol() + " " + l.getResource("none") + " " + Loads.class.getResourceAsStream("none"));

        ServiceLoader<Runnable> own = ServiceLoader.load(Runnable.class);
        System.out.println(own.stream().count());
        System.out.println(own.findFirst().get());
        System.out.println(ServiceLoader.loadInstalled(Runnable.class).findFirst());
        // Which of the modules comes first isn't said anywhere.
        System.out.println(ServiceLoader.load(ToolProvider.class).stream().map(p -> p.get().name()).sorted().toList());
        System.out.println(ServiceLoader.loadInstalled(ToolProvider.class).stream().count());
    }
}
