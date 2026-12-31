import clojure.java.api.Clojure;
import clojure.lang.IFn;

public class ClojureAsync {
    public static void main(String[] a) {
        IFn eval = Clojure.var("clojure.core", "load-string");
        System.out.println(eval.invoke("""
                (require '[clojure.core.async :as a])
                (let [c (a/chan 3) o (a/chan)]
                  (a/go-loop [n 0] (if-let [v (a/<! c)] (recur (+ n v)) (a/>! o n)))
                  (doseq [i (range 50)] (a/>!! c i))
                  (a/close! c)
                  (let [s (a/<!! o) t (a/timeout 50) [v p] (a/alts!! [(a/chan) t])
                        r (a/<!! (a/into [] (a/pipe (a/to-chan! [3 1 2]) (a/chan 1 (map inc)))))]
                    (str s " " (nil? v) (= p t) " " r)))
                """));
        System.out.println(eval.invoke("(let [a (agent 0)] (dotimes [_ 10] (send a inc)) (await a) (let [r (ref 1)] (dosync (alter r + @a)) [@a @r @(future (* 6 7))]))"));
        System.exit(0);
    }
}
