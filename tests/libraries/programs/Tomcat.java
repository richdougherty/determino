import jakarta.servlet.http.*;
import java.nio.file.*;

public class Tomcat {
    public static void main(String[] a) throws Exception {
        java.util.logging.LogManager.getLogManager().reset();
        var t = new org.apache.catalina.startup.Tomcat();
        t.setBaseDir(Files.createTempDirectory("tomcat").toString());
        t.setPort(0);
        var c = t.addContext("", null);
        org.apache.catalina.startup.Tomcat.addServlet(c, "s", new HttpServlet() {
            @Override protected void doGet(HttpServletRequest q, HttpServletResponse r) throws java.io.IOException {
                r.getWriter().print("hello " + q.getRequestURI() + " " + q.getParameter("n"));
            }
        });
        c.addServletMappingDecoded("/*", "s");
        t.getConnector();
        t.start();
        System.out.println(Ask.get(t.getConnector().getLocalPort(), "/x?n=1"));
        System.out.println(Ask.get(t.getConnector().getLocalPort(), "/y?n=2"));
        t.stop();
        t.destroy();
        System.out.println("stopped");
        System.exit(0);
    }
}
