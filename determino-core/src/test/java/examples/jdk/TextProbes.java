package examples.jdk;

import java.awt.image.BufferedImage;
import java.io.*;
import java.math.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.*;
import java.text.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.util.logging.*;
import java.util.regex.*;
import java.util.stream.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import javax.imageio.ImageIO;

/** Security, text, streams, regex, math, logging, JDBC, preferences, management, images. One probe per run. */
public class TextProbes {
    interface C { Object call() throws Exception; }

    static String tidy(String m) {
        String s = m.replace('\n', '|').replaceAll("0x[0-9a-f]+", "0xH").replaceAll("@[0-9a-f]+", "@H");
        return s.substring(0, Math.min(600, s.length()));
    }

    static void p(String name, C c) throws Exception {
        try {
            System.out.println(name + "=" + tidy(String.valueOf(c.call())));
        } catch (Throwable t) {
            String m = String.valueOf(t.getMessage());
            System.out.println(name + "=THREW " + t.getClass().getSimpleName() + (m == null || m.isBlank() ? "" : ": " + tidy(m)));
        }
    }

    static String r(C c) throws Exception {
        try {
            return String.valueOf(c.call());
        } catch (Throwable t) {
            return "THREW " + t.getClass().getSimpleName();
        }
    }

    static String group(String regex, String input, int g) { Matcher m = Pattern.compile(regex).matcher(input); return m.find() ? m.group(g) : null; }

    static String hex(byte[] b) {
        return HexFormat.of().formatHex(b);
    }

