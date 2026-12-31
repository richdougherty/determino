import reactor.core.publisher.*; import reactor.core.scheduler.Schedulers; import java.time.Duration;
public class Reactor {
    public static void main(String[] a) {
        System.out.println(Flux.range(1, 5).map(i -> i * i).filter(i -> i % 2 == 1).collectList().block()); System.out.println(Flux.range(1, 100).parallel(2).runOn(Schedulers.parallel()).map(i -> i * 2).sequential().reduce(Integer::sum).block());
        System.out.println(Flux.just("a", "b").zipWith(Flux.just(1, 2), (s, i) -> s + i).publishOn(Schedulers.boundedElastic()).collectList().block()); System.out.println(Mono.error(new IllegalStateException("x")).onErrorReturn("saved").block() + " " + Mono.delay(Duration.ofMillis(20)).block()); Schedulers.shutdownNow();
    }
}
