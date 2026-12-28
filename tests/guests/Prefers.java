import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.prefs.Preferences;

/** A user's preferences are kept, read by another JVM, and removed. */
public class Prefers {
    public static void main(String[] args) throws Exception {
        Logger.getLogger("java.util.prefs").setLevel(Level.OFF);
        Preferences p = Preferences.userRoot().node("shop/kitchen");
        System.out.println(p.getInt("plates", -1));
        if (args.length > 0) {
            p.removeNode();
            Preferences.userRoot().flush();
            System.out.println(Preferences.userRoot().nodeExists("shop/kitchen"));
            return;
        }
        p.putInt("plates", 12);
        p.putBoolean("open", true);
        p.flush();
        System.out.println(String.join(",", p.keys()) + " of " + p.absolutePath());
    }
}
