import java.security.*;

/** The JDK's own sources of random numbers. */
public class SeededRandom {
  public static void main(String[] a) throws Exception {
    SecureRandom r = SecureRandom.getInstance("SHA1PRNG"); r.setSeed(new byte[]{1,2,3}); System.out.println(r.nextInt()+" "+r.nextLong());
    System.out.println(new SecureRandom().generateSeed(8).length+" "+SecureRandom.getSeed(3).length);
    SecureRandom s=new SecureRandom(); s.setSeed(5); s.nextInt();
    System.out.println(s.getAlgorithm()+" "+s+" "+s.getProvider().getName());
    try { s.reseed(); System.out.println("reseeded"); } catch(Exception e){System.out.println(e);}
    System.out.println(java.util.UUID.randomUUID().version());
    SecureRandom t=SecureRandom.getInstanceStrong(); System.out.println(t.getAlgorithm());
    SecureRandom u=SecureRandom.getInstance("DRBG"); System.out.println(u+" "+u.nextInt(1));
  }
}
