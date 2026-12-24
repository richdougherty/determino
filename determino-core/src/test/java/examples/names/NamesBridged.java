package examples.names;

import java.util.LinkedList;
import java.util.List;

/** A copied JDK class (LinkedList, with java.util's collections inside) reaching a field of the JDK's own class. */
public class NamesBridged {
    public static void main(String[] args) throws Exception {
        LinkedList<Integer> list = new LinkedList<>(List.of(1, 2));
        System.out.println(list);
        System.out.println(list.getClass().getName() + " " + (Class.forName("java.util.LinkedList") == list.getClass()));
    }
}
