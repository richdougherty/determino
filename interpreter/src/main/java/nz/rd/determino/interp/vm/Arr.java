package nz.rd.determino.interp.vm;

/** An array. Elements are kept in the host's array of the same type; int-like values are Integers above this class. */
public final class Arr extends Ref {
    public final Object data;
    public final int length;

    Arr(Klass klass, long id, int length) {
        super(klass, id);
        this.length = length;
        this.data = switch (klass.name.charAt(1)) {
            case 'Z', 'B' -> new byte[length];
            case 'C' -> new char[length];
            case 'S' -> new short[length];
            case 'I' -> new int[length];
            case 'J' -> new long[length];
            case 'F' -> new float[length];
            case 'D' -> new double[length];
            default -> new Object[length];
        };
    }

    @Override
    public Object peek(int i) {
        Ledger.touched(this, i, false);
        return switch (data) {
            case byte[] a -> (int) a[i];
            case char[] a -> (int) a[i];
            case short[] a -> (int) a[i];
            case int[] a -> a[i];
            case long[] a -> a[i];
            case float[] a -> a[i];
            case double[] a -> a[i];
            default -> ((Object[]) data)[i];
        };
    }

    @Override
    public void poke(int i, Object v) {
        Ledger.touched(this, i, true);
        switch (data) {
            case byte[] a -> a[i] = (byte) (klass.name.charAt(1) == 'Z' ? ((Integer) v) & 1 : ((Integer) v).intValue());
            case char[] a -> a[i] = (char) ((Integer) v).intValue();
            case short[] a -> a[i] = (short) ((Integer) v).intValue();
            case int[] a -> a[i] = (Integer) v;
            case long[] a -> a[i] = (Long) v;
            case float[] a -> a[i] = (Float) v;
            case double[] a -> a[i] = (Double) v;
            default -> ((Object[]) data)[i] = v;
        }
    }

    @Override
    public String toString() {
        return klass.name + "@" + Long.toHexString(id) + "[" + length + "]";
    }
}
