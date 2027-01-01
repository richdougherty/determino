/** Arrays with far more elements than anybody stored to. */
class Vast {
    static final Object LAST = new Object();
    static long[] numbers;
    static Object[] objects;

    public static void main(String[] args) {
        numbers = new long[2_000_000_000];
        objects = new Object[2_000_000_000];
        numbers[1_999_999_999] = 42;
        objects[1_999_999_999] = LAST;
        System.out.println(numbers.length);
    }
}
