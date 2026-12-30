import java.math.BigInteger;
import java.security.*;
import java.security.spec.*;
import java.util.HexFormat;
import javax.crypto.KeyAgreement;

/** Key agreements and signatures on each curve of the JDK's, from fixed keys, so that they always give the same. */
public class Curves {
    public static void main(String[] curves) throws Exception {
        for (String curve : curves) {
            System.out.println(curve + " " + HexFormat.of().formatHex(switch (curve.substring(0, 1)) {
                case "s" -> onPrime(curve);
                case "X" -> montgomery(curve);
                default -> edwards(curve);
            }));
        }
    }

    static byte[] scalar(int length) {
        byte[] b = new byte[length];
        for (int i = 0; i < length; i++) {
            b[i] = (byte) (i * 37 + 11);
        }
        return b;
    }

    static byte[] onPrime(String curve) throws Exception {
        AlgorithmParameters p = AlgorithmParameters.getInstance("EC");
        p.init(new ECGenParameterSpec(curve));
        ECParameterSpec spec = p.getParameterSpec(ECParameterSpec.class);
        KeyFactory f = KeyFactory.getInstance("EC");
        KeyAgreement a = KeyAgreement.getInstance("ECDH");
        a.init(f.generatePrivate(new ECPrivateKeySpec(new BigInteger(1, scalar(30)), spec)));
        a.doPhase(f.generatePublic(new ECPublicKeySpec(spec.getGenerator(), spec)), true);
        return a.generateSecret();
    }

    static byte[] montgomery(String curve) throws Exception {
        NamedParameterSpec spec = new NamedParameterSpec(curve);
        KeyFactory f = KeyFactory.getInstance("XDH");
        KeyAgreement a = KeyAgreement.getInstance("XDH");
        a.init(f.generatePrivate(new XECPrivateKeySpec(spec, scalar(curve.equals("X448") ? 56 : 32))));
        a.doPhase(f.generatePublic(new XECPublicKeySpec(spec, BigInteger.valueOf(9))), true);
        return a.generateSecret();
    }

    static byte[] edwards(String curve) throws Exception {
        PrivateKey k = KeyFactory.getInstance("EdDSA").generatePrivate(
                new EdECPrivateKeySpec(new NamedParameterSpec(curve), scalar(curve.equals("Ed448") ? 57 : 32)));
        Signature s = Signature.getInstance("EdDSA");
        s.initSign(k);
        s.update(scalar(100));
        return s.sign();
    }
}