    public static void main(String[] a) throws Exception {
        switch (a[0]) {
            case "sec.digest" -> p("digest", () -> hex(MessageDigest.getInstance("SHA-256").digest("hello".getBytes(StandardCharsets.UTF_8))) + "|" + hex(MessageDigest.getInstance("MD5").digest("a".getBytes())) + "|" + MessageDigest.isEqual(new byte[] {1}, new byte[] {1}) + "|" + MessageDigest.isEqual(new byte[] {1}, new byte[] {2}));
            case "sec.secureRandom" -> p("secureRandom", () -> {
                SecureRandom r = new SecureRandom();
                byte[] b = new byte[8];
                r.nextBytes(b);
                return hex(b) + "|" + r.nextInt(1_000_000) + "|" + (new SecureRandom().nextInt(100) < 100) + "|" + SecureRandom.getInstance("SHA1PRNG").nextInt(100) + "|" + (SecureRandom.getInstanceStrong().nextInt(100) >= 0);
            });
            case "sec.keypair" -> p("keypair", () -> {
                KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
                g.initialize(512);
                KeyPair kp = g.generateKeyPair();
                return kp.getPublic().getAlgorithm() + "|" + (kp.getPrivate() != null) + "|" + KeyPairGenerator.getInstance("EC").generateKeyPair().getPublic().getFormat() + "|" + KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getAlgorithm();
            });
            case "sec.signature" -> p("signature", () -> {
                KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
                Signature s = Signature.getInstance("Ed25519");
                s.initSign(kp.getPrivate());
                s.update("msg".getBytes());
                byte[] sig = s.sign();
                s.initVerify(kp.getPublic());
                s.update("msg".getBytes());
                boolean ok = s.verify(sig);
                s.update("x".getBytes());
                return ok + "|" + (s.verify(sig) == false) + "|" + sig.length;
            });
            case "sec.cipher" -> p("cipher", () -> {
                KeyGenerator kg = KeyGenerator.getInstance("AES");
                kg.init(128);
                SecretKey key = kg.generateKey();
                byte[] iv = new byte[12];
                new SecureRandom().nextBytes(iv);
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
                byte[] ct = c.doFinal("secret".getBytes());
                c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
                return new String(c.doFinal(ct)) + "|" + ct.length + "|" + key.getAlgorithm();
            });
            case "sec.keystore" -> p("keystore", () -> {
                KeyStore ks = KeyStore.getInstance("PKCS12");
                ks.load(null, "pw".toCharArray());
                KeyGenerator kg = KeyGenerator.getInstance("AES");
                kg.init(128);
                SecretKey k = kg.generateKey();
                KeyStore.SecretKeyEntry e = new KeyStore.SecretKeyEntry(k);
                ks.setEntry("k", e, new KeyStore.PasswordProtection("pw".toCharArray()));
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                ks.store(bos, "pw".toCharArray());
                KeyStore back = KeyStore.getInstance("PKCS12");
                back.load(new ByteArrayInputStream(bos.toByteArray()), "pw".toCharArray());
                return back.containsAlias("k") + "|" + back.getKey("k", "pw".toCharArray()).getAlgorithm() + "|" + (bos.size() > 0);
            });
            case "sec.mac" -> p("mac", () -> {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec("key".getBytes(), "HmacSHA256"));
                return hex(mac.doFinal("data".getBytes())).substring(0, 16) + "|" + Mac.getInstance("HmacMD5").getAlgorithm();
            });
            case "sec.providers" -> p("providers", () -> (Security.getProviders().length > 0) + "|" + (Security.getProperty("securerandom.source") != null) + "|" + (System.getProperty("java.security.properties") == null) + "|" + CodeSource.class.getName());
            case "sec.keyAgreement" -> p("keyAgreement", () -> {
                KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
                g.initialize(256);
                KeyPair mine = g.generateKeyPair(), theirs = g.generateKeyPair();
                KeyAgreement ka = KeyAgreement.getInstance("ECDH");
                ka.init(mine.getPrivate());
                ka.doPhase(theirs.getPublic(), true);
                return hex(ka.generateSecret()).length();
            });
            case "sec.keyFactory" -> p("keyFactory", () -> {
                KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
                g.initialize(512);
                KeyPair kp = g.generateKeyPair();
                KeyFactory f = KeyFactory.getInstance("RSA");
                byte[] enc = kp.getPublic().getEncoded();
                PublicKey back = f.generatePublic(new X509EncodedKeySpec(enc));
                return back.getAlgorithm() + "|" + enc.length + "|" + kp.getPublic().getFormat();
            });
            case "text.numbers" -> p("numbers", () -> NumberFormat.getCurrencyInstance(Locale.US).format(1234.5) + "|" + NumberFormat.getCurrencyInstance(Locale.JAPAN).format(1234.5) + "|" + NumberFormat.getNumberInstance(Locale.GERMANY).format(1234.5) + "|" + NumberFormat.getPercentInstance(Locale.US).format(0.5) + "|" + new DecimalFormat("#,##0.00;(#)").format(-1234.5) + "|" + new DecimalFormat("0.###E0").format(12345.0) + "|" + NumberFormat.getIntegerInstance(Locale.US).parse("1,234") + "|" + NumberFormat.getCompactNumberInstance(Locale.US, NumberFormat.Style.SHORT).format(1_500_000) + "|" + new ChoiceFormat("1#one|2#two|3#many").format(2) + "|" + new DecimalFormat("0.00").getRoundingMode());
            case "text.messages" -> p("messages", () -> MessageFormat.format("{0} met {1} on {2,date,short} at {2,time,short}", "A", "B", new Date(0)) + "|" + MessageFormat.format("{0,number,#.##}", 3.14159) + "|" + new MessageFormat("{0}", Locale.JAPAN).format(new Object[] {1234.5}) + "|" + MessageFormat.format("{0,choice,0#none|1#one|1<made {0}}", 5));
            case "text.collator" -> p("collator", () -> Collator.getInstance(Locale.ENGLISH).compare("a", "B") + "|" + (Collator.getInstance(new Locale("tr", "TR")).compare("\u0131", "I") == 0) + "|" + Collator.getInstance(Locale.ENGLISH).getStrength() + "|" + (Collator.getInstance(Locale.ENGLISH).compare("\u00e9", "e") != 0) + "|" + Collator.PRIMARY + "|" + Collator.getInstance(Locale.FRANCE).compare("c", "\u00e7"));
            case "text.breakIterator" -> p("breakIterator", () -> {
                BreakIterator w = BreakIterator.getWordInstance(Locale.ENGLISH);
                w.setText("Hello world, again.");
                int n = 0;
                for (int s = w.first(), e = w.next(); e != BreakIterator.DONE; s = e, e = w.next()) if (!"Hello world, again.".substring(s, e).isBlank()) n++;
                BreakIterator s = BreakIterator.getSentenceInstance(Locale.ENGLISH);
                s.setText("One. Two! Three?");
                int sentences = 0;
                for (int b = s.first(), e = s.next(); e != BreakIterator.DONE; b = e, e = s.next()) sentences++;
                return n + "|" + sentences + "|" + (BreakIterator.getLineInstance() != null);
            });
            case "text.dates" -> p("dates", () -> DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT, Locale.US).format(new Date(0)) + "|" + DateFormat.getDateInstance(DateFormat.FULL, Locale.JAPAN).format(new Date(0)) + "|" + DateFormat.getTimeInstance(DateFormat.MEDIUM, Locale.US).format(new Date(0)) + "|" + (DateFormat.getAvailableLocales().length > 0) + "|" + new SimpleDateFormat("yyyy-MM-dd").parse("2024-02-29").getTime() + "|" + new SimpleDateFormat("MMM d", Locale.FRENCH).format(new Date(0)) + "|" + DateFormat.getInstance().isLenient());
            case "text.normalizer" -> p("normalizer", () -> Normalizer.isNormalized("\u00e9", Normalizer.Form.NFC) + "|" + Normalizer.normalize("é", Normalizer.Form.NFD).length() + "|" + Normalizer.normalize("ﬁ", Normalizer.Form.NFKC) + "|" + new Bidi("abc", Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).isLeftToRight() + "|" + new AttributedString("hello").getIterator().first() + "|" + (Collator.getInstance().getAvailableLocales().length > 0));
            case "regex.basic" -> p("regex", () -> Pattern.compile("[a-z]+").matcher("abc123def").results().map(m -> m.group()).collect(Collectors.joining(",")) + "|" + Pattern.compile("(\\d{2})-(\\d{2})").matcher("12-34").replaceAll("$2-$1") + "|" + Pattern.matches("\\d+", "123") + "|" + (Pattern.compile("(?<y>\\d{4})").matcher("y2024x").find() ? "y2024x".replaceAll("", "") : "") + "|" + Pattern.compile("(?<y>\\d{4})").matcher("y2024x").results().map(m -> m.group("y")).toList() + "|" + Pattern.compile("\\p{IsGreek}+").matcher("\u03b1\u03b2\u03b3").matches() + "|" + "a1b2".split("\\d").length + "|" + Pattern.compile("(?i)HELLO").matcher("hello").matches() + "|" + Pattern.compile("\\bfoo\\b").matcher("a foo b").find() + "|" + Pattern.compile("a(?=b)").matcher("ab").find() + "|" + Pattern.compile("(?<=a)b").matcher("ab").find() + "|" + Pattern.compile("a{2,3}").matcher("aaa").results().map(MatchResult::group).toList() + "|" + Pattern.CASE_INSENSITIVE + "|" + Pattern.compile("\\d+").splitAsStream("a1b22c").toList() + "|" + Pattern.compile("\\d+").matcher("a1b22c").results().count() + "|" + Pattern.compile("(x)\\1").matcher("xx").matches() + "|" + Pattern.compile("[\\p{L}\\p{N}]+").matcher("ab12!").results().map(m -> m.group()).toList() + "|" + (Pattern.compile("a").matcher("b").find() == false) + "|" + Pattern.compile("\\Qa.b\\E").matcher("a.b").matches() + "|" + (Pattern.compile("a").matcher("b").hitEnd() == false));
            case "regex.greedy" -> p("regexGreedy", () -> {
                String greedy = group("<(.*)>", "<a><b>", 1);
                String reluctant = group("<(.*?)>", "<a><b>", 1);
                boolean noMatch = !Pattern.compile("(a+)+b").matcher("a".repeat(80) + "c").find();
                boolean digits = Pattern.compile("\\d{1,3}(,\\d{3})*").matcher("1,234,567").matches();
                boolean verbose = Pattern.compile("(?x) a b # comment").matcher("ab").matches();
                boolean unicode = Pattern.compile("\\p{L}+", Pattern.UNICODE_CHARACTER_CLASS).matcher("\u00e9\u03bb").matches();
                boolean canon = Pattern.compile("\u00e9", Pattern.CANON_EQ).matcher("e\u0301").matches();
                return greedy + "|" + reluctant + "|" + noMatch + "|" + digits + "|" + verbose + "|" + unicode + "|" + canon;
            });
            case "math.big" -> p("big", () -> new BigInteger("12345678901234567890").multiply(new BigInteger("98765432109876543210")) + "|" + new BigInteger("2").pow(100).toString().length() + "|" + new BigInteger("10").divide(new BigInteger("3")) + "|" + new BigInteger("10").remainder(new BigInteger("3")) + "|" + new BigInteger("17").isProbablePrime(100) + "|" + new BigInteger("-5").abs() + "|" + new BigInteger("255").toString(16) + "|" + new BigInteger("10").gcd(new BigInteger("4")) + "|" + new BigInteger("7").modInverse(new BigInteger("11")) + "|" + new BigDecimal("1.23456").setScale(2, RoundingMode.HALF_UP) + "|" + new BigDecimal("1").divide(new BigDecimal("3"), MathContext.DECIMAL32) + "|" + new BigDecimal("0.1").add(new BigDecimal("0.2")) + "|" + new BigDecimal("10").divide(new BigDecimal("3"), 5, RoundingMode.DOWN) + "|" + new BigDecimal("2.5").setScale(0, RoundingMode.HALF_EVEN) + "|" + new BigDecimal("-1.5").setScale(0, RoundingMode.CEILING) + "|" + new BigDecimal("1E+3").toPlainString() + "|" + new BigDecimal("123.45").precision() + "|" + new BigDecimal("123.45").scale() + "|" + new BigInteger("64").sqrt() + "|" + new BigInteger("5").nextProbablePrime() + "|" + new BigDecimal("100").movePointLeft(2) + "|" + new BigDecimal("1.10").compareTo(new BigDecimal("1.1")) + "|" + new BigInteger("12").bitCount() + "|" + new BigInteger("12").testBit(2) + "|" + new BigInteger("12").setBit(0) + "|" + new BigDecimal("9.99").intValue());
            case "math.strict" -> p("strictMath", () -> StrictMath.sqrt(2) + "|" + StrictMath.IEEEremainder(5, 2) + "|" + StrictMath.cbrt(27) + "|" + StrictMath.log(StrictMath.E) + "|" + StrictMath.pow(2, 0.5) + "|" + StrictMath.atan(1) + "|" + Math.ulp(1.0) + "|" + Math.nextUp(1.0) + "|" + Math.copySign(2, -1) + "|" + Float.intBitsToFloat(Float.floatToIntBits(1.5f)) + "|" + Double.longBitsToDouble(0x3ff0000000000000L) + "|" + Math.scalb(1.0, 3) + "|" + Math.IEEEremainder(5, 2) + "|" + Math.toRadians(90) + "|" + Math.random() + "|" + Integer.sum(1, 2) + "|" + Math.floor(2.5) + "|" + Math.ceil(2.5) + "|" + Math.round(-2.5) + "|" + Math.abs(-7) + "|" + Math.max(1, 2.0));
            case "stream.collectors" -> p("collectors", () -> {
                List<String> words = List.of("apple", "banana", "avocado", "blueberry", "cherry");
                Map<Character, List<String>> byFirst = words.stream().collect(Collectors.groupingBy(s -> s.charAt(0)));
                Map<Character, Long> counts = words.stream().collect(Collectors.groupingBy(s -> s.charAt(0), Collectors.counting()));
                String joined = words.stream().collect(Collectors.joining("-", "[", "]"));
                Map<Boolean, List<String>> parts = words.stream().collect(Collectors.partitioningBy(s -> s.length() > 6));
                IntSummaryStatistics stats = words.stream().collect(Collectors.summarizingInt(String::length));
                double avg = words.stream().collect(Collectors.averagingInt(String::length));
                Map<String, Integer> toMap = words.stream().collect(Collectors.toMap(s -> s, String::length));
                String reduced = words.stream().reduce("", (x, y) -> y.length() > x.length() ? y : x);
                List<Integer> longest = Stream.of(words).flatMap(List::stream).map(String::length).sorted(Comparator.reverseOrder()).limit(2).toList();
                Map<Character, Set<String>> sets = words.stream().collect(Collectors.groupingBy(s -> s.charAt(0), Collectors.toSet()));
                String tee = words.stream().collect(Collectors.teeing(Collectors.joining(","), Collectors.counting(), (x, y) -> x + "/" + y));
                List<String> custom = words.stream().collect(Collector.of(ArrayList::new, ArrayList::add, (x, y) -> { x.addAll(y); return x; }));
                return byFirst.keySet() + "|" + counts + "|" + joined + "|" + parts.get(true).size() + "|" + stats.getMax() + "|" + avg + "|" + toMap.get("apple") + "|" + reduced + "|" + longest + "|" + sets.size() + "|" + tee.length() + "|" + custom.size();
            });
            case "stream.ops" -> p("ops", () -> Stream.iterate(1, n -> n < 6, n -> n + 1).toList() + "|" + Stream.generate(() -> "x").limit(3).toList() + "|" + IntStream.rangeClosed(1, 5).mapToObj(String::valueOf).toList() + "|" + Stream.of(1, 2, 3).takeWhile(n -> n < 3).toList() + "|" + Stream.of(1, 2, 3, 1).dropWhile(n -> n < 3).toList() + "|" + Stream.concat(Stream.of(1), Stream.of(2)).toList() + "|" + Stream.of(3, 1, 2).distinct().sorted().toList() + "|" + Stream.of(1, 2, 3).anyMatch(n -> n == 2) + "|" + Stream.of(1, 2, 3).allMatch(n -> n > 0) + "|" + Stream.of(1, 2, 3).noneMatch(n -> n > 2) + "|" + IntStream.range(0, 5).sum() + "|" + IntStream.range(0, 5).boxed().toList() + "|" + "abc".chars().mapToObj(c -> (char) c).toList() + "|" + LongStream.of(1, 2).sum() + "|" + DoubleStream.of(1.5, 2.5).average().getAsDouble() + "|" + Stream.of(1, 2).mapMulti((n, c) -> { c.accept(n); c.accept(n * 10); }).toList() + "|" + Stream.empty().count() + "|" + Optional.of(1).stream().toList() + "|" + Stream.of(List.of(1), List.of(2)).flatMap(List::stream).toList() + "|" + Stream.of(1, 2, 3).peek(x -> {}).count() + "|" + IntStream.of(1, 2, 3).summaryStatistics().getSum());
            case "stream.regex" -> p("streamRegex", () -> Pattern.compile("\\w+").splitAsStream("a b c").toList() + "|" + Pattern.compile("a").matcher("aaa").results().count() + "|" + new BufferedReader(new StringReader("x\ny\nz")).lines().toList() + "|" + Files.lines(Files.writeString(Path.of(System.getProperty("java.home"), "lines.txt"), "p\nq")).toList());
            case "stream.collectorOf" -> p("collectorOf", () -> {
                Collector<String, ?, String> c = Collector.of(StringBuilder::new, StringBuilder::append, StringBuilder::append, StringBuilder::toString);
                return Stream.of("a", "b").collect(c);
            });
            case "jul.logger" -> p("logger", () -> {
                Logger l = Logger.getLogger("probe.logger");
                l.setLevel(Level.ALL);
                Logger root = Logger.getLogger("");
                for (Handler h : root.getHandlers()) root.removeHandler(h);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                Handler h = new StreamHandler(bos, new SimpleFormatter());
                h.setLevel(Level.ALL);
                root.addHandler(h);
                l.warning("warned");
                l.fine("fine");
                h.flush();
                return bos.toString().replace('\n', '|').replaceAll("^\\S+\\s+", "") + "|" + Logger.getGlobal().getName() + "|" + (l.isLoggable(Level.INFO)) + "|" + Level.INFO.intValue();
            });
            case "jul.config" -> p("julConfig", () -> LogManager.getLogManager().getProperty("handlers") + "|" + (LogManager.getLogManager().getLogger("") != null) + "|" + Logger.getLogger("x").getParent().getName() + "|" + (new File(System.getProperty("java.home")).getName()));
            case "sql.driverManager" -> p("driverManager", () -> r(() -> java.sql.DriverManager.getConnection("jdbc:det:mem")) + "|" + (java.sql.DriverManager.getDrivers() != null) + "|" + java.sql.DriverManager.getLoginTimeout());
            case "prefs.user" -> p("prefs", () -> r(() -> { java.util.prefs.Preferences p = java.util.prefs.Preferences.userNodeForPackage(TextProbes.class); p.put("k", "v"); p.flush(); return p.get("k", null) + "|" + p.absolutePath(); }));
            case "mgmt.beans" -> p("mgmt", () -> r(() -> java.lang.management.ManagementFactory.getRuntimeMXBean().getName()) + "|" + r(() -> java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getInit()) + "|" + r(() -> java.lang.management.ManagementFactory.getOperatingSystemMXBean().getArch()) + "|" + r(() -> java.lang.management.ManagementFactory.getThreadMXBean().getThreadCount()) + "|" + r(() -> java.lang.management.ManagementFactory.getClassLoadingMXBean().getLoadedClassCount() > 0));
            case "imageio.png" -> p("imageio", () -> {
                BufferedImage img = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
                img.setRGB(1, 1, 0xFF0000);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                ImageIO.write(img, "png", bos);
                BufferedImage back = ImageIO.read(new ByteArrayInputStream(bos.toByteArray()));
                return (back.getRGB(1, 1) & 0xFFFFFF) + "|" + back.getWidth() + "|" + (bos.size() > 0) + "|" + Arrays.toString(ImageIO.getReaderFormatNames()).contains("png") + "|" + (ImageIO.getImageWritersByFormatName("jpeg").hasNext());
            });
            case "imageio.graphics" -> p("graphics", () -> {
                BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
                java.awt.Graphics2D g = img.createGraphics();
                g.setColor(java.awt.Color.RED);
                g.drawLine(0, 0, 7, 7);
                g.dispose();
                return Integer.toHexString(img.getRGB(3, 3)) + "|" + (java.awt.GraphicsEnvironment.isHeadless()) + "|" + java.awt.Font.decode(java.awt.Font.MONOSPACED).getSize() + "|" + java.awt.geom.Path2D.class.getSimpleName();
            });
            case "util.function" -> p("function", () -> {
                Function<Integer, Integer> f = x -> x + 1;
                BooleanSupplier yes = () -> true;
                BinaryOperator<String> max = BinaryOperator.maxBy(Comparator.naturalOrder());
                Predicate<String> notBlank = Predicate.not(String::isBlank);
                boolean equal = Predicate.isEqual("x").test("x");
                boolean blank = notBlank.test(" ");
                int composed = f.compose((Integer x) -> x * 2).apply(3);
                int identity = Function.<Integer>identity().apply(5);
                int unary = UnaryOperator.<Integer>identity().apply(9);
                return f.andThen(x -> x * 2).apply(3) + "|" + composed + "|" + identity + "|" + max.apply("a", "b") + "|" + equal + "|" + blank + "|" + unary + "|" + yes.getAsBoolean();
            });
            case "util.serviceLoader" -> p("serviceLoader", () -> r(() -> ServiceLoader.load(java.util.function.Function.class, TextProbes.class.getClassLoader()).stream().count()) + "|" + (ServiceLoader.load(Function.class).stream().findFirst().isPresent() ? "found" : "none") + "|" + Iterable.class);
            case "util.resourceBundle" -> p("resourceBundle", () -> r(() -> { ResourceBundle b = ResourceBundle.getBundle("i.messages", Locale.ENGLISH, TextProbes.class.getClassLoader()); return b.getString("greeting") + "|" + b.getLocale(); }) + "|" + r(() -> ResourceBundle.getBundle("no.such.bundle", Locale.ENGLISH, TextProbes.class.getClassLoader()).toString()));
            case "util.observer" -> p("observer", () -> { return (new java.util.Observable() { }).countObservers() + "|" + (new java.util.Observer() { public void update(java.util.Observable o, Object a) {} } != null); });
            case "util.currency" -> p("currency", () -> Currency.getInstance(Locale.JAPAN) + "|" + Currency.getInstance("EUR").getNumericCode() + "|" + (Currency.getAvailableCurrencies().size() > 0) + "|" + Currency.getInstance(Locale.US).getSymbol(Locale.US) + "|" + Currency.getInstance("GBP").getDefaultFractionDigits());
            case "util.uuid" -> p("uuid", () -> UUID.nameUUIDFromBytes("x".getBytes()).toString() + "|" + UUID.fromString("123e4567-e89b-12d3-a456-426614174000").version() + "|" + (UUID.randomUUID().version() == 4) + "|" + UUID.fromString("123e4567-e89b-12d3-a456-426614174000").getMostSignificantBits());
            default -> System.out.println("unknown probe " + a[0]);
        }
    }
}
