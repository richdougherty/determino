import freemarker.template.*;
import java.io.*;
import java.util.*;

public class Freemarker {
    public static void main(String[] a) throws Exception {
        Configuration c = new Configuration(Configuration.VERSION_2_3_34);
        c.setLocale(Locale.US);
        c.setLogTemplateExceptions(false);
        c.setTemplateExceptionHandler(TemplateExceptionHandler.RETHROW_HANDLER);
        Template t = new Template("t", "<#macro m x>[${x?upper_case}]</#macro><#list l as i><@m x=i/><#sep>, </#list> ${n?string(\"0.00\")} ${d?date?iso_utc}\n", c);
        StringWriter w = new StringWriter();
        t.process(Map.of("l", List.of("a", "é"), "n", 1234.5, "d", new java.sql.Date(0)), w);
        System.out.print(w);
        try { new Template("u", "${gone}", c).process(Map.of(), new StringWriter()); } catch (TemplateException e) { System.out.println(e.getClass().getSimpleName() + " " + e.getBlamedExpressionString()); }
    }
}
