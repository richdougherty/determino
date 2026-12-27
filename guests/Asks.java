/** Sends a question to machine 1 and prints the answer. */
public class Asks {
    public static void main(String[] args) {
        Net.send(1, 7, "are you there?");
        System.out.println("answer: " + Net.receive(8));
    }
}
