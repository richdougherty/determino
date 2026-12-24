/**
 * The settings model: an {@code Option} is a typed setting, a {@code Rule} gives one a value for the run or for the
 * classes a scope names, and {@code Rules} holds a scenario's rules in layers and answers what an option is at a
 * class. {@code Domain} parses and prints each kind of value, the same way on every surface.
 *
 * <p>Not API: classes here are public only because the sandbox's packages and the API in {@link nz.rd.determino} use
 * them. They change without notice.
 */
package nz.rd.determino.internal.settings;
