import static com.github.tomakehurst.wiremock.client.WireMock.*;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;

/** A server that plays another: by path, by a delay, and what was asked. */
public class WireMocks {
    public static void main(String[] a) {
        WireMockServer s = new WireMockServer(WireMockConfiguration.options().dynamicPort().bindAddress("127.0.0.1"));
        s.start();
        s.stubFor(get(urlEqualTo("/a")).willReturn(ok("first").withHeader("X-A", "1")));
        s.stubFor(get(urlPathMatching("/late/.*")).willReturn(aResponse().withStatus(503).withBody("later").withFixedDelay(50)));
        run(() -> {
            System.out.println(Ask.get(s.port(), "/a"));
            System.out.println(Ask.get(s.port(), "/late/7"));
            System.out.println(Ask.get(s.port(), "/none").startsWith("404"));
        });
        s.verify(1, getRequestedFor(urlEqualTo("/a")));
        try { s.verify(2, getRequestedFor(urlEqualTo("/a"))); } catch (Error e) { System.out.println(e.getClass().getSimpleName()); }
        System.out.println(s.getAllServeEvents().size());
        s.stop();
        System.exit(0);
    }
    interface Step { void run() throws Exception; }
    static void run(Step s) { try { s.run(); } catch (Exception e) { throw new RuntimeException(e); } }
}
