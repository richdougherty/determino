package nz.rd.determino;

import java.io.Serializable;

/**
 * What is run: a lambda or a reference to a static method. It is not called here; its bytecode is run in a world of its
 * own, so what it does to static fields stays there. Of what is around it a lambda can use numbers, characters, booleans
 * and Strings: they are copied in. What it returns, as text, is the run's outcome: a String, a number, a boolean, null.
 */
@FunctionalInterface
public interface Program extends Serializable {
    Object run() throws Throwable;
}
