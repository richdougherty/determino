/**
 * {@link nz.rd.determino.jdi.JdiDriver}: steering real JVMs through JDWP, to force on an unmodified JVM an
 * interleaving or fault timing that a sandbox run found.
 *
 * <p>It uses the JDK's debugger interface, the {@code jdk.jdi} module, so it needs a full JDK (not a JRE or a
 * {@code jlink} image without that module) in the JVM that runs the driver. The JVMs it steers need only JDWP, which
 * every JDK and JRE has.
 */
package nz.rd.determino.jdi;
