package programs.bytecodes;

/**
 * Arrays of every kind (JVMS 6.5: newarray, anewarray, multianewarray, arraylength, and for each kind of element
 * its load and store: baload, caload, saload, iaload, laload, faload, daload, aaload and the stores). A byte and a
 * boolean share baload and bastore; a store cuts the int down to the element; a store into an array of references
 * looks at the array's own class.
 */
public final class Arrays {
    static class Animal {}
    static class Dog extends Animal {}
    static class Cat extends Animal {}

    static int id(int x) { return x; }

    public static String beginAtNought() {
        boolean[] z = new boolean[1];
        byte[] b = new byte[1];
        char[] c = new char[1];
        short[] s = new short[1];
        int[] i = new int[1];
        long[] l = new long[1];
        float[] f = new float[1];
        double[] d = new double[1];
        Object[] o = new Object[1];
        return z[0] + "," + b[0] + "," + (int) c[0] + "," + s[0] + "," + i[0] + "," + l[0] + "," + f[0] + "," + d[0] + "," + o[0];
    }

    public static String lengths() {
        return new int[0].length + "," + new long[id(3)].length + "," + new Object[id(7)].length + "," + new boolean[id(1)].length + "," + new double[2][5].length + ","
                + new double[2][5][0][1].length;
    }

    public static String storesCutDownToTheElement() {
        byte[] b = new byte[3];
        char[] c = new char[3];
        short[] s = new short[3];
        b[0] = (byte) id(200);
        b[1] = (byte) id(-129);
        b[2] = (byte) id(127);
        c[0] = (char) id(-1);
        c[1] = (char) id(65601);
        c[2] = (char) id(65);
        s[0] = (short) id(40000);
        s[1] = (short) id(-32769);
        s[2] = (short) id(-1);
        return b[0] + "," + b[1] + "," + b[2] + "," + (int) c[0] + "," + (int) c[1] + "," + (int) c[2] + "," + s[0] + "," + s[1] + "," + s[2];
    }

    public static String truthsAndBytes() {
        boolean[] z = new boolean[2];
        byte[] b = new byte[2];
        z[1] = id(1) == 1;
        b[1] = (byte) id(-1);
        return z[0] + "," + z[1] + "," + b[0] + "," + b[1] + "," + (z[1] ? 1 : 0);
    }

    public static String longsFloatsAndDoubles() {
        long[] l = {1L << 40, -1, Long.MIN_VALUE};
        float[] f = {1.5f, -0f, Float.NaN};
        double[] d = {1e300, -0.0, Double.MIN_VALUE};
        l[1] = l[0] + l[2];
        f[0] = f[0] * 2;
        d[0] = d[0] * 10;
        return l[0] + "," + l[1] + "," + l[2] + "," + f[0] + "," + f[1] + "," + f[2] + "," + d[0] + "," + d[1] + "," + d[2];
    }

    public static String ofReferences() {
        Animal[] a = new Animal[3];
        Dog dog = new Dog();
        a[0] = dog;
        a[2] = new Cat();
        String[] words = {"a", "b", null};
        return (a[0] == dog) + "," + (a[1] == null) + "," + (a[2] instanceof Cat) + "," + words[0] + words[1] + words[2];
    }

    public static String initialized() {
        int[] a = {1, 2, 3, 4, 5, 6, 7};
        char[] c = {'x', 'y'};
        int sum = 0;
        for (int x : a) {
            sum += x;
        }
        return sum + "," + c[0] + c[1] + "," + a.length;
    }

    static String at(int[] a, int i) {
        try {
            return "" + a[i];
        } catch (ArrayIndexOutOfBoundsException e) {
            return "out";
        } catch (NullPointerException e) {
            return "null";
        }
    }

    static String put(long[] a, int i) {
        try {
            a[i] = 1;
            return "stored";
        } catch (ArrayIndexOutOfBoundsException e) {
            return "out";
        } catch (NullPointerException e) {
            return "null";
        }
    }

    public static String outOfBounds() {
        int[] a = {5, 6};
        long[] l = new long[2];
        return at(a, 0) + "," + at(a, 1) + "," + at(a, 2) + "," + at(a, -1) + "," + at(a, Integer.MIN_VALUE) + "," + at(new int[0], 0) + "," + at(null, 0) + ";" + put(l, 1) + ","
                + put(l, 2) + "," + put(l, -1) + "," + put(null, 0);
    }

