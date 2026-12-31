import java.util.Map;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.web.bind.annotation.*;

/** A Spring Boot application with Tomcat in it: started by its own class, asked, and closed. */
@SpringBootConfiguration
@EnableAutoConfiguration
@RestController
public class SpringBootWeb {
    @GetMapping("/hello/{who}") Map<String, Object> hello(@PathVariable("who") String who, @RequestParam(name = "n", defaultValue = "3") int n) { return new java.util.TreeMap<>(Map.of("who", who, "n", n)); }

    public static void main(String[] a) throws Exception {
        SpringApplication s = new SpringApplication(SpringBootWeb.class);
        s.setBannerMode(Banner.Mode.OFF);
        s.setDefaultProperties(Map.of("server.port", "0", "server.address", "127.0.0.1", "logging.level.root", "OFF"));
        ConfigurableApplicationContext c = s.run(a);
        int port = ((ServletWebServerApplicationContext) c).getWebServer().getPort();
        System.out.println(Ask.get(port, "/hello/ann?n=5"));
        System.out.println(Ask.get(port, "/hello/bob"));
        System.out.println(Ask.get(port, "/hello/bob?n=x").substring(0, 3));
        System.out.println(c.getBeanDefinitionCount() > 100);
        c.close();
        System.out.println(c.isActive());
        System.exit(0);
    }
}
