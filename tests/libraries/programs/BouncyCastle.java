import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.bouncycastle.crypto.generators.*;
import org.bouncycastle.crypto.params.*;
import org.bouncycastle.crypto.signers.*;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

public class BouncyCastle {
    static String hex(byte[] b) { return HexFormat.of().formatHex(b); }
    public static void main(String[] a) throws Exception {
        Security.addProvider(new BouncyCastleProvider());
        for (String d : new String[] {"SHA3-256", "BLAKE2B-256", "RIPEMD160"}) System.out.println(hex(MessageDigest.getInstance(d, "BC").digest("abc".getBytes())));
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding", "BC");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(new byte[16], "AES"), new GCMParameterSpec(128, new byte[12]));
        System.out.println(hex(c.doFinal("text".getBytes())));
        var k = new Ed25519PrivateKeyParameters(new byte[32], 0);
        var s = new Ed25519Signer();
        s.init(true, k); s.update(new byte[] {1}, 0, 1);
        byte[] sig = s.generateSignature();
        s.init(false, k.generatePublicKey()); s.update(new byte[] {1}, 0, 1);
        System.out.println(hex(sig).substring(0, 32) + " " + s.verifySignature(sig));
        System.out.println(hex(SCrypt.generate("p".getBytes(), "s".getBytes(), 16, 1, 1, 16)));
    }
}
