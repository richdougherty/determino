import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;

/** What a server does for each request: a thread, an exception with its trace, and a look at the stack. */
public class RepeatsEvents {
    static volatile int turns;

    static class Fails {
        static final int NONE = Integer.parseInt("none");
    }

    public static void main(String[] args) throws Exception {
        int all = args.length > 0 ? Integer.parseInt(args[0]) : 3;
        String last = "";
        for (int i = 0; i < all; i++) {
            Thread t = new Thread(() -> turns++);
            t.start();
            t.join();
            StringWriter text = new StringWriter();
            new IllegalStateException("turn").printStackTrace(new PrintWriter(text));
            List<String> names = StackWalker.getInstance().walk(s -> s.map(f -> f.getMethodName()).toList());
            String fails = "";
            try {
                fails += Fails.NONE;
            } catch (LinkageError e) {
                fails = e.getClass().getSimpleName();
            }
            String absent = "";
            try {
                Class.forName("none.Such");
            } catch (ClassNotFoundException e) {
                absent = e.getMessage();
            }
            last = text.toString().lines().skip(1).findFirst().get().trim() + " " + names + " " + fails + " " + absent;
        }
        System.out.println(turns + " " + last);
    }
}
