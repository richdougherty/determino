package litmus;

import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.L_Result;

public class ListPublication {

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "1", expect = Expect.ACCEPTABLE, desc = "The whole list.")
    @Outcome(id = {"empty", "null", ".*Exception"}, expect = Expect.ACCEPTABLE_INTERESTING, desc = "The list without its contents.")
    @State
    public static class LazyFrom {
        Object shared;

        @Actor
        public void writer() {
            shared = Lists.lazyFrom();
        }

        @Actor
        public void reader(L_Result r) {
            r.r1 = Lists.look(shared);
        }
    }

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "1", expect = Expect.ACCEPTABLE, desc = "The whole list.")
    @Outcome(id = {"empty", "null", ".*Exception"}, expect = Expect.ACCEPTABLE_INTERESTING, desc = "The list without its contents.")
    @State
    public static class LazyCons {
        Object shared;

        @Actor
        public void writer() {
            shared = Lists.lazyCons();
        }

        @Actor
        public void reader(L_Result r) {
            r.r1 = Lists.look(shared);
        }
    }

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "1", expect = Expect.ACCEPTABLE, desc = "The whole list.")
    @Outcome(id = {"empty", "null", ".*Exception"}, expect = Expect.FORBIDDEN, desc = "The list without its contents.")
    @State
    public static class PlainList {
        Object shared;

        @Actor
        public void writer() {
            shared = Lists.list();
        }

        @Actor
        public void reader(L_Result r) {
            r.r1 = Lists.look(shared);
        }
    }
}
