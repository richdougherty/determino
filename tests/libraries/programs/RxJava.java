import io.reactivex.rxjava3.core.*; import io.reactivex.rxjava3.schedulers.Schedulers; import java.util.concurrent.TimeUnit;
public class RxJava {
    public static void main(String[] a) {
        System.out.println(Observable.range(1, 5).map(i -> i * i).toList().blockingGet()); System.out.println(Flowable.range(1, 100).observeOn(Schedulers.computation()).reduce(0, Integer::sum).blockingGet());
        System.out.println(Flowable.just(1, 2, 3).flatMap(i -> Flowable.just(i).subscribeOn(Schedulers.io())).toSortedList().blockingGet()); System.out.println(Single.timer(20, TimeUnit.MILLISECONDS).blockingGet() + " " + Observable.<Integer>error(new RuntimeException("x")).onErrorReturnItem(9).blockingFirst()); Schedulers.shutdown();
    }
}
