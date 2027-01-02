import java.lang.reflect.*;
import java.util.Arrays;
/** The library's own calls that read and write ASN.1. */
public class Asn1 {
    static String hex(byte[] all) {
        if (all == null) return "null";
        StringBuilder s = new StringBuilder();
        for (byte b : all) s.append(String.format("%02x", b));
        return s.toString();
    }
    static byte[] un(String h) {
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
    static byte[] text(int n) {
        byte[] all = new byte[n];
        for (int i = 0; i < n; i++) all[i] = (byte) (i * 7 + 3);
        return all;
    }
    interface Act { Object does() throws Throwable; }
    static String show(Object o) {
        if (o instanceof byte[]) return hex((byte[]) o);
        if (o instanceof byte[][]) { String s = "["; for (byte[] b : (byte[][]) o) s += hex(b) + ", "; return s + "]"; }
        if (o instanceof Long) return (Long) o == 0 ? "0L" : "an object";
        return String.valueOf(o);
    }
    static String wrong(Throwable t) {
        String s = t.toString();
        for (t = t.getCause(); t != null; t = t.getCause()) s += " by " + t;
        return s;
    }
    static void says(String what, Act act) {
        String said;
        try { said = show(act.does()); } catch (Throwable t) { said = wrong(t); }
        System.out.println(what + ": " + said);
    }

    static Method[] all;
    static Object c(String name, Object... a) throws Throwable {
        for (Method m : all) if (m.getName().equals(name) && m.getParameterCount() == a.length) {
            m.setAccessible(true);
            try { return m.invoke(null, a); } catch (InvocationTargetException e) { throw e.getCause(); }
        }
        throw new Error("no " + name + " of " + a.length);
    }
    static void t(String name, Object... a) { says(name, () -> c(name, a)); }
    static long l(String name, Object... a) throws Throwable { return (Long) c(name, a); }
    public static void main(String[] args) throws Throwable {
        all = Class.forName("com.android.org.conscrypt.NativeCrypto").getDeclaredMethods();
        String[] reads = {"sequence", "tagged", "octetstring", "uint64", "null", "oid", "oid_raw", "is_empty"};
        for (String h : new String[] {"", "00", "30", "3000", "300101", "30020101", "3081020101", "308180", "3080", "02", "0200", "020100", "020180", "02020080", "02020001", "02087fffffffffffffff", "020900ffffffffffffffff", "0209010000000000000000", "0500", "050100", "0400", "0403010203", "0600", "06092a864886f70d010101", "0603550403", "06028001", "06018a", "0300", "030100", "030200ff", "030207ff", "a0030201ff", "a1020500", "1f8100", "0000", "2000", "1f1f00", "1f1e00", "5f83ffffff7f00", "5f8480808000", "5f83ffffff7f", "9f200100", "bf200100", "0c0161"}) {
            System.out.println("-- " + h);
            for (String r : reads) says(r, () -> { long n = l("asn1_read_init", (Object) un(h)); Object o = c("asn1_read_" + r, n); String s = show(o); if (r.equals("uint64")) s = "" + o; s += " rest " + c("asn1_read_is_empty", n); if (r.equals("sequence") || r.equals("tagged")) s += " " + c("asn1_read_is_empty", o); return s; });
            for (int i : new int[] {0, 7}) says("bits " + i, () -> c("asn1_read_bitstring_payload", l("asn1_read_init", (Object) un(h)), i));
            for (int i : new int[] {0, 1, 2}) says("tag " + i, () -> c("asn1_read_next_tag_is", l("asn1_read_init", (Object) un(h)), i));
        }
        t("asn1_read_free", 0L);
        t("asn1_write_free", 0L);
        says("whole", () -> {
            long w = l("asn1_write_init"), s = l("asn1_write_sequence", w), g = l("asn1_write_tag", s, 3), in = l("asn1_write_sequence", g);
            for (long n : new long[] {0, 1, 127, 128, 255, 256, 65535, -1, Long.MIN_VALUE, 1L << 40}) c("asn1_write_uint64", in, n);
            c("asn1_write_null", in);
            c("asn1_write_octetstring", in, text(200));
            c("asn1_write_bitstring", in, text(3));
            c("asn1_write_oid", in, "1.2.840.113549.1.1.10");
            c("asn1_write_oid_raw", in, "2.999.1234567890123");
            c("asn1_write_flush", in);
            long again = l("asn1_write_sequence", s);
            c("asn1_write_octetstring", again, text(0));
            long third = l("asn1_write_tag", s, 0);
            says("the one before", () -> { c("asn1_write_null", again); return 1; });
            says("the one before", () -> { c("asn1_write_flush", again); return 1; });
            byte[] made = (byte[]) c("asn1_write_finish", w);
            return made;
        });
        says("nothing", () -> c("asn1_write_finish", l("asn1_write_init")));
        says("null", () -> c("asn1_write_octetstring", l("asn1_write_init"), null));
        says("null", () -> c("asn1_write_oid", l("asn1_write_init"), null));
        says("null", () -> c("asn1_write_oid_raw", l("asn1_write_init"), null));
        for (String o : new String[] {"", "1", "1.2", "1.40", "0.39", "2.40", "2.999", "3.1", "1.2.", ".1.2", "1.02", "1..2", "1.2.a", "1.2.18446744073709551615", "1.2.18446744073709551616", "2.18446744073709551615", "1.2 "}) says("oid " + o, () -> { long w = l("asn1_write_init"); c("asn1_write_oid_raw", w, o); return c("asn1_write_finish", w); });
        System.out.println("end");
    }
}