    public static String outOfBoundsSaysWhere() {
        try {
            int[] a = new int[3];
            return "" + a[id(5)];
        } catch (ArrayIndexOutOfBoundsException e) {
            return e.getMessage();
        }
    }

    static String sized(int n) {
        try {
            return "" + new int[n].length;
        } catch (NegativeArraySizeException e) {
            return "negative: " + e.getMessage();
        }
    }

    static String sizedOfReferences(int n) {
        try {
            return "" + new Object[n].length;
        } catch (NegativeArraySizeException e) {
            return "negative";
        }
    }

    public static String negativeSizes() {
        return sized(0) + "," + sized(-1) + "," + sized(Integer.MIN_VALUE) + "," + sizedOfReferences(-5) + "," + sizedOfReferences(2);
    }

    static String lengthOf(int[] a) {
        try {
            return "" + a.length;
        } catch (NullPointerException e) {
            return "null";
        }
    }

    public static String lengthOfNull() {
        return lengthOf(new int[4]) + "," + lengthOf(null);
    }

    static String store(Object[] into, Object what) {
        try {
            into[0] = what;
            return "stored";
        } catch (ArrayStoreException e) {
            return "refused";
        }
    }

    public static String storesLookAtTheArraysOwnClass() {
        Animal[] animals = new Animal[1];
        Animal[] dogs = new Dog[1];
        Object[] objects = new Object[1];
        Object[] arrays = new int[1][];
        return store(animals, new Dog()) + "," + store(dogs, new Dog()) + "," + store(dogs, new Cat()) + "," + store(dogs, new Animal()) + "," + store(dogs, null) + ","
                + store(objects, new int[0]) + "," + store(arrays, new int[2]) + "," + store(arrays, new long[2]) + "," + store(arrays, new Dog());
    }

    public static String storeRefusedSaysWhat() {
        Object[] dogs = new Dog[1];
        try {
            dogs[0] = new Cat();
            return "stored";
        } catch (ArrayStoreException e) {
            return e.getMessage();
        }
    }

    public static String ofManyDimensions() {
        int[][] grid = new int[3][4];
        grid[2][3] = 7;
        grid[0][0] = 1;
        long[][][] cube = new long[2][3][4];
        cube[1][2][3] = 1L << 40;
        String[][] words = new String[2][2];
        words[1][0] = "w";
        return grid.length + "," + grid[0].length + "," + grid[2][3] + "," + grid[1][1] + "," + cube[1][2].length + "," + cube[1][2][3] + "," + cube[0][0][0] + "," + words[1][0]
                + words[0][0] + "," + (grid[0] == grid[1]) + "," + (grid[1] == grid[1]);
    }

    public static String someDimensionsLeftOpen() {
        int[][] ragged = new int[3][];
        ragged[1] = new int[5];
        int[][][] deep = new int[2][3][];
        return ragged.length + "," + (ragged[0] == null) + "," + ragged[1].length + "," + deep[1].length + "," + (deep[1][2] == null);
    }

    static String grid(int a, int b, int c) {
        try {
            int[][][] g = new int[a][b][c];
            return g.length + (a > 0 ? "x" + g[0].length + (b > 0 ? "x" + g[0][0].length : "") : "");
        } catch (NegativeArraySizeException e) {
            return "negative";
        }
    }

    public static String dimensionsOfNoughtAndBelow() {
        // JVMS multianewarray: every count is looked at first, also behind a nought.
        return grid(2, 0, 5) + "," + grid(0, 3, 3) + "," + grid(2, 3, -1) + "," + grid(0, -1, 3) + "," + grid(-1, 0, 0) + "," + grid(0, 0, -1) + "," + grid(1, 1, 1);
    }

    public static String arraysAreObjects() {
        int[] a = new int[2];
        Object o = a;
        int[][] nested = {a, a};
        Object[] asObjects = nested;
        return (o == a) + "," + (asObjects[0] == a) + "," + (nested[0] == nested[1]) + "," + (o instanceof int[]) + "," + asObjects.length;
    }

    public static String copiedByClone() {
        int[] a = {1, 2, 3};
        int[] b = a.clone();
        b[0] = 9;
        return a[0] + "," + b[0] + "," + b.length + "," + (a == b);
    }

    private Arrays() {}
}
