package examples;

import java.util.ArrayList;
import java.util.List;

/** An interface whose static field its initialiser makes: which the JVM would make once per class. */
public class ReuseInterfaceInit {
    interface Registry {
        List<String> NAMES = new ArrayList<>();
    }

    public static void main(String[] args) {
        Registry.NAMES.add("x");
        System.out.println(Registry.NAMES.size());
    }
}
