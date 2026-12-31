import com.thoughtworks.xstream.XStream;
import java.util.*;

public class XStreams {
    public static class Book { String title; int year; List<String> by = new ArrayList<>(); Book(String t, int y, String... b) { title = t; year = y; by.addAll(List.of(b)); } }
    public static void main(String[] a) {
        XStream x = new XStream();
        x.allowTypes(new Class[] {Book.class});
        x.alias("book", Book.class);
        x.useAttributeFor(Book.class, "year");
        String s = x.toXML(new Book("On <Java>", 1999, "ann", "bob"));
        System.out.println(s);
        Book b = (Book) x.fromXML(s);
        System.out.println(b.title + b.year + b.by);
    }
}
