import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.*;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.gen.*;
import com.nimbusds.jwt.*;
import java.util.*;

/** Signed and sealed tokens: elliptic curves and a shared secret. */
public class Nimbus {
    public static void main(String[] a) throws Exception {
        ECKey k = new ECKeyGenerator(Curve.P_256).keyID("1").generate();
        JWTClaimsSet c = new JWTClaimsSet.Builder().subject("ann").claim("n", 5).expirationTime(new Date(4_000_000_000_000L)).build();
        SignedJWT s = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID("1").build(), c);
        s.sign(new ECDSASigner(k));
        SignedJWT t = SignedJWT.parse(s.serialize());
        System.out.println(t.verify(new ECDSAVerifier(k.toPublicJWK())) + " " + t.getJWTClaimsSet().getSubject() + " " + t.verify(new ECDSAVerifier(new ECKeyGenerator(Curve.P_256).generate().toPublicJWK())));
        ECKey r = new ECKeyGenerator(Curve.P_256).generate();
        EncryptedJWT e = new EncryptedJWT(new JWEHeader(JWEAlgorithm.ECDH_ES_A128KW, EncryptionMethod.A256GCM), c);
        e.encrypt(new ECDHEncrypter(r.toPublicJWK()));
        EncryptedJWT f = EncryptedJWT.parse(e.serialize()); f.decrypt(new ECDHDecrypter(r));
        System.out.println(f.getJWTClaimsSet());
        JWSObject h = new JWSObject(new JWSHeader(JWSAlgorithm.HS256), new Payload("x")); h.sign(new MACSigner(new byte[32]));
        System.out.println(h.serialize());
    }
}
