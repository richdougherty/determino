/**
 * Settings per scope: a {@code Scope} names a package, class, method or loop, and a {@code ScopeTable} gives each
 * {@code ScopeKey} a value per scope, in layers. {@code JdkScopes} is what the sandbox knows about the JDK, as such a
 * table.
 *
 * <p>Not API: classes here are public only because the sandbox's packages and the API in {@link nz.rd.determino} use
 * them. They change without notice.
 */
package nz.rd.determino.internal.scope;
