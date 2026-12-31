import jakarta.inject.*;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import java.net.URI;
import java.util.*;
import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.jersey.grizzly2.httpserver.GrizzlyHttpServerFactory;
import org.glassfish.jersey.internal.inject.AbstractBinder;
import org.glassfish.jersey.server.ResourceConfig;

/** JAX-RS on Grizzly, with injection by HK2 and JSON by Jackson. */
public class Jersey {
    @Singleton public static class Count { int n; synchronized int next() { return ++n; } }
    public record Said(String who, int n) { }
    @Path("/greet") public static class Greet {
        @Inject Count count;
        @GET @Path("{who}") @Produces(MediaType.APPLICATION_JSON) public Said get(@PathParam("who") String who) { return new Said(who, count.next()); }
        @GET @Path("bad") public String bad() { throw new WebApplicationException("no", 409); }
    }
    public static void main(String[] a) throws Exception {
        java.util.logging.LogManager.getLogManager().reset();
        ResourceConfig c = new ResourceConfig(Greet.class).register(new AbstractBinder() { @Override protected void configure() { bind(new Count()).to(Count.class); } });
        HttpServer s = GrizzlyHttpServerFactory.createHttpServer(URI.create("http://127.0.0.1:0/"), c);
        int port = s.getListeners().iterator().next().getPort();
        System.out.println(Ask.get(port, "/greet/ann"));
        System.out.println(Ask.get(port, "/greet/bob"));
        System.out.println(Ask.get(port, "/greet/bad").substring(0, 3));
        System.out.println(Ask.get(port, "/x").substring(0, 3));
        s.shutdownNow();
        System.exit(0);
    }
}
