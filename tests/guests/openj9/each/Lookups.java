/** Looks for classes by odd names, by three loaders: which names a loader is asked for shows in the traces. */
public class Lookups {
    public static void main(String[] args) {
        String[] names = {"no.Such", "[Lnone;", "[Lnone", "[none;", "[", "", "[Q", "F;", "[V", "[L;", "[Lno/ne;", "a/b", "a..b", ".a", "a."};
        ClassLoader own = Lookups.class.getClassLoader();
        for (String name : names) {
            for (ClassLoader loader : new ClassLoader[] {own, ClassLoader.getPlatformClassLoader(), null}) {
                try {
                    Class.forName(name, false, loader);
                } catch (Throwable t) {
                    t.printStackTrace(System.out);
                }
            }
        }
    }
}
