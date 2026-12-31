import java.math.BigInteger;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.Date;
import javax.net.ssl.*;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.*;
import org.bouncycastle.cert.jcajce.*;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

/** A certificate for this machine, made here, and what TLS wants of it on both sides. */
class Certificates {
    final PrivateKey key;
    final X509Certificate certificate;
    final SSLContext context;

    Certificates(String kind, int size, String signature) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance(kind);
        g.initialize(size);
        KeyPair pair = g.generateKeyPair();
        key = pair.getPrivate();
        X500Name name = new X500Name("CN=localhost");
        long now = System.currentTimeMillis();
        var b = new JcaX509v3CertificateBuilder(name, BigInteger.valueOf(7), new Date(now - 86_400_000L), new Date(now + 86_400_000L), name, pair.getPublic());
        b.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(new GeneralName[] {new GeneralName(GeneralName.dNSName, "localhost"), new GeneralName(GeneralName.iPAddress, "127.0.0.1")}));
        certificate = new JcaX509CertificateConverter().getCertificate(b.build(new JcaContentSignerBuilder(signature).build(key)));
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setKeyEntry("me", key, "secret".toCharArray(), new X509Certificate[] {certificate});
        KeyManagerFactory k = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        k.init(store, "secret".toCharArray());
        KeyStore trusted = KeyStore.getInstance("PKCS12");
        trusted.load(null, null);
        trusted.setCertificateEntry("me", certificate);
        TrustManagerFactory t = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        t.init(trusted);
        context = SSLContext.getInstance("TLS");
        context.init(k.getKeyManagers(), t.getTrustManagers(), null);
    }
}
