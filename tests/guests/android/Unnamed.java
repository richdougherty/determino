import java.util.List;
import java.util.stream.Collectors;

/** Compiled without its source file's name: a trace has a name for it all the same, and a walk of the stack has none. */
public class Unnamed {
    static List<StackWalker.StackFrame> frames() {
        return StackWalker.getInstance().walk(all -> all.collect(Collectors.toList()));
    }

    public static void main(String[] args) {
        for (StackWalker.StackFrame frame : frames()) {
            System.out.println(frame.getMethodName() + " " + frame.getFileName() + " " + frame.getLineNumber());
            System.out.println(frame);
        }
        StackTraceElement top = new Throwable().getStackTrace()[0];
        System.out.println(top.getFileName() + " " + top.getLineNumber());
        System.out.println(top);
    }
}
