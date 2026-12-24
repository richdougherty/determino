package nz.rd.determino.internal.jdk;

import java.util.Locale;
import java.util.ResourceBundle;

/**
 * {@code jdk.internal.access.JavaUtilResourceBundleAccess}, as {@code java.util.logging}'s copy inside a run uses it: a
 * bundle for a module, found as the JDK's own code would find it.
 */
public interface ResourceBundleAccess {
    ResourceBundle getBundle(String baseName, Locale locale, Module module);
}
