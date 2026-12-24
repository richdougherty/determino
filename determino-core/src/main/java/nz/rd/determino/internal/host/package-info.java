/**
 * The host JVM: the agent that rewrites the JDK's own callers of its natives and clocks ({@code HostAgent}), the
 * checks it puts in front of real I/O ({@code RealIoGuard}), the reviewed list of the JDK's native methods
 * ({@code JdkNatives}) and the JDK versions determino supports ({@code JdkSupport}).
 *
 * <p>Not API: classes here are public only because rewritten guest code, or the API in {@link nz.rd.determino},
 * calls them. They change without notice.
 */
package nz.rd.determino.internal.host;
