import java.security.*; import java.util.*;
public class Digests { public static void main(String[] a) throws Exception {
  for (Provider p : Security.getProviders()) System.out.println(p + " " + p.size());
  for (String n : new String[]{"MD5","SHA-1","SHA","SHA-224","SHA-256","SHA-384","SHA-512","SHA3-256"}) { try { MessageDigest d = MessageDigest.getInstance(n);
    System.out.println(n + " " + d + " " + d.getDigestLength()); System.out.println(hex(d.digest())); d.update("hello".getBytes()); MessageDigest e = (MessageDigest) d.clone(); d.update((byte) 'x'); byte[] big = new byte[1000]; Arrays.fill(big, (byte) 7); d.update(big, 3, 900);
    d.update(java.nio.ByteBuffer.allocateDirect(70)); d.update(java.nio.ByteBuffer.allocate(70)); System.out.println(hex(d.digest())); System.out.println(hex(e.digest()) + " " + hex(e.digest("abc".getBytes()))); } catch (Exception e) { System.out.println(n + "! " + e); } }
  for (String n : new String[]{"HmacSHA256","HmacMD5","HmacSHA1","HmacSHA512"}) try { javax.crypto.Mac m = javax.crypto.Mac.getInstance(n); m.init(new javax.crypto.spec.SecretKeySpec("key".getBytes(), n)); m.update("hello ".getBytes()); m.update((byte) 'x'); System.out.println(n + " " + m.getProvider() + " " + hex(m.doFinal("end".getBytes())) + hex(m.doFinal())); javax.crypto.Mac c = (javax.crypto.Mac) m.clone(); } catch (Exception e) { System.out.println(n + "! " + e); }
  SecureRandom r = new SecureRandom(); System.out.println(r.getAlgorithm() + " " + r.getProvider() + " " + r.nextInt(1) + " " + r.generateSeed(5).length); r.setSeed(5); byte[] b = new byte[16]; r.nextBytes(b); System.out.println(!Arrays.equals(b, new byte[16]));
  System.out.println(SecureRandom.getInstance("SHA1PRNG").getProvider() + " " + UUID.randomUUID().version() + " " + UUID.nameUUIDFromBytes(new byte[]{1,2}) + " " + UUID.randomUUID().toString().length());
  List<Integer> l = new ArrayList<>(Arrays.asList(1,2,3)); Collections.shuffle(l, new Random(5)); System.out.println(l);
  }
  static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); } }
