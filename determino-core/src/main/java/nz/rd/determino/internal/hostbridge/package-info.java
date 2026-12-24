/**
 * Loaded by the bootstrap class loader, so that {@code java.base} can call it: what the host agent's rewritten JDK
 * code asks of the sandbox. Its own package, since it is in the boot loader and the rest is not.
 *
 * <p>Not API: classes here are public only because rewritten guest code, or the API in {@link nz.rd.determino},
 * calls them. They change without notice.
 */
package nz.rd.determino.internal.hostbridge;
