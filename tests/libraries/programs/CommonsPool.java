import org.apache.commons.pool2.*; import org.apache.commons.pool2.impl.*;
public class CommonsPool {
    public static void main(String[] a) throws Exception {
        int[] made = {0}; GenericObjectPool<StringBuilder> p = new GenericObjectPool<>(new BasePooledObjectFactory<StringBuilder>() { public StringBuilder create() { made[0]++; return new StringBuilder(); } public PooledObject<StringBuilder> wrap(StringBuilder b) { return new DefaultPooledObject<>(b); } }); p.setMaxTotal(1); p.setMaxWait(java.time.Duration.ofMillis(30));
        StringBuilder b = p.borrowObject(); try { p.borrowObject(); } catch (java.util.NoSuchElementException e) { System.out.println("none left"); } p.returnObject(b); System.out.println((p.borrowObject() == b) + " " + made[0] + " " + p.getNumActive()); p.close();
    }
}
