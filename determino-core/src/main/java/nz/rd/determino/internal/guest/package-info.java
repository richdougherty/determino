/**
 * Library code that runs inside the sandbox, rewritten like the guest's own (the rewriter treats this package as
 * guest code; see {@code SiteRewriter.isGuest}).
 *
 * <p>Not API: classes here are public only because rewritten guest code, or the API in {@link nz.rd.determino},
 * calls them. They change without notice.
 */
package nz.rd.determino.internal.guest;
