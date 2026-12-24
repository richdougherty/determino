package examples.security;

/** {@link Tls#context} for examples in other packages. */
public final class TlsAccess {
    private TlsAccess() {}

    public static javax.net.ssl.SSLContext context(byte[] p12) throws Exception {
        return Tls.context(p12);
    }
}
