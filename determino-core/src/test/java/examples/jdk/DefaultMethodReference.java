package examples.jdk;

import java.util.function.Supplier;

/**
 * A bound method reference to a JDK interface's default method, on one of the program's classes ({@code c::isEmpty},
 * {@code c} a CharSequence class) and on an interface-typed receiver. The rewriter's stub for the reference calls the
 * receiver's type: a class is called with INVOKEVIRTUAL, an interface with INVOKEINTERFACE.
 */
public class DefaultMethodReference {
    static final class Cs implements CharSequence {
        public int length() { return 2; }
        public char charAt(int i) { return 'a'; }
        public CharSequence subSequence(int a, int b) { return this; }
        @Override public String toString() { return "aa"; }
    }

    public static void main(String[] args) {
        Cs c = new Cs();
        Supplier<Boolean> onClass = c::isEmpty;
        CharSequence s = c;
        Supplier<Boolean> onInterface = s::isEmpty;
        Supplier<Boolean> onString = ""::isEmpty;
        System.out.println("empty=" + onClass.get() + "|" + onInterface.get() + "|" + onString.get());
    }
}
