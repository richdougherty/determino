package probe.life;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.BreakIterator;
import java.text.Collator;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.MessageFormat;
import java.text.Normalizer;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** A little of each part of the JDK that ordinary programs use: dates, formats, digests, timers, streams. */
public class Everyday {
    private interface Cell {
        Object run() throws Throwable;
    }

    private static final Map<String, Cell> ALL = new LinkedHashMap<>();

    static {
        ALL.put("format date", () -> LocalDate.of(2024, 2, 29).format(DateTimeFormatter.ISO_DATE) + LocalDateTime.of(2024,1,2,3,4,5).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        ALL.put("month name", () -> LocalDate.of(2024, 2, 29).format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)));
        ALL.put("parse date", () -> LocalDate.parse("2024-02-29").plusYears(1) + " " + Duration.parse("PT1H2M") + Instant.parse("2020-01-01T00:00:00Z"));
        ALL.put("zoned", () -> ZonedDateTime.of(2024,7,1,0,0,0,0, ZoneId.of("Pacific/Auckland")).toInstant() + " " + ZonedDateTime.of(2024,7,1,0,0,0,0, ZoneId.of("UTC")));
        ALL.put("simple date format", () -> {
            var f = new SimpleDateFormat("yyyy-MM-dd");
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            return f.format(new Date(0));
        });
        ALL.put("calendar", () -> {
            var c = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.ROOT);
            c.setTimeInMillis(0);
            return c.get(Calendar.YEAR);
        });
        ALL.put("format", () -> String.format(Locale.ENGLISH, "%5d|%-5s|%05.2f|%x|%,d|%b|%c|%e", 5, "a", 3.14159, 255, 1234567, true, 'c', 12345.678));
        ALL.put("format date time", () -> String.format("%tY-%<tm-%<td", LocalDate.of(2024,1,2)));
        ALL.put("number format", () -> NumberFormat.getInstance(Locale.ENGLISH).format(1234567.891));
        ALL.put("percent", () -> NumberFormat.getPercentInstance(Locale.US).format(0.25));
        ALL.put("currency", () -> NumberFormat.getCurrencyInstance(Locale.US).format(1234.5));
        ALL.put("decimal format", () -> new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ENGLISH)).format(1234.5));
        ALL.put("message format", () -> MessageFormat.format("{0} has {1}", "a", "b"));
        ALL.put("message format number", () -> new MessageFormat("{0} has {1}", Locale.ENGLISH).format(new Object[] {"a", 1234}));
        ALL.put("collator", () -> Collator.getInstance(Locale.ENGLISH).compare("a", "b"));
        ALL.put("break iterator", () -> {
            var b = BreakIterator.getWordInstance(Locale.ENGLISH);
            b.setText("a b");
            return b.next();
        });
        ALL.put("upper case Turkish", () -> "title".toUpperCase(Locale.of("tr")));
        ALL.put("regex", () -> "a1b22".replaceAll("[0-9]+", "#") + "x,y".split(",").length + java.util.regex.Pattern.compile("(?<n>\\d+)").matcher("ab12").results().map(m -> m.group()).toList());
        ALL.put("uuid", () -> UUID.randomUUID().toString().length() + UUID.nameUUIDFromBytes("a".getBytes()).toString());
        ALL.put("secure random", () -> new java.security.SecureRandom().nextInt(5) < 5);
        ALL.put("sha", () -> HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest("a".getBytes())));
        ALL.put("md5", () -> HexFormat.of().formatHex(java.security.MessageDigest.getInstance("MD5").digest("a".getBytes())));
        ALL.put("hmac", () -> {
            var m = javax.crypto.Mac.getInstance("HmacSHA256");
            m.init(new javax.crypto.spec.SecretKeySpec("k".getBytes(), "HmacSHA256"));
            return HexFormat.of().formatHex(m.doFinal("a".getBytes()));
        });
        ALL.put("aes", () -> {
            var m = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding");
            m.init(1, new javax.crypto.spec.SecretKeySpec(new byte[16], "AES"), new javax.crypto.spec.IvParameterSpec(new byte[16]));
            return HexFormat.of().formatHex(m.doFinal("a".getBytes()));
        });
        ALL.put("base64", () -> Base64.getEncoder().encodeToString("hello".getBytes()) + new String(Base64.getMimeDecoder().decode("aGk=")));
        ALL.put("charset", () -> new String("é€".getBytes(StandardCharsets.UTF_16), StandardCharsets.UTF_16) + Arrays.toString("é".getBytes("windows-1252")) + Charset.forName("ISO-8859-15").newEncoder().canEncode('€'));
        ALL.put("shift jis", () -> Arrays.toString("あ".getBytes("Shift_JIS")));
        ALL.put("normalizer", () -> Normalizer.normalize("é", Normalizer.Form.NFD).length());
        ALL.put("properties", () -> {
            var p = new Properties();
            p.load(new java.io.StringReader("a=b\nc:d"));
            var w = new java.io.StringWriter();
            return new TreeMap<>(p);
        });
        ALL.put("resource bundle", () -> ResourceBundle.getBundle("nope"));
        ALL.put("scanner", () -> {
            var s = new Scanner("1 2.5 x").useLocale(Locale.ENGLISH);
            return s.nextInt() + s.nextDouble() + s.next();
        });
        ALL.put("bigdecimal", () -> new BigDecimal("1.10").divide(new BigDecimal("3"), MathContext.DECIMAL64) + " " + BigInteger.TWO.pow(200).mod(BigInteger.valueOf(97)));
        ALL.put("timer", () -> {
            var q = new LinkedBlockingQueue<Integer>();
            var t = new java.util.Timer(true);
            t.schedule(new TimerTask() {
                public void run() {
                    q.add(1);
                }
            }, 10);
            int r = q.take();
            t.cancel();
            return r;
        });
        ALL.put("scheduled", () -> {
            var e = Executors.newScheduledThreadPool(1);
            var n = new int[1];
            var f = e.scheduleAtFixedRate(() -> {
                if (++n[0] == 3) throw new IllegalStateException("three");
            }, 1, 1, TimeUnit.MILLISECONDS);
            try {
                f.get();
            } catch (ExecutionException x) {
                return x.getCause() + " " + n[0];
            } finally {
                e.shutdown();
            }
            return 0;
        });
        ALL.put("timeouts", () -> {
            try {
                new CompletableFuture<Integer>().orTimeout(5, TimeUnit.MILLISECONDS).join();
            } catch (CompletionException x) {
                return x.getCause() + "" + new CompletableFuture<Integer>().completeOnTimeout(4, 1, TimeUnit.MILLISECONDS).join();
            }
            return 0;
        });
        ALL.put("flow", () -> {
            var l = new CountDownLatch(1);
            var got = Collections.synchronizedList(new ArrayList<Object>());
            try (var p = new SubmissionPublisher<Integer>()) {
                p.consume(got::add).thenRun(l::countDown);
                p.submit(1);
                p.submit(2);
            }
            l.await();
            return got;
        });
        ALL.put("parallel stream", () -> IntStream.range(0, 1000).parallel().map(i -> i * 2).sum());
        ALL.put("collectors", () -> Stream.of("a","bb","cc").collect(Collectors.groupingBy(String::length, TreeMap::new, Collectors.joining("|"))));
        ALL.put("record text", () -> {
            record P(int a, String b) { } return new P(1, "x") + " " + new P(1, "x").equals(new P(1, "x"));
        });
        ALL.put("serialize", () -> {
            var o = new java.io.ByteArrayOutputStream();
            try (var x = new java.io.ObjectOutputStream(o)) {
                x.writeObject(new ArrayList<>(List.of(1, "a", LocalDate.of(2020,1,1))));
            }
            return new java.io.ObjectInputStream(new ByteArrayInputStream(o.toByteArray())).readObject();
        });
        ALL.put("xml", () -> javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream("<a b='c'/>".getBytes())).getDocumentElement().getAttribute("b"));
        ALL.put("uri", () -> java.net.URI.create("http://a.b/c?d=e#f").resolve("../x") + java.net.URLEncoder.encode("a b&ü", StandardCharsets.UTF_8) + java.net.URLDecoder.decode("a+b", StandardCharsets.UTF_8));
        ALL.put("url", () -> new java.net.URL("http://a.b:80/c").getPort());
        ALL.put("weak map", () -> {
            var m = new WeakHashMap<Object,Integer>();
            Object k = new Object();
            m.put(k, 1);
            return m.get(k);
        });
        ALL.put("exchanger", () -> {
            var x = new Exchanger<Integer>();
            var f = CompletableFuture.supplyAsync(() -> {
                try {
                    return x.exchange(1);
                } catch (InterruptedException e) {
                    return 0;
                }
            });
            return x.exchange(2) + f.get();
        });
        ALL.put("stamped", () -> {
            var l = new java.util.concurrent.locks.StampedLock();
            long s = l.tryOptimisticRead();
            return l.validate(s) + " " + l.isReadLocked();
        });
        ALL.put("phaser", () -> {
            var p = new Phaser(1);
            int a = p.arriveAndAwaitAdvance();
            return a + p.getPhase();
        });
        ALL.put("fork join", () -> new ForkJoinPool(2).invoke(new RecursiveTask<Integer>() {
            protected Integer compute() {
                return 5;
            }
        }));
        ALL.put("proxy", () -> ((Supplier<?>) java.lang.reflect.Proxy.newProxyInstance(Everyday.class.getClassLoader(), new Class<?>[] {Supplier.class}, (p, m, a) -> m.getName())).get());
        ALL.put("bean info", () -> java.beans.Introspector.getBeanInfo(Thread.class).getPropertyDescriptors().length > 3);
        ALL.put("stack trace", () -> {
            var w = new java.io.StringWriter();
            new Exception("x", new Error("y")).printStackTrace(new java.io.PrintWriter(w));
            return w.toString().contains("Caused by: java.lang.Error: y");
        });
        ALL.put("a local record", () -> {
            record P(int a, String b) { }
            return new P(1, "x") + " " + new P(1, "x").hashCode();
        });
        ALL.put("dates in other languages", () -> {
            StringBuilder s = new StringBuilder();
            for (String l : new String[] {"de", "fr", "ja", "ar", "en-GB", "pt-BR"}) {
                Locale locale = Locale.forLanguageTag(l);
                s.append(LocalDate.of(2024, 2, 29).format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", locale)));
                s.append(NumberFormat.getInstance(locale).format(1234567.891)).append(DecimalFormatSymbols.getInstance(locale).getDecimalSeparator());
            }
            return s;
        });
        ALL.put("sorted by a language", () -> {
            List<String> all = new ArrayList<>(List.of("zebra", "\u00c4pfel", "apfel", "Zoo"));
            all.sort(Collator.getInstance(Locale.GERMAN));
            return all;
        });
    }

    public static List<String> names() {
        return List.copyOf(ALL.keySet());
    }

    public static Object run(String name) {
        try {
            return String.valueOf(ALL.get(name).run());
        } catch (Throwable e) {
            return e.toString();
        }
    }
}
