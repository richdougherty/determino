package examples.reuse;

import java.util.ListResourceBundle;
import java.util.ResourceBundle;

/**
 * A resource bundle of the program's, which the JDK's {@code ResourceBundle} (outside the run) caches by its class
 * loader: a reused loader would be handed the bundle an earlier run made, if the cache weren't cleared when the loader
 * is given back.
 */
public class Bundle {
    public static class Messages extends ListResourceBundle {
        public static int made;
        public int asked;

        public Messages() {
            made++;
        }

        @Override
        protected Object[][] getContents() {
            return new Object[][] {{"k", "v"}};
        }
    }

    public static void main(String[] args) {
        System.out.println(line());
    }

    /** The bundle's value, how many bundles were made, and how many times this one was asked. */
    public static String line() {
        Messages m = (Messages) ResourceBundle.getBundle(Messages.class.getName());
        return m.getString("k") + " made=" + Messages.made + " asked=" + (++m.asked);
    }

    /** As a cluster's node, which the harness then {@code call}s. */
    public static void node() {}
}
