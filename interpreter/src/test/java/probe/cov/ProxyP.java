package probe.cov;

import java.lang.reflect.Proxy;

/** A dynamic proxy: a class made while the program runs. */
public class ProxyP {
    public static Object run() {
        StringBuilder b = new StringBuilder();
        Runnable p = (Runnable) Proxy.newProxyInstance(ProxyP.class.getClassLoader(), new Class<?>[] {Runnable.class}, (proxy, m, a) -> { b.append("proxied:").append(m.getName()); return null; });
        p.run();
        return b.toString();
    }
}
