package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * The JDK API inventory: a program per probe, each run under the default edition and compared with what the same
 * probe prints on a JVM.
 * Where the run's answer is meant to differ from a JVM's (its clock at the epoch, its zone UTC, its randomness),
 * the run's is pinned. The pins hold on JDK 21 and JDK 25: a probe whose answer is JDK data (how many locales a
 * JDK has) prints a boolean, not the number. A probe that ends the run {@code UNSUPPORTED} is refused by design (a
 * native library, a {@code WatchService}, {@code Preferences}, a URL's stream, HTTP) and is checked in
 * {@link #theRunRefusesWhatItCannotModelWithASaying}.
 */
class JdkApiInventoryTest {
    record Probe(String name, Class<?> program, String expected) {}

    static Probe probe(String name, Class<?> program, String expected) {
        return new Probe(name, program, expected);
    }

    static final List<Probe> PROBES = List.of(
            probe("io.streams", examples.jdk.IoProbes.class, "streams=104|104|1|258|hi|1.5|78|false"),
            probe("io.readers", examples.jdk.IoProbes.class, "readers=line1|line2|true|x=1|abc|é|2|97|1|true"),
            probe("io.fileApi", examples.jdk.IoProbes.class, "fileApi=THREW IllegalArgumentException: Prefix string \"t\" too short: length must be at least 3"),
            probe("io.fileStreams", examples.jdk.IoProbes.class, "fileStreams=[1, 2, 3, 4, 9]|1|true|1007|[0, 99, 3, 7, 0, 1, 117]"),
            probe("io.exceptions", examples.jdk.IoProbes.class, "exceptions=FileNotFoundException:/no/such/file (No such file or directory) NoSuchFileException NoSuchFileException FileNotFoundException FileNotFoundException EOFException FileNotFoundException IOException"),
            probe("nio.buffers", examples.jdk.IoProbes.class, "buffers=1020304|4|hi|7|true|true|true|1|8|THREW BufferOverflowException"),
            probe("nio.charset", examples.jdk.IoProbes.class, "charset=UTF-8|true|true|true|65533|true|2|true|true|false"),
            probe("nio.files", examples.jdk.IoProbes.class, "files=+nt,+a,+b,c.txt,x.txt,top.txt|false|1|4|[x.txt]|true|1|true|true|true|skipped|skipped|skipped|true|true|false|xx"),
            probe("nio.channels", examples.jdk.IoProbes.class, "channels=101|mapped|true|4|2|He|-1|true"),
            probe("nio.async", examples.jdk.IoProbes.class, "async=5|async|true"),
            probe("net.addresses", examples.jdk.IoProbes.class, "addresses=127.0.0.1|true|localhost|127.0.0.1|localhost|true|1|THREW UnknownHostException|true|0|localhost|true|true|true|true"),
            probe("net.interfaces", examples.jdk.IoProbes.class, "interfaces=eth0:up/1500,lo:lo:up/65536|true|null|true"),
            probe("net.serverTimeouts", examples.jdk.IoProbes.class, "serverTimeouts=THREW SocketTimeoutException@H|THREW SocketTimeoutException@H|true|true|true|true|true"),
            probe("net.http", examples.jdk.IoProbes.class, "http=THREW ConnectException"),
            probe("net.connectFailures", examples.jdk.IoProbes.class, "connectFailures=THREW ConnectException|THREW ConnectException|THREW UnknownHostException|THREW IllegalArgumentException"),
            probe("net.datagram", examples.jdk.IoProbes.class, "datagram=ping|49153|THREW SocketTimeoutException|true|false|true"),
            probe("net.channel", examples.jdk.IoProbes.class, "channel=THREW IllegalBlockingModeException: null"),
            probe("net.options", examples.jdk.IoProbes.class, "options=5|true|true|true|null|0"),
            probe("zip.inMemory", examples.jdk.IoProbes.class, "inMemory=a.txt:3:true b.bin:3:true|true|true|26|repeated repeated repeated"),
            probe("zip.gzip", examples.jdk.IoProbes.class, "gzip=23|false"),
            probe("io.pipes", examples.jdk.IoProbes.class, "pipes=42|-1"),
            probe("io.console", examples.jdk.IoProbes.class, "console=null"),
            probe("lang.record", examples.jdk.LangProbes.class, "record=true 33 Pt[x=1, y=2] comps=2 isRecord=true"),
            probe("lang.recordPattern", examples.jdk.LangProbes.class, "recordPattern=nested 3,4"),
            probe("lang.sealedSwitch", examples.jdk.LangProbes.class, "sealedSwitch=circle1.0 square2.0 null:isNull"),
            probe("lang.enumSwitch", examples.jdk.LangProbes.class, "enumSwitch=abc B C ordinal=1 name=C cmp=-1"),
            probe("lang.strings", examples.jdk.LangProbes.class, "strings=hello|world|42 x 003.1|AbCAbCAbC|1|x-y|hi|ABC|true|xy|a12.0nulltrue|hello|a#b#|1|-1|294|2|a b|3|llo|true|120|true|true|GRINNING FACE|GREEK|937|c|λ|36|69609650|true"),
            probe("lang.math", examples.jdk.LangProbes.class, "math=3|THREW ArithmeticException|-4|1|0.479425538604203|1024.0|3.0|1.0|5.0|-0.0|2.0|3|5|0|10.0|0.09365700715372371|-255|1010|ffffffffffffffff|0xH.0p-1|1065353216|-1|3|31|64|8|false|3|0.9999999999999999|-1|2147483647|-2147483648|3.141592653589793|180.0|0.7853981633974483|1.0|0.0|0.0|0"),
            probe("lang.objects", examples.jdk.LangProbes.class, "objects=123039|true|x|THREW NullPointerException|d|n|0|true|0|THREW IndexOutOfBoundsException|1|g|7|true|-1|-1|5|3|3|true|1.5|-1|255|true|10|true|true|A|1000|2|5|1.25|true|4294967295|18446744073709551615|1"),
            probe("lang.threadApi", examples.jdk.LangProbes.class, "threadApi=main|true|RUNNABLE|1|false|false|true|5|true|true|true|true|false|true|java.lang.ThreadGroup[name=main,maxpri=10]|true|true"),
            probe("lang.classApi", examples.jdk.LangProbes.class, "classApi=java.lang.String|String|false|true|true|class java.lang.Object|false|true|y|false|true|17|false|nz.rd.determino.internal.sandbox.Program$Loader|public final class java.lang.String|String[]|java.lang.String|THREW ClassNotFoundException|class java.lang.String|true|examples.jdk|false|true|2|false|true"),
            probe("lang.assertions", examples.jdk.LangProbes.class, "assertions=enabled=false"),
            probe("lang.stackWalker", examples.jdk.LangProbes.class, "stackWalker=lambda$main$22,p,main|LangProbes"),
            probe("lang.proxy", examples.jdk.LangProbes.class, "proxy=proxied:applyin|true|true"),
            probe("lang.systemIo", examples.jdk.LangProbes.class, "systemIo=redirected|stdin=-1|console=null"),
            probe("lang.serialization", examples.jdk.LangProbes.class, "serialization=1 self=true transient=0 next=s arr=[1, 2] list=[1, 2] svuid=true"),
            probe("lang.serializationLambda", examples.jdk.LangProbes.class, "serializationLambda=ok -1"),
            probe("lang.externalizable", examples.jdk.LangProbes.class, "externalizable=E:x"),
            probe("lang.clone", examples.jdk.LangProbes.class, "clone=[1, 2]true"),
            probe("lang.inheritable", examples.jdk.LangProbes.class, "inheritable=v!|init"),
            probe("lang.platformBuilder", examples.jdk.LangProbes.class, "platformBuilder=built0|true"),
            probe("lang.identityHash", examples.jdk.LangProbes.class, "identityHash=true"),
            probe("lang.stringBuffer", examples.jdk.LangProbes.class, "stringBuffer=cab|17|2"),
            probe("lang.throwable", examples.jdk.LangProbes.class, "throwable=3|null|c|x"),
            probe("sec.digest", examples.jdk.TextProbes.class, "digest=2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824|0cc175b9c0f1b6a831c399e269772661|true|false"),
            probe("sec.secureRandom", examples.jdk.TextProbes.class, "secureRandom=6f7e194d2fdd06a7|126266|true|28|true"),
            probe("sec.keypair", examples.jdk.TextProbes.class, "keypair=RSA|true|X.509|EdDSA"),
            probe("sec.signature", examples.jdk.TextProbes.class, "signature=true|true|64"),
            probe("sec.cipher", examples.jdk.TextProbes.class, "cipher=secret|22|AES"),
            probe("sec.keystore", examples.jdk.TextProbes.class, "keystore=true|AES|true"),
            probe("sec.mac", examples.jdk.TextProbes.class, "mac=5031fe3d989c6d15|HmacMD5"),
            probe("sec.providers", examples.jdk.TextProbes.class, "providers=true|true|true|java.security.CodeSource"),
            probe("sec.keyAgreement", examples.jdk.TextProbes.class, "keyAgreement=64"),
            probe("sec.keyFactory", examples.jdk.TextProbes.class, "keyFactory=RSA|94|X.509"),
            probe("text.numbers", examples.jdk.TextProbes.class, "numbers=$1,234.50|￥1,234|1.234,5|50%|(1,234.50)|1.235E4|1234|2M|two|HALF_EVEN"),
            probe("text.messages", examples.jdk.TextProbes.class, "messages=A met B on 1/1/70 at 12:00 AM|3.14|1,234.5|made 5"),
            probe("text.collator", examples.jdk.TextProbes.class, "collator=-1|false|2|true|0|-1"),
            probe("text.breakIterator", examples.jdk.TextProbes.class, "breakIterator=5|3|true"),
            probe("text.dates", examples.jdk.TextProbes.class, "dates=January 1, 1970, 12:00 AM|1970年1月1日木曜日|12:00:00 AM|true|1709164800000|janv. 1|true"),
            probe("text.normalizer", examples.jdk.TextProbes.class, "normalizer=true|2|fi|true|h|true"),
            probe("regex.basic", examples.jdk.TextProbes.class, "regex=abc,def|34-12|true|y2024x|[2024]|true|2|true|true|true|true|[aaa]|2|[a, b, c]|2|true|[ab12]|true|true|true"),
            probe("regex.greedy", examples.jdk.TextProbes.class, "regexGreedy=a><b|a|true|true|true|true|true"),
            probe("math.big", examples.jdk.TextProbes.class, "big=1219326311370217952237463801111263526900|31|3|1|true|5|ff|2|8|1.23|0.3333333|0.3|3.33333|2|-1|1000|5|2|8|7|1.00|0|2|true|13|9"),
            probe("math.strict", examples.jdk.TextProbes.class, "strictMath=1.4142135623730951|1.0|3.0|1.0|1.4142135623730951|0.7853981633974483|2.220446049250313E-16|1.0000000000000002|-2.0|1.5|1.0|8.0|1.0|1.5707963267948966|0.09365700715372371|3|2.0|3.0|-2|7|2.0"),
            probe("stream.collectors", examples.jdk.TextProbes.class, "collectors=[a, b, c]|{a=2, b=2, c=1}|[apple-banana-avocado-blueberry-cherry]|2|9|6.6|5|blueberry|[9, 7]|3|39|5"),
            probe("stream.ops", examples.jdk.TextProbes.class, "ops=[1, 2, 3, 4, 5]|[x, x, x]|[1, 2, 3, 4, 5]|[1, 2]|[3, 1]|[1, 2]|[1, 2, 3]|true|true|false|10|[0, 1, 2, 3, 4]|[a, b, c]|3|2.0|[1, 10, 2, 20]|0|[1]|[1, 2]|3|6"),
            probe("stream.regex", examples.jdk.TextProbes.class, "streamRegex=[,  ,  ]|3|[x, y, z]|[p, q]"),
            probe("stream.collectorOf", examples.jdk.TextProbes.class, "collectorOf=ab"),
            probe("jul.logger", examples.jdk.TextProbes.class, "logger=01, 2000 12:00:00 AM examples.jdk.TextProbes lambda$main$46|WARNING: warned|Jan 01, 2000 12:00:00 AM examples.jdk.TextProbes lambda$main$46|FINE: fine||global|true|800"),
            probe("imageio.png", examples.jdk.TextProbes.class, "imageio=16711680|4|true|true|true"),
            probe("util.function", examples.jdk.TextProbes.class, "function=8|7|5|b|true|false|9|true"),
            probe("util.serviceLoader", examples.jdk.LangProbes.class, "unknown probe util.serviceLoader"),
            probe("util.resourceBundle", examples.jdk.LangProbes.class, "unknown probe util.resourceBundle"),
            probe("util.observer", examples.jdk.TextProbes.class, "observer=0|true"),
            probe("util.currency", examples.jdk.TextProbes.class, "currency=JPY|978|true|$|2"),
            probe("util.uuid", examples.jdk.TextProbes.class, "uuid=9dd4e461-268c-3034-b5c8-564e155c67a6|1|true|1314564453825188563")
    );

    @Test
    void everyProbePrintsWhatItPrints() {
        for (Probe p : PROBES) {
            Outcome o = Scenario.main(p.program(), p.name())
                    .memoryModel(MemoryModel.X86_64)
                    .edition(Edition.E2026_12_TYPICAL)
                    .run(Oracle.usual());
            assertEquals(Outcome.Kind.FINISHED, o.kind(), p.name() + ": " + o);
            assertEquals(javacFree(p.expected()), javacFree(o.label()), p.name());
        }
    }

    /**
     * A label with javac's numbers for lambda bodies ({@code lambda$main$22}) taken out: javac numbers them in its own
     * order, which differs between releases (JDK 25's javac gives that body 20), so a probe's pin can't name them.
     */
    static String javacFree(String label) {
        return label.replaceAll("lambda\\$(\\w+)\\$\\d+", "lambda\\$$1\\$N");
    }

    @Test
    void theSameInTwoRuns() {
        for (Probe p : PROBES.subList(0, PROBES.size() / 3)) {
            String again = Scenario.main(p.program(), p.name()).run(Oracle.usual()).label();
            assertEquals(p.expected(), again, p.name());
        }
    }

    @Test
    void theHostJdksVersionShows() {
        // The run models the JDK the host runs: its version is the host's own, which differs between JDKs, so the
        // probe is checked for its shape rather than pinned.
        Outcome o = Scenario.main(examples.jdk.LangProbes.class, "lang.runtime").run(Oracle.usual());
        assertTrue(o.label().matches("runtime=\\d+\\|true\\|true\\|[^|]+\\|true\\|java\\|true\\|:\\|true\\|true\\|true\\|.+"), o.label());
    }

    @Test
    void theRunRefusesWhatItCannotModelWithASaying() {
        for (Probe p : List.of(
                probe("lang.jni", examples.jdk.LangProbes.class, "jni=THREW UnsatisfiedLinkError"),
                probe("lang.loadLibrary", examples.jdk.LangProbes.class, "loadLibrary=THREW UnsatisfiedLinkError"),
                probe("lang.foreign", examples.jdk.LangProbes.class, "~foreign=jdk.internal.foreign."),
                probe("nio.watch", examples.jdk.IoProbes.class, null),
                probe("zip.zipFile", examples.jdk.IoProbes.class, null),
                probe("net.https", examples.jdk.IoProbes.class, null),
                probe("prefs.user", examples.jdk.TextProbes.class, null))) {
            Outcome o = Scenario.main(p.program(), p.name()).memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_TYPICAL).run(Oracle.usual());
            if (p.expected() == null) {
                assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), p.name() + ": " + o);
                assertTrue(o.detail().startsWith("real I/O") || o.detail().contains("not modelled"), o.detail());
                if (p.name().equals("nio.watch")) {
                    // The same refusal on every host, as the service is made: macOS's would get as far as register.
                    assertTrue(o.detail().contains("FileSystem.newWatchService (a watch service on the host's disk"), o.detail());
                }
            } else if (p.expected().startsWith("~")) {
                // The foreign function API's linker is made (the README's "refused" is of calling through it).
                assertEquals(Outcome.Kind.FINISHED, o.kind(), p.name());
                assertTrue(o.label().startsWith(p.expected().substring(1)), o.label());
            } else {
                assertEquals(p.expected(), o.label(), p.name());
            }
        }
    }
}
