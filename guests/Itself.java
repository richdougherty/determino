import java.time.Duration;
import java.util.List;

/** What a program can find out about its own process. */
public class Itself {
    interface Does {
        Object it() throws Exception;
    }

    static void says(String what, Does does) {
        try {
            System.out.println(what + ": " + does.it());
        } catch (Exception e) {
            System.out.println(what + ": " + e);
        }
    }

    public static void main(String[] args) {
        ProcessHandle me = ProcessHandle.current();
        ProcessHandle.Info info = me.info();
        says("program", () -> info.command().get().replace('\\', '/').replaceAll(".*/", ""));
        List<String> given = info.arguments().map(List::of).orElse(List.of());
        says("arguments", () -> given.isEmpty() ? "none" : given.subList(given.indexOf("Itself"), given.size()));
        says("line", () -> info.commandLine().map(l -> l.startsWith(info.command().get() + " ") && l.endsWith("Itself one two 2 ")));
        says("user", () -> info.user().get().equals(System.getProperty("user.name")));
        says("began", () -> info.startInstant().get().toEpochMilli() <= System.currentTimeMillis());
        says("ran", () -> info.totalCpuDuration().get().compareTo(Duration.ZERO) >= 0);
        says("all", () -> ProcessHandle.allProcesses().anyMatch(me::equals));
        says("of its number", () -> ProcessHandle.of(ProcessHandle.current().pid()).get().equals(me));
        says("no such number", () -> ProcessHandle.of(99_999_999));
        says("children", () -> me.children().toList() + " " + me.descendants().toList());
        says("alive", () -> me.isAlive() + " " + me.supportsNormalTermination());
        says("destroy", me::destroy);
        says("on exit", me::onExit);
        says("console", System::console);
    }
}
