package nz.rd.determino.internal.sandbox;

/**
 * Whether a thread has stack enough to leave a monitor again, asked before it takes it. The program's handler that leaves a
 * {@code synchronized} block covers itself, as javac makes it: where determino's code for the exit overflows the stack, the
 * exit is tried again at the same depth, for ever. (On the JVM an exit takes no stack.)
 */
final class StackRoom {
    private StackRoom() {}

    /**
     * About a kilobyte each. With 4 some recursions still didn't come back while the JVM interpreted the exit; with 8 none of
     * those tried. Each costs some 25 ns, where a run takes a lock in 2 to 3 microseconds.
     */
    private static final int FRAMES = 8;

    /** Goes some kilobytes deeper and back: a StackOverflowError here comes before anything is changed. */
    static void toLeaveAMonitor() {
        down(
                FRAMES,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    /** So many arguments that a call takes the stack whether it is compiled or not. */
    private static long down(
            int left,
            long a0, long a1, long a2, long a3, long a4, long a5, long a6, long a7, long a8, long a9, long a10,
            long a11, long a12, long a13, long a14, long a15, long a16, long a17, long a18, long a19, long a20,
            long a21, long a22, long a23, long a24, long a25, long a26, long a27, long a28, long a29, long a30,
            long a31, long a32, long a33, long a34, long a35, long a36, long a37, long a38, long a39, long a40,
            long a41, long a42, long a43, long a44, long a45, long a46, long a47, long a48, long a49, long a50,
            long a51, long a52, long a53, long a54, long a55, long a56, long a57, long a58, long a59, long a60,
            long a61, long a62, long a63, long a64, long a65, long a66, long a67, long a68, long a69, long a70,
            long a71, long a72, long a73, long a74, long a75, long a76, long a77, long a78, long a79, long a80,
            long a81, long a82, long a83, long a84, long a85, long a86, long a87, long a88, long a89, long a90,
            long a91, long a92, long a93, long a94, long a95, long a96, long a97, long a98, long a99, long a100,
            long a101, long a102, long a103, long a104, long a105, long a106, long a107, long a108, long a109,
            long a110, long a111, long a112, long a113, long a114, long a115, long a116, long a117, long a118,
            long a119) {
        return left == 0
                ? a0
                : a1
                        + down(
                                left - 1,
                                a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13, a14, a15, a16, a17, a18, a19,
                                a20, a21, a22, a23, a24, a25, a26, a27, a28, a29, a30, a31, a32, a33, a34, a35, a36,
                                a37, a38, a39, a40, a41, a42, a43, a44, a45, a46, a47, a48, a49, a50, a51, a52, a53,
                                a54, a55, a56, a57, a58, a59, a60, a61, a62, a63, a64, a65, a66, a67, a68, a69, a70,
                                a71, a72, a73, a74, a75, a76, a77, a78, a79, a80, a81, a82, a83, a84, a85, a86, a87,
                                a88, a89, a90, a91, a92, a93, a94, a95, a96, a97, a98, a99, a100, a101, a102, a103,
                                a104, a105, a106, a107, a108, a109, a110, a111, a112, a113, a114, a115, a116, a117,
                                a118, a119, a0);
    }
}
