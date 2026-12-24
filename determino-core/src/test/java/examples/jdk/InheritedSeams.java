package examples.jdk;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.CookieStore;
import java.net.HttpCookie;
import java.net.URI;
import java.util.HashMap;
import java.util.List;

/** Interfaces of the JDK's implemented through a class or an interface of the program's, and called by the JDK. */
public final class InheritedSeams {
    private InheritedSeams() {}

    private static List<HttpCookie> cookies() {
        HttpCookie c = new HttpCookie("a", "b");
        c.setPath("/");
        c.setVersion(0);
        return List.of(c);
    }

    /** What the JDK's {@code CookieManager} finds in {@code store}. */
    private static String sent(CookieStore store) throws Exception {
        return "" + new CookieManager(store, CookiePolicy.ACCEPT_ALL).get(URI.create("http://h.x/"), new HashMap<>());
    }

    abstract static class Base implements CookieStore {
        @Override
        public void add(URI uri, HttpCookie cookie) {}

        @Override
        public List<URI> getURIs() {
            return List.of();
        }

        @Override
        public boolean remove(URI uri, HttpCookie cookie) {
            return false;
        }

        @Override
        public boolean removeAll() {
            return false;
        }
    }

    static final class ThroughAClass extends Base {
        @Override
        public List<HttpCookie> get(URI uri) {
            return cookies();
        }

        @Override
        public List<HttpCookie> getCookies() {
            return cookies();
        }
    }

    interface WithDefaults extends CookieStore {
        @Override
        default List<HttpCookie> get(URI uri) {
            return cookies();
        }

        @Override
        default List<HttpCookie> getCookies() {
            return cookies();
        }
    }

    static final class ByDefaults extends Base implements WithDefaults {}

    /** Has the methods, and doesn't say they are the interface's. */
    static class Has {
        public void add(URI uri, HttpCookie cookie) {}

        public List<HttpCookie> get(URI uri) {
            return cookies();
        }

        public List<HttpCookie> getCookies() {
            return cookies();
        }

        public List<URI> getURIs() {
            return List.of();
        }

        public boolean remove(URI uri, HttpCookie cookie) {
            return false;
        }

        public boolean removeAll() {
            return false;
        }
    }

    static final class Joined extends Has implements CookieStore {}

    public static String all() throws Exception {
        return sent(new ThroughAClass()) + sent(new ByDefaults()) + sent(new Joined());
    }
}
