package examples.names;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.concurrent.ConcurrentHashMap;

/** The names of a copied JDK class's nested classes and arrays, and the classes a program gets for those names. */
public class NamesNestedClasses {
    public static void main(String[] args) throws Exception {
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
        Class<?> view = map.keySet().getClass();
        System.out.println(view.getName() + " " + view.getSimpleName() + " " + view.getCanonicalName());
        System.out.println(view.getEnclosingClass().getName() + " " + view.getPackageName());
        System.out.println(view.getPackage().getName());
        Class<?> array = new ConcurrentHashMap<?, ?>[0].getClass();
        System.out.println(array.getSimpleName() + " " + array.getTypeName() + " " + array.getCanonicalName());
        System.out.println(array.getName());
        System.out.println(array == Class.forName(array.getName()));
        ClassLoader loader = NamesNestedClasses.class.getClassLoader();
        System.out.println(Class.forName("java.util.concurrent.ConcurrentHashMap$KeySetView", false, loader) == view);
        System.out.println(Class.forName("[Ljava.util.concurrent.ConcurrentHashMap;", false, loader) == array);
        System.out.println(loader.loadClass("java.util.concurrent.ConcurrentHashMap") == map.getClass());
        System.out.println(Class.forName("java.util.HashMap") == java.util.HashMap.class);
        try {
            map.put("k", null);
        } catch (NullPointerException e) {
            StringWriter out = new StringWriter();
            e.printStackTrace(new PrintWriter(out));
            String top = out.toString().lines().skip(1).findFirst().orElse("").trim();
            System.out.println(top.substring(0, top.indexOf('('))); // Not the line: the JDK's own differ.
        }
        try {
            Object o = map;
            System.out.println((String) o);
        } catch (ClassCastException e) {
            System.out.println(e.getMessage().startsWith("class determino.surrogate.java.util.concurrent.ConcurrentHashMap"));
        }
    }
}
