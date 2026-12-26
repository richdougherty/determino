import java.lang.invoke.VarHandle;

/** Two plain stores to one field with a fence and another access between them. The first store may not be left out: another thread can have seen it by the fence's order. */
public class FenceStores {
    int a, b, c;
    static int sink;

    static int overFullFence(FenceStores s) { s.c = 5; s.a = 1; VarHandle.fullFence(); int r = s.b; s.a = 2; return r; }
    static void overReleaseFence(FenceStores s) { s.c = 5; s.a = 1; VarHandle.releaseFence(); s.b = 1; s.a = 2; }
    static void overStoreStoreFence(FenceStores s) { s.c = 5; s.a = 1; VarHandle.storeStoreFence(); s.b = 1; s.a = 2; }
    static int once(FenceStores s) { s.c = 5; s.a = 1; VarHandle.fullFence(); return s.b; }

    public static void main(String[] args) {
        int n = Integer.parseInt(args[0]);
        for (int i = 0; i < n; i++) {
            FenceStores s = new FenceStores();
            sink += overFullFence(s) + once(s);
            overReleaseFence(s);
            overStoreStoreFence(s);
        }
        System.out.println("ran " + n);
    }
}
