import io.netty.buffer.*; import java.nio.charset.StandardCharsets;
public class NettyBuffers {
    static String use(ByteBufAllocator al, boolean direct) {
        ByteBuf b = direct ? al.directBuffer(16) : al.heapBuffer(16); b.writeInt(7).writeLongLE(-2).writeCharSequence("text", StandardCharsets.UTF_8); ByteBuf s = b.retainedSlice(12, 4);
        String r = b.readInt() + " " + b.readLongLE() + " " + s.toString(StandardCharsets.UTF_8) + " " + ByteBufUtil.hexDump(b) + " " + b.refCnt(); s.release(); return r + " " + b.release() + " " + b.refCnt();
    }
    public static void main(String[] a) {
        System.out.println(use(UnpooledByteBufAllocator.DEFAULT, false)); System.out.println(use(UnpooledByteBufAllocator.DEFAULT, true)); System.out.println(use(PooledByteBufAllocator.DEFAULT, false)); System.out.println(use(PooledByteBufAllocator.DEFAULT, true));
        CompositeByteBuf c = Unpooled.compositeBuffer().addComponents(true, Unpooled.copiedBuffer("ab", StandardCharsets.US_ASCII), Unpooled.copiedBuffer("cd", StandardCharsets.US_ASCII)); System.out.println(c.toString(StandardCharsets.US_ASCII));
    }
}
