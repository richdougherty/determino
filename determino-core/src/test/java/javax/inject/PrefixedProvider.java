package javax.inject;

import java.util.List;

/** As {@code javax.inject.Provider}: a library's interface, not the JDK's. */
public interface PrefixedProvider {
    List<String> get();
}
