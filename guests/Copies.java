/** Copies many bytes one by one. */
class Copies {
    public static void main(String[] args) {
        byte[] from = new byte[200_000];
        byte[] to = new byte[from.length];
        for (int i = 0; i < from.length; i++) {
            to[i] = (byte) (from[i] + 1);
        }
        int n = 0;
        for (byte b : to) {
            n += b;
        }
        System.out.println(n);
    }
}
