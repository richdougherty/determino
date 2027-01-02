import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** Every charset there is, both ways, with some texts of these, or all if there is an argument: pieces of any size, errors reported, ignored and replaced, and which has all of another. */
public class Charsets {
    static final String[] TEXTS = {"Hello, 1~\\^|!\r\n", "Grüße à ça ñ €5 ½", "Привет Ωμέγα שלום سلام", "日本語カナｶﾅ漢字", "中文繁體简体", "한국어",
        "\ud83d\ude00\ud842\udfb7", "हिन्दी தமிழ் ไทย", "a\u0301\u304b\u309a\uff5e\u2014\uf8ff", "x\ud800y\udc00z\u0085\u0000\u001b\u000e"};

    static int hash(int h, int v) { return h * 31 + v; }

    /** Turns units or bytes over in pieces, with little room each time. */
    static String encode(CharsetEncoder e, String text, int piece, int room) {
        StringBuilder made = new StringBuilder();
        ByteBuffer out = ByteBuffer.allocate(room);
        CharBuffer in = CharBuffer.allocate(text.length() + 64);
        e.reset();
        int at = 0;
        for (int steps = 0; steps < 400; steps++) {
            int n = Math.min(piece, text.length() - at);
            in.put(text, at, at + n).flip();
            at += n;
            CoderResult r = e.encode(in, out, at == text.length());
            drain(out, made);
            in.compact();
            if (r.isError()) return made + " " + r;
            if (r.isUnderflow() && at == text.length()) break;
        }
        for (int steps = 0; steps < 60; steps++) {
            CoderResult r = e.flush(out);
            drain(out, made);
            if (r.isError()) return made + " " + r;
            if (r.isUnderflow()) break;
        }
        return made.toString();
    }

    static void drain(ByteBuffer out, StringBuilder made) {
        out.flip();
        while (out.hasRemaining()) made.append(Character.forDigit(out.get(out.position()) >> 4 & 15, 16)).append(Character.forDigit(out.get() & 15, 16));
        out.clear();
    }

    static String decode(CharsetDecoder d, byte[] bytes, int piece, int room) {
        StringBuilder made = new StringBuilder();
        CharBuffer out = CharBuffer.allocate(room);
        ByteBuffer in = ByteBuffer.allocate(bytes.length + 64);
        d.reset();
        int at = 0;
        for (int steps = 0; steps < 400; steps++) {
            int n = Math.min(piece, bytes.length - at);
            in.put(bytes, at, n).flip();
            at += n;
            CoderResult r = d.decode(in, out, at == bytes.length);
            out.flip();
            made.append(out);
            out.clear();
            in.compact();
            if (r.isError()) return told(made) + " " + r;
            if (r.isUnderflow() && at == bytes.length) break;
        }
        for (int steps = 0; steps < 60; steps++) {
            CoderResult r = d.flush(out);
            out.flip();
            made.append(out);
            out.clear();
            if (r.isError()) return told(made) + " " + r;
            if (r.isUnderflow()) break;
        }
        return told(made);
    }

    static String told(CharSequence text) {
        StringBuilder made = new StringBuilder();
        for (int i = 0; i < text.length(); i++) made.append(Integer.toHexString(text.charAt(i))).append('.');
        return made.toString();
    }

    static byte[] bytes(String hex) {
        byte[] made = new byte[hex.length() / 2];
        for (int i = 0; i < made.length; i++) made[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        return made;
    }

    static String tried(java.util.function.Supplier<String> what) {
        try { return what.get(); } catch (RuntimeException | Error e) { return e.toString(); }
    }

    public static void main(String[] args) {
        boolean all = args.length > 0;
        List<Charset> sets = new ArrayList<>(Charset.availableCharsets().values());
        for (Charset c : sets) {
            Random random = new Random(c.name().hashCode());
            int told = 0;
            StringBuilder says = new StringBuilder();
            for (CodingErrorAction about : new CodingErrorAction[] {CodingErrorAction.REPORT, CodingErrorAction.IGNORE, CodingErrorAction.REPLACE}) {
                for (String text : all ? TEXTS : new String[] {TEXTS[random.nextInt(TEXTS.length)], TEXTS[random.nextInt(TEXTS.length)]}) {
                    int piece = 1 + random.nextInt(9), room = 8 + random.nextInt(9);
                    String made = tried(() -> encode(c.newEncoder().onMalformedInput(about).onUnmappableCharacter(about), text, piece, room));
                    byte[] bytes = bytes(made.split("[ :]")[0].matches("([0-9a-f]{2})*") ? made.split("[ :]")[0] : "");
                    String back = tried(() -> decode(c.newDecoder().onMalformedInput(about).onUnmappableCharacter(about), bytes, piece, room));
                    byte[] broken = bytes.clone();
                    for (int i = 0; i < broken.length; i++) if (random.nextInt(4) == 0) broken[i] = (byte) random.nextInt(256);
                    String again = tried(() -> decode(c.newDecoder().onMalformedInput(about).onUnmappableCharacter(about), broken, piece, room));
                    for (String s : new String[] {made, back, again}) { told = hash(told, s.hashCode()); if (all) says.append("\n  ").append(s); }
                }
            }
            System.out.println(c.name() + " " + Integer.toHexString(told) + says);
        }
        String[] few = {"US-ASCII", "ISO-8859-1", "windows-1252", "Shift_JIS", "GB18030", "UTF-8", "ISO-2022-JP", "HZ-GB-2312", "x-iscii-de", "Big5", "EUC-KR", "x-compound-text", "x-LMBCS-1"};
        for (String one : few) {
            StringBuilder made = new StringBuilder(one + " has");
            for (String other : few) if (Charset.forName(one).contains(Charset.forName(other))) made.append(' ').append(other);
            System.out.println(made);
        }
        for (String n : new String[] {"latin1", "utf8", "x-nope", "sjis", "x-sjis", "CP1252", "ibm-1252_P100-2000", "ISCII,version=3", "UTF-16,version=1", "a b"})
            System.out.println(n + " " + tried(() -> { Charset c = Charset.forName(n); return c.name() + " " + c.getClass().getName(); }));
        byte[] long1 = new byte[40];
        System.out.println(tried(() -> "" + Charset.forName("UTF-7").newEncoder().replaceWith(long1)));
    }
}
