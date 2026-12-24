package examples.jdk;

import com.sun.istack.PrefixedList;
import java.util.List;
import javax.inject.PrefixedProvider;

/** A program that uses a library whose packages start with {@code com.sun} and {@code javax}. */
public final class PrefixedLibrary {
    private PrefixedLibrary() {}

    public static String run() {
        List<String> list = new PrefixedList<>();
        list.add("a");
        PrefixedProvider provider = () -> list;
        return provider.get() + " " + (provider.get() == list);
    }
}
