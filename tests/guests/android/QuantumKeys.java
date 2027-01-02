import java.lang.reflect.*;
import java.util.*;

/** The newer functions of the library behind Conscrypt, ML-DSA, ML-KEM, SLH-DSA, X-Wing and HPKE, and DSA's keys. */
public class QuantumKeys {
    static final String P = "com.android.org.conscrypt.";
    static final Map<String, Method> ALL = new HashMap<>();
    static final List<Object> KEPT = new ArrayList<>();

    interface Act {
        Object does() throws Throwable;
    }

    static String show(Object o) {
        if (o instanceof byte[]) {
            byte[] b = (byte[]) o;
            if (b.length > 48) return b.length + " bytes " + Arrays.hashCode(b);
            StringBuilder s = new StringBuilder();
            for (byte x : b) s.append(String.format("%02x", x));
            return s.toString();
        }
        return String.valueOf(o);
    }

    static void says(String what, Act act) {
        String said;
        try {
            said = show(act.does());
        } catch (Throwable t) {
            said = t.toString();
        }
        System.out.println(what + ": " + said);
    }

    /** A native method by its name. */
    static Object c(String name, Object... a) throws Throwable {
        try {
            return ALL.get(name + a.length).invoke(null, a);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    static Object ref(String kind, Object address) throws Throwable {
        Constructor<?> c = Class.forName(P + "NativeRef$" + kind).getDeclaredConstructor(long.class);
        c.setAccessible(true);
        Object o = c.newInstance(address);
        KEPT.add(o);
        return o;
    }

    static Object key(Object address) throws Throwable {
        return ref("EVP_PKEY", address);
    }

    static Object sums() throws Throwable {
        return ref("EVP_MD_CTX", c("EVP_MD_CTX_create"));
    }

    static byte[] bytes(String hex) {
        byte[] b = new byte[hex.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    static byte[] seed(int n) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[i] = (byte) i;
        return b;
    }

    static byte[] bent(byte[] all, int at) {
        byte[] b = all.clone();
        b[at] ^= 1;
        return b;
    }

    static final byte[] TEXT = "a text".getBytes(), OF = "of it".getBytes();

    static byte[] sign(Object key, byte[] of) throws Throwable {
        Object m = sums();
        Object context = c("EVP_DigestSignInit", m, 0L, key);
        if (of != null) c("EVP_PKEY_CTX_set1_signature_context_string", context, of);
        return (byte[]) c("EVP_DigestSign", m, TEXT, 0, TEXT.length);
    }

    static Object verify(Object key, byte[] of, byte[] signature) throws Throwable {
        Object m = sums();
        Object context = c("EVP_DigestVerifyInit", m, 0L, key);
        if (of != null) c("EVP_PKEY_CTX_set1_signature_context_string", context, of);
        return c("EVP_DigestVerify", m, signature, 0, signature.length, TEXT, 0, TEXT.length);
    }

    static void about(String n, Object k) {
        for (String name : new String[] {
                "EVP_PKEY_type", "EVP_marshal_public_key", "EVP_marshal_private_key", "EVP_PKEY_get_raw_public_key",
                "EVP_PKEY_get_raw_private_key", "EVP_PKEY_get_private_seed", "EVP_PKEY_print_public",
                "EVP_PKEY_print_params", "EVP_PKEY_encrypt_init"}) {
            says(n + " " + name, () -> name.endsWith("init") ? 0 != (Long) c(name, k) : c(name, k));
        }
        says(n + " signs", () -> sign(k, null).length);
        says(n + " digests", () -> 0 != (Long) c("EVP_DigestSignInit", sums(), c("EVP_get_digestbyname", "sha256"), k));
    }

    static void signsModules(int type) throws Throwable {
        Object k = key(c("EVP_PKEY_from_private_seed", type, seed(32)));
        about("" + type, k);
        byte[] open = (byte[]) c("EVP_PKEY_get_raw_public_key", k), hidden = (byte[]) c("EVP_marshal_private_key", k);
        Object told = key(c("EVP_PKEY_from_raw_public_key", type, open));
        about("told " + type, told);
        says("same", () -> c("EVP_PKEY_cmp", k, told));
        says("again", () -> c("EVP_PKEY_cmp", k, key(c("EVP_parse_private_key", hidden))));
        byte[] signature = sign(k, OF);
        says("right", () -> verify(told, OF, signature));
        says("for another", () -> verify(told, null, signature));
        says("bent", () -> verify(told, OF, bent(signature, 1000)));
        says("short", () -> verify(told, OF, seed(9)));
        says("long", () -> sign(k, new byte[256]));
        says("null", () -> c("EVP_PKEY_CTX_set1_signature_context_string", c("EVP_DigestSignInit", sums(), 0L, k), null));
        for (int i : new int[] {1, 3, 17, 18, 21, 22, 23}) {
            says("bent at " + i, () -> c("EVP_marshal_private_key", key(c("EVP_parse_private_key", bent(hidden, i)))));
        }
    }

    static void certificate(byte[] all) throws Throwable {
        Object x = c("d2i_X509", all);
        Object k = key(c("X509_get_pubkey", x, null));
        says("certificate", () -> c("get_X509_pubkey_oid", x, null) + " " + c("EVP_PKEY_type", k));
        says("itself", () -> c("X509_verify", x, null, k));
        says("another", () -> c("X509_verify", x, null, key(c("EVP_PKEY_from_private_seed", 967, seed(32)))));
    }

    static void hpke(int kem, int hidden, int chance, String from) throws Throwable {
        byte[] secret = seed(hidden), about = "about".getBytes(), beside = "beside".getBytes();
        byte[] open = (byte[]) (from == null
                ? c("EVP_PKEY_get_raw_public_key", key(c("EVP_PKEY_from_raw_private_key", 948, secret)))
                : c(from + "_public_key_from_seed", secret));
        String begins = "EVP_HPKE_CTX_setup_base_mode_", sends = begins + "sender_with_seed_for_testing";
        for (int sealed = 1; sealed <= 3; sealed++) {
            Object[] one = (Object[]) c(sends, kem, 1, sealed, open, about, seed(chance));
            Object two = c(begins + "recipient", kem, 1, sealed, secret, one[1], about);
            KEPT.addAll(Arrays.asList(one[0], two));
            System.out.println(kem + " " + sealed + " " + one.length + " " + two.getClass() + " " + show(one[1]));
            for (int i = 0; i < 2; i++) {
                byte[] made = (byte[]) c("EVP_HPKE_CTX_seal", one[0], TEXT, beside);
                says("seals", () -> made);
                says("other", () -> c("EVP_HPKE_CTX_open", two, made, null));
                says("opens", () -> new String((byte[]) c("EVP_HPKE_CTX_open", two, made, beside)));
            }
            says("short", () -> c("EVP_HPKE_CTX_open", two, new byte[3], null));
            says("exports", () -> c("EVP_HPKE_CTX_export", one[0], about, 40));
            says("the same", () -> c("EVP_HPKE_CTX_export", two, about, 40));
            says("too much", () -> c("EVP_HPKE_CTX_export", two, about, 8161));
            says("other way", () -> c("EVP_HPKE_CTX_open", one[0], new byte[30], null));
            says("other way", () -> c("EVP_HPKE_CTX_seal", two, TEXT, null));
            says("null", () -> c("EVP_HPKE_CTX_seal", one[0], null, null));
            says("null", () -> c("EVP_HPKE_CTX_open", two, null, null));
            Object[] drawn = (Object[]) c(begins + "sender", kem, 1, sealed, open, null);
            Object end = c(begins + "recipient", kem, 1, sealed, secret, drawn[1], null);
            KEPT.addAll(Arrays.asList(drawn[0], end));
            byte[] made = (byte[]) c("EVP_HPKE_CTX_seal", drawn[0], TEXT, null);
            says("drawn", () -> new String((byte[]) c("EVP_HPKE_CTX_open", end, made, null)));
        }
        says("no seed", () -> c(sends, kem, 1, 1, open, null, null));
        says("short seed", () -> c(sends, kem, 1, 1, open, null, seed(3)));
        says("short key", () -> c(sends, kem, 1, 1, seed(3), null, seed(chance)));
        says("zeros", () -> ((Object[]) c(sends, kem, 1, 1, new byte[open.length], null, seed(chance)))[1]);
        says("short secret", () -> c(begins + "recipient", kem, 1, 1, seed(3), seed(3), null));
        says("short sent", () -> c(begins + "recipient", kem, 1, 1, secret, seed(3), null));
    }

    static void stateless() throws Throwable {
        byte[] open = new byte[32], hidden = new byte[64], digest = seed(48);
        String n = "SLHDSA_SHA2_128S_";
        says("short", () -> c(n + "generate_key", new byte[31], hidden));
        says("short", () -> c(n + "generate_key", open, new byte[63]));
        c(n + "generate_key", open, hidden);
        System.out.println(Arrays.equals(open, Arrays.copyOfRange(hidden, 32, 64)));
        byte[] one = (byte[]) c(n + "sign", TEXT, 6, hidden), two = (byte[]) c(n + "prehash_sign", digest, 48, 673, hidden);
        System.out.println(one.length + " " + two.length);
        says("right", () -> c(n + "verify", TEXT, 6, one, open));
        says("bent", () -> c(n + "verify", TEXT, 6, bent(one, 5000), open));
        says("part", () -> c(n + "verify", TEXT, 5, one, open));
        says("other kind", () -> c(n + "verify", digest, 48, two, open));
        says("right", () -> c(n + "prehash_verify", digest, 48, two, 673, open));
        says("other digest", () -> c(n + "prehash_sign", digest, 32, 672, hidden));
        says("other digest", () -> c(n + "prehash_verify", digest, 32, two, 672, open));
        says("past the end", () -> c(n + "sign", TEXT, 7, hidden));
        says("short key", () -> c(n + "sign", TEXT, 7, open));
        says("short key", () -> c(n + "verify", TEXT, 7, null, hidden));
        says("no text", () -> c(n + "verify", null, 7, one, open));
    }

    public static void main(String[] args) throws Throwable {
        for (Method m : Class.forName(P + "NativeCrypto").getDeclaredMethods()) {
            m.setAccessible(true);
            ALL.put(m.getName() + m.getParameterCount(), m);
        }
        for (String n : new String[] {"MLDSA44", "MLDSA65", "MLDSA87", "MLKEM768", "MLKEM1024", "XWING"}) {
            for (int i : new int[] {0, 32, 64}) says(n + " " + i, () -> c(n + "_public_key_from_seed", seed(i)));
            says(n + " null", () -> c(n + "_public_key_from_seed", new Object[] {null}));
        }
        for (int type : new int[] {966, 967}) {
            says("seed " + type, () -> c("EVP_PKEY_from_private_seed", type, seed(31)));
            says("seed " + type, () -> c("EVP_PKEY_from_private_seed", type, null));
        }
        for (int type = 967; type < 970; type++) signsModules(type);
        Object other = key(c("EVP_PKEY_from_raw_private_key", 949, seed(32)));
        says("another's", () -> sign(other, OF));
        says("none", () -> c("EVP_PKEY_CTX_set1_signature_context_string", 0L, OF));
        certificate(bytes(QUANTUM));
        Object open = key(c("EVP_parse_public_key", bytes(OPEN))), hidden = key(c("EVP_parse_private_key", bytes(HIDDEN)));
        about("open", open);
        about("hidden", hidden);
        says("same", () -> c("EVP_PKEY_cmp", open, hidden));
        for (int i : new int[] {1, 9, 20, 30, 160, 180, 200, 440, 443}) {
            says("bent at " + i, () -> c("EVP_marshal_public_key", key(c("EVP_parse_public_key", bent(bytes(OPEN), i)))));
        }
        certificate(bytes(OLD));
        stateless();
        hpke(0x20, 32, 32, null);
        hpke(0x41, 64, 32, "MLKEM768");
        hpke(0x42, 64, 32, "MLKEM1024");
        hpke(0x647a, 32, 64, "XWING");
        for (int[] w : new int[][] {{0x10, 2, 9}, {0x20, 2, 9}, {0x20, 1, 9}, {0x20, 1, 1}}) {
            says(Arrays.toString(w), () -> c("EVP_HPKE_CTX_setup_base_mode_sender", w[0], w[1], w[2], null, null));
        }
        says("none", () -> c("EVP_HPKE_CTX_free", 0L));
    }

    // Made with OpenSSL: a key of DSA's, and certificates that DSA and ML-DSA signed.
    static final String OPEN = "308201b73082012b06072a8648ce3804013082011e02818100d8531ec434ee44ec0c998ca00372b7172d940371f0eab7e65a"
            + "b48abb3298450efc6d01a82982703a615119af7b9f96885d03a18e4416e7419a7d33e764748a753fe185f87a93c0c58d6956"
            + "35aea52a1f42816717581678c0238b5e3ec13b39ab9c559d4767dc5a3d5d3f92885bf931e009f59619c6df1350f0de5385de"
            + "f9f389021500b85496761adde24c372b2f385480563a5a47abeb0281806df47bd916f26639cc76c31ac2d066113201b15dce"
            + "92d1a75dad81fa4a57df1a49875ade34613ff123db59148cc0134ec27ba9ebf7db4a92b5acef723bf92e986d7097e563aef9"
            + "a738ed86bd710525df9584d58655c3435d085bc792a5adeae5dd84270cc3be2f5e6efeb37e44bf95a2b6294de1fc17f8ad78"
            + "242a3ae4ef80c00381850002818100859bff0cab0d2e27d96a8f733c004f97d6186e054bfd02914da5de19690f398a1d208c"
            + "01fcbd70b99fad9eeb01205168ca8f7d1b0953723f9df2a7059e59d0e0fb7d1518c7b3ce8d04c58516e912bc7f627c55b4a6"
            + "52fbfb91a2b5713826d26e28cbf6dd87bc3a7f26ad77715799c031f606bf4bdde9926a87782dc6ca5a04d5";
    static final String HIDDEN = "3082014a0201003082012b06072a8648ce3804013082011e02818100d8531ec434ee44ec0c998ca00372b7172d940371f0ea"
            + "b7e65ab48abb3298450efc6d01a82982703a615119af7b9f96885d03a18e4416e7419a7d33e764748a753fe185f87a93c0c5"
            + "8d695635aea52a1f42816717581678c0238b5e3ec13b39ab9c559d4767dc5a3d5d3f92885bf931e009f59619c6df1350f0de"
            + "5385def9f389021500b85496761adde24c372b2f385480563a5a47abeb0281806df47bd916f26639cc76c31ac2d066113201"
            + "b15dce92d1a75dad81fa4a57df1a49875ade34613ff123db59148cc0134ec27ba9ebf7db4a92b5acef723bf92e986d7097e5"
            + "63aef9a738ed86bd710525df9584d58655c3435d085bc792a5adeae5dd84270cc3be2f5e6efeb37e44bf95a2b6294de1fc17"
            + "f8ad78242a3ae4ef80c0041602144fb3196c0bc580ac04ad6d111d260a49aeb5318b";
    static final String OLD = "3082024f3082020ca003020102020105300b0609608648016503040302300c310a300806035504030c0151301e170d323630"
            + "3130313030303030305a170d3330303130313030303030305a300c310a300806035504030c0151308201b73082012b06072a"
            + "8648ce3804013082011e02818100d8531ec434ee44ec0c998ca00372b7172d940371f0eab7e65ab48abb3298450efc6d01a8"
            + "2982703a615119af7b9f96885d03a18e4416e7419a7d33e764748a753fe185f87a93c0c58d695635aea52a1f428167175816"
            + "78c0238b5e3ec13b39ab9c559d4767dc5a3d5d3f92885bf931e009f59619c6df1350f0de5385def9f389021500b85496761a"
            + "dde24c372b2f385480563a5a47abeb0281806df47bd916f26639cc76c31ac2d066113201b15dce92d1a75dad81fa4a57df1a"
            + "49875ade34613ff123db59148cc0134ec27ba9ebf7db4a92b5acef723bf92e986d7097e563aef9a738ed86bd710525df9584"
            + "d58655c3435d085bc792a5adeae5dd84270cc3be2f5e6efeb37e44bf95a2b6294de1fc17f8ad78242a3ae4ef80c003818500"
            + "02818100859bff0cab0d2e27d96a8f733c004f97d6186e054bfd02914da5de19690f398a1d208c01fcbd70b99fad9eeb0120"
            + "5168ca8f7d1b0953723f9df2a7059e59d0e0fb7d1518c7b3ce8d04c58516e912bc7f627c55b4a652fbfb91a2b5713826d26e"
            + "28cbf6dd87bc3a7f26ad77715799c031f606bf4bdde9926a87782dc6ca5a04d5300b0609608648016503040302033000302d"
            + "0215009f29ff7fb34a7123b54d95278c293712267faa830214692750de1c5425cbce7dbec1ceafaeaed7a327c5";
    static final String QUANTUM = "30820f1130820587a003020102020105300b0609608648016503040311300c310a300806035504030c0151301e170d323630"
            + "3130313030303030305a170d3330303130313030303030305a300c310a300806035504030c015130820532300b0609608648"
            + "0165030403110382052100d7b2b47254aae0db45e7930d4a98d2c97d8f1397d1789dafa17024b316e9bec94fc9946d42f19b"
            + "79a7413bbaa33e7149cb42ed5115693ac041facb988adeb5fe0e1d8631184995b592c397d2294e2e14f90aa414ba3826899a"
            + "c43f4cccacbc26e9a832b95118d5cb433cbef9660b00138e0817f61e762ca274c36ad554eb22aac1162e4ab01acba1e38c4e"
            + "fd8f80b65b333d0f72e55dfe71ce9c1ebb9889e7c56106c0fd73803a2aecfeafded7aa3cb2ceda54d12bd8cd36a78cf97594"
            + "3b47abd25e880ac452e5742ed1e8d1a82afa86e590c758c15ae4d2840d92bca1a5090f40496597fca7d8b9513f1a1bda6e95"
            + "0aaa98de467507d4a4f5a4f0599216582c3572f62eda8905ab3581670c4a02777a33e0ca7295fd8f4ff6d1a0a3a7683d65f5"
            + "f5f7fc60da023e826c5f92144c02f7d1ba1075987553ea9367fcd76d990b7fa99cd45afdb8836d43e459f5187df058479709"
            + "a01ea6835935fa70460990cd3dc1ba401ba94bab1dde41ac67ab3319dcaca06048d4c4eef27ee13a9c17d0538f430f2d642d"
            + "c2415660de78877d8d8abc72523978c042e4285f4319846c44126242976844c10e556ba215b5a719e59d0c6b2a96d3985907"
            + "1fdcc2cde7524a7bedae54e85b318e854e8fe2b2f3edfac9719128270aafd1e5044c3a4fdafd9ff31f90784b8e8e4596144a"
            + "0daf586511d3d9962b9ea95af197b4e5fc60f2b1ed15de3a5bef5f89bdc79d91051d9b2816e74fa54531efdc1cbe74d44885"
            + "7f476bcd58f21c0b653b3b76a4e076a6559a302718555cc63f74859aabab925f023861ca8cd0f7badb2871f67d55326d7451"
            + "135ad45f4a1ba69118fbb2c8a30eec9392ef3f977066c9add5c710cc647b1514d217d958c7017c3e90fd20c04e674b90486e"
            + "9370a31a001d32f473979e4906749e7e477fa0b74508f8a5f2378312b83c25bd388ca0b0fff7478baf42b71667edaac97c46"
            + "b129643e586e5b055a0c211946d4f36e675bed5860fa042a315d9826164d6a9237c35a5fbf495490a5bd4df248b95c4aae77"
            + "84b605673166ac4245b5b4b082a09e9323e62f2078c5b76783446defd736ad3a3702d49b089844900a61833397bc4419b30d"
            + "7a97a0b387c1911474c4d41b53e32a977acb6f0ea75db65bb39e59e701e76957def6f2d44559c31a77122b5204e3b5c219f1"
            + "688b14ed0bc0b801b3e6e82dcd43e9c0e9f41744cd9815bd1bc8820d8bb123f04facd1b1b685dd5a2b1b8dbbf3ed933670f0"
            + "95a180b4f192d08b10b8fabbdfcc2b24518e32eea0a5e0c904ca844780083f3b0cd2d0b8b6af67bc355b9494025dc7b0a78f"
            + "a80e3a2dbfeb51328851d6078198e9493651ae787ec0251f922ba30e9f51df62a6d72784cf3dd205393176dfa324a512bd94"
            + "970a36dd34a514a86791f0eb36f0145b09ab64651b4a0313b299611a2a1c48891627598768a3114060ba4443486df51522a1"
            + "ce88b30985c216f8e6ed178dd567b304a0d4cafba882a28342f17a9aa26ae58db630083d2c358fdf566c3f5d62a428567bc9"
            + "ea8ce95caa0f35474b0bfa8f339a250ab4dfcf2083be8eefbc1055e18fe15370eecb260566d83ff06b211aaec43ca29b54cc"
            + "d00f8815a2465ef0b46515cc7e41f3124f09efff739309ab58b29a1459a00bce5038e938c9678f72eb0e4ee5fdaae66d9f85"
            + "73fc97fc42b4959f4bf8b61d78433e86b0335d6e9191c4d8bf487b3905c108cfd6ac24b0ceb7dcb7cf51f84d0ed687b95eae"
            + "b1c533c06f0d97023d92a70825837b59ba6cb7d4e56b0a87c203862ae8f315ba5925e8edefa679369a2202766151f16a965f"
            + "9f81ece76cc070b55869e4db9784cf05c830b3242c8312300b060960864801650304031103820975001e01427e51da2205f0"
            + "e7e97d91bedd53935d8ec13beffefbda4021c5233468d4347b66d938803fa457d1cb2359cc3b1d2befd45872c37c1f3fe7b0"
            + "a63058255ddbaf68c6a1970d0b0f2190069fcddd12ede498b6879898b511077b70776dd03eca7dc6afbc692d182cfcecd4c2"
            + "b4de643a27a0bdfac6e823aae29b1eac73733da1b5e9e5764e8d0a93c6da5fc09afb4f02211c96e8e4e15581b000dee47b7e"
            + "697fb9b0e0a652e383ecb9da12f32a68128342d881286d4fac0ca64cd1b337d1e9eca6c0e6f44bda5a5fbaaee9370d8c967f"
            + "e8002ce300ec20fab0e2f03844b5e91ffc6c620332c46570f4e1ca04acb6bbcf7ff898750049171a462fd8baeaafe53ff2d7"
            + "e340fa60498ef6a1a77498935303f4ba1ec4a84f74b8cd9f25694d7fd9aec26650b2cee6802a57e286b7e457c87796cdb606"
            + "aa40f8e253dca739b029e0b4e35d854063d34583203336e1023c0f89a97b3e0ffd99e60048bd08cc2adbed0a1ac02e3d760e"
            + "78c34c460057cdaaecd98164fc03cc2a79363efc272f662018192fd2e40b50b084e782eb57a9aebde885a157fc66b35f0820"
            + "9d3c72ed859d3d6503d1bcb6c092a6c3d40549a077d6e108fa7e590ceac4204895e185ffbb3939873fc28075af3dc6788469"
            + "f770a44c8e945d2f60b41b8ae3089687862341d9326be1f53a862c4d7908cd6ee96125138cb8a370528e08cc988ae7f5886f"
            + "dc482e67da5cb2c0d97aecca61a9e3bc9f79aa339571f4e9503f3c9439197331c8d0230ca5eaf81711d1c032978f3ea9e059"
            + "e2b3003a72e6d3eaba3a68f73424ecf39b2e88c29fc9f7f75bb4f31ee6dc440eff969c42ee852c47ce58b1fe659dccf281ab"
            + "0fcaceb9f2506dea9d14682d930f2f348448b05ce695c4fdc9f71ba2800dabaa55f4eec1de62db4d3dbe31c4a09e1b65170d"
            + "ebc36d5e31d0a2fdcf6249259cf5b4dbdfbde2cd6ed0cad554e7b219f55a9aaca4fcfb02234ff341e9b168c97bf4edd6b1b4"
            + "b936b4a974d055c4b6bbb356335383c375b79be3caa03de5b499dd2c030e4453188095e93fa04536a28d35e571aea880fd64"
            + "46c43c2840bd4a83b03096917b1f37224d661347645ec044a2fdccee8b5520bc117b2c4bd78ddaea790c4428295ddfd9f574"
            + "f555b7f5bd7e59732c7c8806caa66e4b2d45704d6b07dc9811d7848e1585378daa4641083110484dba5a5f9744228b052eb8"
            + "f756f807ec02ebe653579052ebe5f990bc7391448decb067a8e22e333426aad86bcf5a46859baab5d6aea1630b3758d8a6d7"
            + "f40a43cfc6d4bd9a11960ea931d8bb054ebe98dbb5acac9ff8ee42b8ae2790ad9ded006aead0142a917588159b069f879dd0"
            + "fbae8683e87cb87f2522ade8f8411a1b74fd2c9b4dc5ab13cd8b48dcef02b45c17dbfa7dffae3cd8d173228850abbf018809"
            + "f0f100229c64bacac52a97e1def0f8bc1855e2132234421a9fe2a863ba6852d34de72ccff47310ae8229d90c7a3a4fe4c002"
            + "70fd128de50d0eecf1c4504e2f7bc4645ef73b03976739a1f1827a806a61c550e30bb9d4a57df05eada316b933f74742283a"
            + "eb554e62485b8a0d64f5557e412769c536a4232e5c12f74a181a56799b702565ae3da729ad57dc701739164e123b13d16e7b"
            + "e7ac263112589e707a6cc93c98fa905cba1dadb18c6539a7a2e263929106b6fc8ab6a25c0c0f94db9474878fc11166bcdbb5"
            + "1a7c3b6f0df7c58322c29ae016d95b470428c0f5d0ea1adc331bd50eb42ea72b4ea7ff62cc5c98c1c10be84ef91840f786c8"
            + "71cb939cb596c238f4b915921d3aaf02d19c023828d461cf7c6730c1dcddf7579072bbe62381c9ddc0e6cdb9b4c0a7ffa455"
            + "5683b548b24c48944c22e6efb628caf0113a3962bf1e1baea382c05ce8b2026a15acd64b559cfe53cbdf3d9fef11c5cf367b"
            + "cd66fd07e010cd31806f4c4ac421136f0b63c7b2ed2552a7dc8114d9c3789e7fda55a66be62bffa86dbeacf4cce3e3e63d0f"
            + "421fba53bb05d6e88bf98065bda3c116cab65168d6120389fc2f38b4d3073548170f73df121a5278d6652867db0a4580b0a1"
            + "85d50697d0ddd56c7fb8c82d0c85c89b8af0c012b518830c95cfaac9d74fd3d021f4be9e7bbf929cdeb4eb85c1ab0521ec39"
            + "8e0770663de8c6f15b9f125bc56a0158e857368bcfd2a413b7cc1dc03bd3a7432170581c419371dbdadcfdbf8fc050f5f65c"
            + "69384154b5b2bc3bba278e33c2d335ccae04751937236529dccf7486573c64132cc7e6f1e48518473995e71cd7b57c6c59f9"
            + "82bca2eea94e059bbbdcbe7dec48b3a09f79bbdbe8e5971b975ae03211e4f0b86268aabe58655921b7c785cccba7002c410b"
            + "5d99af5bb0b7802fc99e64a6c2ae26eda2a18417b9e233040f699ff854b8080dc6580da38bc57847a5a48cede0e63fc6d03e"
            + "b9b86125fb3a9bbedab29b8474299f27a61acb16f0c639a345c4ffe2d6c3ee912985eb20eb000c516df748814ff7176d0a30"
            + "5ff1a7ccb591833b418756cda1125ba5a50004f3a8f7fc3c2da39c96dcadf3aaf13a3b4749a8254a5c73e5db553f8e8224a5"
            + "bebaf0cdc6ad5fadd185d44cd61c1ca647391864bfecc5df14a211b6dd07955c154e2b1d5c388270c7073183b7d99e1f0385"
            + "0a987c835e62d6e0781f582b081b2c3d222b30dbd66b12b1c15ad8e4d10177b3911d46117b63efa10ad6e3c6a425084d9f15"
            + "f0447bb6c3f972bd6a17e8d1925ce52f0b1175bc10ca399577b97675e3fb9c71b17ceeb40f823f903e9825aa10c25491623c"
            + "6f6fc5d06b51f0d21872c92469c4c13953f7f35a8abf67aaf9d7ef416d6138a4b6307ba5c3ef85cf1a83a03efc18ac4ecf39"
            + "6ce4e89ced760669bf71bf7ded136f44e54211be788350468da0fae8e8492be42af1b5624722a696fd759edda0124519def6"
            + "c8248c9c738472460f2cc3eba8e6a2926e36c311e93ddec14567c955aec044faf9d2f951610c44d2caf6cd9f1eed280f83db"
            + "36bfc584b0c3cbdc648f4866f6ff4aa50286746219929a196a80c4fca484a520437b53999f40b7aa1fcb987376c2163d8ff2"
            + "3e8213620c10169f3d1bb8135360b75da710deff50788067add2dc244c862665f3ce8452dbbc86f256edd623a0770e6da3fc"
            + "9b3377561993ddf35bbac1ea38c0cdd24eb98bad9919e3c8f8e85d6045b672e2f81bfb9df59ba236d5c7b6fb77e659faf733"
            + "9466029d5c023d46796dc64fb409c07b9dd0431e7a08c97be823def122ca922cb6de4f45384fa788e8e4bf96585b2ed25e85"
            + "6957e648275aae09f93c106e21217360ea79ae809418bc8c75096b00050821242e344447495f667e859395979bc4d5e8f104"
            + "071831444653596c777d8998b5bbcbdaeffe02303e41495256606b8da9bbbec7ddf0090d1b37444b57717e8d9a9bb1b3bec6"
            + "cbd1f1fc0000001629394d";
}
