/** What the JDK takes for the domain of a machine. Compiled and run with java.base/sun.net.dns exported. */
public class Domain {
    public static void main(String[] args) {
        System.out.println(sun.net.dns.ResolverConfiguration.open().searchlist());
        if (args.length > 0) {
            System.out.println(sun.net.dns.ResolverConfiguration.open().nameservers());
        }
    }
}
