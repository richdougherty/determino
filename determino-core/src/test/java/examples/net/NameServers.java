package examples.net;

import java.util.Hashtable;
import javax.naming.Context;
import javax.naming.NamingException;
import javax.naming.directory.InitialDirContext;

/** The machine's DNS servers, as the JDK's DNS provider for JNDI has them, and as Netty's resolver asks for them. */
public final class NameServers {
    private NameServers() {}

    private static InitialDirContext dns() throws NamingException {
        Hashtable<String, String> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.dns.DnsContextFactory");
        env.put(Context.PROVIDER_URL, "dns://");
        return new InitialDirContext(env);
    }

    /** One URL for each server. */
    public static String servers() throws NamingException {
        return (String) dns().getEnvironment().get(Context.PROVIDER_URL);
    }

    public static String mailServers() throws NamingException {
        try {
            return String.valueOf(dns().getAttributes("example.com", new String[] {"MX"}));
        } catch (NamingException e) {
            return e.toString();
        }
    }
}
