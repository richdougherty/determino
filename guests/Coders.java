import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPrivateKeySpec;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Texts as bytes and chars, Base64 and large numbers; with "ciphers" these; and with "curve" a key agreement on P-256. */
public class Coders {
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            texts();
            base64();
            numbers();
        } else if (args[0].equals("ciphers")) {
            ciphers();
        } else {
            curve();
        }
    }

    static byte[] some(int length) {
        byte[] all = new byte[length];
        for (int i = 0; i < length; i++) {
            all[i] = (byte) (i * 73 + 41);
        }
        return all;
    }

    static void texts() {
        for (int length : new int[] {0, 1, 7, 8, 33}) {
            char[] chars = new char[length + 2];
            for (int i = 0; i < chars.length; i++) {
                chars[i] = (char) ('!' + i * 5 % 90);
            }
            String ascii = new String(chars, 1, length);
            System.out.println(ascii + " " + Arrays.hashCode(ascii.toCharArray()) + sums(ascii));
            for (char c : new char[] {'\u007f', '\u0080', '\u00ff', '\u0100', '\ud800', '\uffff'}) {
                chars[1 + length / 2] = c;
                String s = new String(chars, 1, length);
                // Two bytes for each char, and back to one where that is enough.
                String wide = s + "\u20ac" + ascii;
                System.out.println((int) c + ":" + sums(s) + sums(wide) + " " + wide.substring(0, length).equals(s) + " "
                        + wide.substring(length + 1).equals(ascii) + " " + Arrays.hashCode(wide.toCharArray()) + " "
                        + new StringBuilder(ascii).append(wide).reverse().toString().hashCode());
            }
        }
        char[] part = "0123456789".toCharArray();
        "ab\u20accd".getChars(1, 4, part, 5);
        System.out.println((int) part[6] + " " + part[5] + part[7] + part[8] + part[4]);
        try {
            "ab\u20accd".getChars(3, 9, part, 0);
        } catch (IndexOutOfBoundsException e) {
            System.out.println(e.getMessage());
        }
    }

    static String sums(String s) {
        StringBuilder all = new StringBuilder();
        for (var set : new java.nio.charset.Charset[] {StandardCharsets.ISO_8859_1, StandardCharsets.US_ASCII, StandardCharsets.UTF_8, StandardCharsets.UTF_16LE}) {
            all.append(' ').append(Arrays.hashCode(s.getBytes(set)));
            var encoded = set.encode(s);
            all.append(encoded.remaining() == s.getBytes(set).length ? "" : "?");
        }
        return all.toString();
    }

    static void base64() {
        for (int length : new int[] {0, 1, 2, 3, 47, 48, 100}) {
            byte[] from = some(length);
            for (Base64.Encoder e : new Base64.Encoder[] {Base64.getEncoder(), Base64.getUrlEncoder().withoutPadding(), Base64.getMimeEncoder()}) {
                System.out.println(e.encodeToString(from).replace("\r\n", "|"));
            }
            byte[] text = Base64.getEncoder().encode(from), mime = Base64.getMimeEncoder().encode(from);
            System.out.println(Arrays.equals(Base64.getDecoder().decode(text), from) + " " + Arrays.equals(Base64.getMimeDecoder().decode(mime), from));
            for (int i : new int[] {0, 5, length}) {
                if (i < text.length) {
                    text[i] = '*';
                    try {
                        Base64.getDecoder().decode(text);
                    } catch (IllegalArgumentException e) {
                        System.out.println(e.getMessage());
                    }
                }
            }
        }
        System.out.println(Arrays.toString(Base64.getUrlDecoder().decode("-_-_AZaz09__")));
    }

    static void numbers() {
        BigInteger[] all = new BigInteger[7];
        for (int i = 0; i < all.length; i++) {
            all[i] = new BigInteger(i % 3 - 1 == 0 ? 1 : -1, some(new int[] {1, 4, 9, 40, 95, 160, 330}[i]));
        }
        for (BigInteger a : all) {
            StringBuilder s = new StringBuilder();
            for (BigInteger b : all) {
                s.append(a.multiply(b).hashCode()).append(' ').append(a.divide(b).hashCode()).append(' ');
            }
            for (int n : new int[] {1, 31, 32, 33, 100}) {
                s.append(a.shiftLeft(n).hashCode()).append(' ').append(a.shiftRight(n).hashCode()).append(' ');
            }
            System.out.println(s.append(a.pow(2).hashCode()).append(' ').append(a.pow(5).hashCode()));
        }
        BigInteger odd = all[4].abs().setBit(0), even = odd.clearBit(0);
        System.out.println(all[3].abs().modPow(all[2].abs(), odd));
        System.out.println(all[3].abs().modPow(all[1].abs(), even));
        System.out.println(all[3].abs().modInverse(BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))));
    }

    static void ciphers() throws Exception {
        for (int length : new int[] {16, 24, 32}) {
            for (String mode : new String[] {"ECB/PKCS5Padding", "CBC/PKCS5Padding", "CTR/NoPadding", "GCM/NoPadding"}) {
                AlgorithmParameterSpec with = switch (mode.charAt(0)) {
                    case 'E' -> null;
                    case 'G' -> new GCMParameterSpec(128, some(12));
                    default -> new IvParameterSpec(some(16));
                };
                there("AES/" + mode, "AES", length, with);
            }
        }
        there("ChaCha20-Poly1305", "ChaCha20", 32, new IvParameterSpec(some(12)));
    }

    /** And back. */
    static void there(String name, String algorithm, int key, AlgorithmParameterSpec with) throws Exception {
        for (int length : new int[] {0, 16, 100}) {
            byte[][] made = new byte[2][];
            byte[] text = some(length);
            for (int mode : new int[] {Cipher.ENCRYPT_MODE, Cipher.DECRYPT_MODE}) {
                Cipher c = Cipher.getInstance(name);
                c.init(mode, new SecretKeySpec(some(key), algorithm), with);
                if (with instanceof GCMParameterSpec || algorithm.equals("ChaCha20")) {
                    c.updateAAD(some(21));
                }
                var out = new ByteArrayOutputStream();
                byte[] first = c.update(text, 0, text.length / 3);
                if (first != null) {
                    out.write(first);
                }
                out.write(c.doFinal(text, text.length / 3, text.length - text.length / 3));
                made[mode - 1] = text = out.toByteArray();
            }
            System.out.println(name + " " + key + " " + HexFormat.of().formatHex(made[0]) + " " + Arrays.equals(made[1], some(length)));
        }
    }

    static void curve() throws Exception {
        AlgorithmParameters p = AlgorithmParameters.getInstance("EC");
        p.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec curve = p.getParameterSpec(ECParameterSpec.class);
        KeyFactory keys = KeyFactory.getInstance("EC");
        KeyAgreement agree = KeyAgreement.getInstance("ECDH");
        agree.init(keys.generatePrivate(new ECPrivateKeySpec(new BigInteger(1, some(31)), curve)));
        agree.doPhase(keys.generatePublic(new ECPublicKeySpec(curve.getGenerator(), curve)), true);
        System.out.println(HexFormat.of().formatHex(agree.generateSecret()));
    }
}
