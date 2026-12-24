/**
 * The sandbox: the rewriter ({@code SiteRewriter}), a run's threads, memory and models ({@code Machine}, {@code Jmm},
 * {@code Arm}), its network ({@code Net}), disks ({@code Disks}) and collector ({@code Collector}), and the hooks
 * rewritten guest code calls ({@code Rt} and the hook classes it lists, {@code FilesRt}, {@code SocketsRt},
 * {@code SystemRt}, {@code GuestRt}).
 *
 * <p>Not API: classes here are public only because rewritten guest code, or the API in {@link nz.rd.determino},
 * calls them. They change without notice.
 */
package nz.rd.determino.internal.sandbox;
