/**
 * The sandbox's versions of JDK behaviour that rewritten guest code calls instead of the JDK's (immutable collections,
 * collectors, reflection order, {@code SecureRandom}, links to members a surrogate class can't reach), what the run has
 * of each JDK class ({@code JdkClasses}, with what its table gives of each class's {@code Treatment}), and the JDK's
 * monitors a call takes ({@code JdkMonitors}).
 *
 * <p>Not API: classes here are public only because rewritten guest code, or the API in {@link nz.rd.determino},
 * calls them. They change without notice.
 */
package nz.rd.determino.internal.jdk;
