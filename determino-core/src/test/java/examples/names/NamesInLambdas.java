package examples.names;

import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Lambdas and method references that name copied JDK classes: a copy as the interface, as a captured value and as a
 * parameter, and a copy's own lambdas (CopyOnWriteArrayList.removeAll); a proxy of a copied interface, and a method handle as one; and the stack
 * of a thread waiting in copies.
 */
public class NamesInLambdas {
    public static void main(String[] args) throws Exception {
        Callable<String> call = () -> "called";
        System.out.println(call.call());
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
        map.put("a", "b");
        Supplier<Integer> size = () -> map.size();
        Function<ConcurrentHashMap<String, String>, Integer> sizeOf = ConcurrentHashMap::size;
        System.out.println(size.get() + " " + sizeOf.apply(map));
        CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>(List.of(1, 2, 3));
        list.removeAll(List.of(2));
        System.out.println(list);
        System.out.println(call.getClass().getInterfaces()[0].getName());
        Callable<?> proxy = (Callable<?>) Proxy.newProxyInstance(
                NamesInLambdas.class.getClassLoader(), new Class<?>[] {Callable.class}, (p, m, a) -> "proxied");
        System.out.println(proxy.call());
        Callable<?> handle = MethodHandleProxies.asInterfaceInstance(
                Callable.class, MethodHandles.constant(Object.class, "handled"));
        System.out.println(handle.call() + " " + MethodHandleProxies.isWrapperInstance(handle));
        CountDownLatch latch = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            try {
                latch.await();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });
        waiter.start();
        while (waiter.getState() != Thread.State.WAITING) {
            Thread.sleep(1);
        }
        StackTraceElement[] stack = waiter.getStackTrace();
        System.out.println(stack[0].getClassName() + " " + stack[stack.length - 1].getClassName());
        latch.countDown();
        waiter.join();
    }
}
