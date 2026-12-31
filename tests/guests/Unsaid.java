/** What a NullPointerException says of what was null, with an option that can switch it off. */
public class Unsaid {
    int[] numbers;

    public static void main(String[] args) {
        try {
            System.out.println(new Unsaid().numbers.length);
        } catch (NullPointerException e) {
            System.out.println(e.getMessage());
        }
    }
}
