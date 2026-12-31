import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.*;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.util.Callback;

public class Jetty {
    public static void main(String[] a) throws Exception {
        Server s = new Server(0);
        s.setHandler(new Handler.Abstract() {
            @Override public boolean handle(Request q, Response r, Callback c) {
                if (q.getHttpURI().getPath().equals("/no")) return false;
                Content.Sink.write(r, true, "hello " + q.getHttpURI().getPath(), c);
                return true;
            }
        });
        s.start();
        int port = ((ServerConnector) s.getConnectors()[0]).getLocalPort();
        System.out.println(Ask.get(port, "/x"));
        System.out.println(Ask.get(port, "/no").startsWith("404"));
        s.stop();
        System.out.println(s.getState());
        System.exit(0);
    }
}
