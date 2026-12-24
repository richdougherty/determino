package examples.arrays;

import java.util.Arrays;
import java.util.List;

/**
 * One thread writes array elements, then hands the array to the JDK's own code: a copy, a list over it, a string from
 * its bytes, a clone, a reflective lookup by parameter types (the varargs array {@code getMethod} gets, which the
 * sandbox's own reflection reads). Each must see the thread's own writes, under every model (under TSO they may still
 * be in the thread's store buffer). Prints "ab ab ab hi ab substring".
 */
public class OwnStoresToJdk {
    public static void main(String[] args) throws NoSuchMethodException {
        Object[] a = new Object[4];
        a[0] = "a";
        a[1] = "b";
        Object[] copy = Arrays.copyOf(a, 8);
        List<Object> list = Arrays.asList(a);
        String[] s = new String[2];
        s[0] = "a";
        s[1] = "b";
        List<String> of = List.of(s);
        byte[] bytes = new byte[2];
        bytes[0] = 'h';
        bytes[1] = 'i';
        Object[] cloned = a.clone();
        System.out.println("" + copy[0] + copy[1] + " " + list.get(0) + list.get(1) + " " + of.get(0) + of.get(1) + " "
                + new String(bytes, java.nio.charset.StandardCharsets.US_ASCII) + " " + cloned[0] + cloned[1] + " "
                + String.class.getMethod("substring", int.class, int.class).getName());
    }
}
