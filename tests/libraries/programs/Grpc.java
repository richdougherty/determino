import io.grpc.*;
import io.grpc.inprocess.*;
import io.grpc.stub.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** A call within the process, with a marshaller of our own. */
public class Grpc {
    static final MethodDescriptor.Marshaller<String> TEXT = new MethodDescriptor.Marshaller<>() {
        @Override public InputStream stream(String s) { return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8)); }
        @Override public String parse(InputStream i) { try { return new String(i.readAllBytes(), StandardCharsets.UTF_8); } catch (IOException e) { throw new UncheckedIOException(e); } }
    };

    static MethodDescriptor<String, String> method(String n, MethodDescriptor.MethodType t) {
        return MethodDescriptor.newBuilder(TEXT, TEXT).setFullMethodName("s/" + n).setType(t).build();
    }

    public static void main(String[] a) throws Exception {
        var one = method("one", MethodDescriptor.MethodType.UNARY);
        var many = method("many", MethodDescriptor.MethodType.SERVER_STREAMING);
        Server s = InProcessServerBuilder.forName("x").addService(ServerServiceDefinition.builder("s")
                .addMethod(one, ServerCalls.asyncUnaryCall((q, o) -> {
                    if (q.equals("bad")) { o.onError(Status.INVALID_ARGUMENT.withDescription("no").asRuntimeException()); return; }
                    o.onNext("hello " + q); o.onCompleted();
                }))
                .addMethod(many, ServerCalls.asyncServerStreamingCall((q, o) -> { for (int i = 0; i < 3; i++) o.onNext(q + i); o.onCompleted(); })).build()).build().start();
        ManagedChannel c = InProcessChannelBuilder.forName("x").build();
        System.out.println(ClientCalls.blockingUnaryCall(c, one, CallOptions.DEFAULT, "you"));
        ClientCalls.blockingServerStreamingCall(c, many, CallOptions.DEFAULT, "n").forEachRemaining(System.out::println);
        try { ClientCalls.blockingUnaryCall(c, one, CallOptions.DEFAULT, "bad"); } catch (StatusRuntimeException e) { System.out.println(e.getStatus()); }
        c.shutdownNow();
        s.shutdownNow().awaitTermination();
        System.exit(0);
    }
}
