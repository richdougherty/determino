/**
 * An emulated machine with a Java program on it, that a test drives step by step: it stops a thread at a line, holds it there
 * while others go on, looks at any object, and lets each thing happen when it says so. The same calls give the same run.
 *
 * <pre>{@code
 * try (World world = new World()) {
 *     Machine jvm = world.java("classes", "Main").memory("x86").start();
 *     EmulatedThread a = jvm.thread("a");                // all go on until a thread of that name begins
 *     a.until(Point.line("Cache.put", 42));              // alone until it is about to do that line
 *     world.run().hold(a).go();                          // the others go on for as long as they can
 *     System.out.println(a.calls().get(0) + " " + jvm.object("Main.cache").get("size"));
 *     world.run().go();
 *     System.out.println(jvm.console());
 * }
 * }</pre>
 */
package nz.rd.determino.world;
