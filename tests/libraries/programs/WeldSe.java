import jakarta.enterprise.context.*;
import jakarta.enterprise.event.*;
import jakarta.inject.*;
import jakarta.interceptor.*;
import java.lang.annotation.*;
import org.jboss.weld.environment.se.*;

/** CDI: injection, a proxy for a scope, an event, an interceptor. */
public class WeldSe {
    @InterceptorBinding @Retention(RetentionPolicy.RUNTIME) public @interface Loud { }
    @Loud @Interceptor @jakarta.annotation.Priority(1) public static class Louder { @AroundInvoke public Object f(InvocationContext c) throws Exception { return ("" + c.proceed()).toUpperCase(); } }
    @ApplicationScoped public static class Greeter { int n; @Loud public String greet(String s) { return "hello " + s + ++n; } }
    @Dependent public static class User { @Inject Greeter g; @Inject Event<String> e; public String run() { e.fire("fired"); return g.greet("ann") + (g.getClass() == Greeter.class); } }
    @ApplicationScoped public static class Hears { public void on(@Observes String s) { System.out.println("heard " + s); } }
    public static void main(String[] a) {
        java.util.logging.LogManager.getLogManager().reset();
        try (WeldContainer c = new Weld().disableDiscovery().beanClasses(Greeter.class, User.class, Hears.class, Louder.class).enableInterceptors(Louder.class).initialize()) {
            System.out.println(c.select(User.class).get().run());
            System.out.println(c.select(User.class).get().run());
            System.out.println(c.select(Runnable.class).isUnsatisfied());
        }
    }
}
