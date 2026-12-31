import io.smallrye.mutiny.*; import io.smallrye.mutiny.infrastructure.Infrastructure; import java.time.Duration; import java.util.concurrent.atomic.*;
public class Mutinies {
    public static void main(String[] a) {
        System.out.println(Multi.createFrom().range(1, 6).onItem().transformToUniAndConcatenate(i -> Uni.createFrom().item(i * i).onItem().delayIt().by(Duration.ofMillis(5))).collect().asList().await().indefinitely()); AtomicInteger n = new AtomicInteger();
        System.out.println(Uni.createFrom().item(() -> { if (n.incrementAndGet() < 3) throw new IllegalStateException("no"); return "after " + n; }).onFailure().retry().withBackOff(Duration.ofMillis(10)).atMost(5).await().indefinitely()); System.out.println(Uni.createFrom().nothing().ifNoItem().after(Duration.ofMillis(20)).recoverWithItem("late").await().indefinitely());
        System.out.println(Uni.combine().all().unis(Uni.createFrom().item("x").emitOn(Infrastructure.getDefaultExecutor()), Uni.createFrom().item(2).runSubscriptionOn(Infrastructure.getDefaultExecutor())).asTuple().await().indefinitely()); System.out.println(Multi.createFrom().ticks().every(Duration.ofMillis(5)).select().first(4).collect().last().await().indefinitely()); System.exit(0);
    }
}
