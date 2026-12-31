import java.util.*;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.templateresolver.StringTemplateResolver;

public class Thymeleafs {
    public record Item(String name, double price) { }
    public static void main(String[] a) {
        TemplateEngine e = new TemplateEngine();
        e.setTemplateResolver(new StringTemplateResolver());
        Context c = new Context(Locale.UK, Map.of("title", "A <list>", "items", List.of(new Item("tea", 2.5), new Item("milk", 1000))));
        System.out.println(e.process("<h1 th:text=\"${title}\">x</h1><ul><li th:each=\"i, s : ${items}\" th:class=\"${s.odd} ? 'odd' : 'even'\" th:text=\"${i.name + ' ' + #numbers.formatDecimal(i.price, 1, 'COMMA', 2, 'POINT')}\">x</li></ul><p th:if=\"${#lists.size(items) > 5}\">many</p>", c));
        try { e.process("<p th:text=\"${title.nothing}\"/>", c); } catch (Exception x) { System.out.println(x.getClass().getSimpleName()); }
    }
}
