import java.lang.invoke.VarHandle;
/** VarHandle.fullFence between each of the four kinds of pair of plain accesses (and twice). */
public class Full {
    int x, y; static int sink;
    static int loadLoad(Full s) { int a = s.x; VarHandle.fullFence(); return a + s.y; }
    static void storeStore(Full s) { s.x = 1; VarHandle.fullFence(); s.y = 2; }
    static int loadStore(Full s) { int a = s.x; VarHandle.fullFence(); s.y = 2; return a; }
    static int storeLoad(Full s) { s.x = 1; VarHandle.fullFence(); return s.y; }
    public static void main(String[] args) { int k = 0; int n = Integer.parseInt(args[0]);
        for (int i = 0; i < n; i++) { Full s = new Full(); k += loadLoad(s) + loadStore(s) + storeLoad(s); storeStore(s); }
        sink = k; System.out.println("ran " + n); }
}
