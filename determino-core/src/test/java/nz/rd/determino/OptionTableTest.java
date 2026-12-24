package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.litmus.Litmus;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link Option}'s table, row by row, as it was before its rows were built by named steps: every column, what each
 * model accepts, and what setting each option by name does to {@link Sandbox#describe()}. A change to a row shows here.
 * (The columns' texts changed once, when Level became {@link Option.Phase} and MatchedAgainst became
 * {@link Option.Matched}: SETTINGS is RUN, PROGRAM is REWRITE, and a row without a scope is matched against RUN.) The
 * four treatment rows came later, first in the table. The implies column came later still ({@link Option#implies}),
 * with it preciseGc's {@code gc(0.0)} and shortLivedLocals' {@code preciseGc}, implied, went from describe(). Then
 * the one grammar, {@code name(scope)=value}, replaced describe()'s call form.
 */
class OptionTableTest {
    @Test
    void everyRowIsAsBeforeTheTableWasRebuilt() {
        assertEquals(EXPECTED, String.join("\n", rows()));
    }

    static List<String> rows() {
        List<String> rows = new ArrayList<>();
        for (Option w : Option.values()) {
            StringBuilder r = new StringBuilder();
            r.append(w.text()).append(' ').append(w.kind()).append(' ').append(w.phase()).append(' ');
            r.append(w.cost()).append(" onOff=").append(w.onOff()).append(" code=").append(w.codeScoped());
            r.append(" rooted=").append(w.rooted()).append(" against=").append(w.matched());
            r.append(" requires=").append(w.requires());
            if (!w.implies().isEmpty()) { // A column added since: only where a row has it.
                r.append(" implies=").append(w.implies());
            }
            r.append(" accepts=");
            for (MemoryModel m : MemoryModel.values()) {
                r.append(w.accepts(m) ? m.name().charAt(0) + "" + m.ordinal() : "-");
            }
            if (w.onOff() || w.rooted()) {
                for (Edition a : List.of(Edition.E2026_12_MINIMAL, Edition.E2026_12_TYPICAL)) {
                    Scenario s = Scenario.of(Litmus.class, "MP").edition(a).memoryModel(MemoryModel.JMM);
                    r.append(" | on: ").append(Option.with(s, w.text()).describe());
                    r.append(" | off: ").append(Option.without(s, w.text()).describe());
                    if (w.matched() != Option.Matched.RUN && (w.codeScoped() || w.rooted())) {
                        r.append(" | scope: ").append(Option.with(s, w.text() + "(com.acme.**)=false").describe());
                    }
                }
            }
            rows.add(r.toString());
        }
        return rows;
    }

    private static final String EXPECTED =
            """
            state NARROWING REWRITE UNKNOWN onOff=false code=false rooted=false against=CLASS requires=null accepts=S0X1A2J3A4P5
            steps NARROWING REWRITE UNKNOWN onOff=false code=false rooted=false against=CLASS requires=null accepts=S0X1A2J3A4P5
            ordering NARROWING REWRITE UNKNOWN onOff=false code=false rooted=false against=CLASS requires=null accepts=S0X1A2J3A4P5
            concurrentUse NARROWING REWRITE UNKNOWN onOff=false code=false rooted=false against=CLASS requires=null accepts=S0X1A2J3A4P5
            memoryModel NARROWING REWRITE CHEAP onOff=false code=false rooted=false against=DECLARING_CLASS requires=null accepts=S0X1A2J3A4P5
            loadBuffering WIDENING RUN DOUBLES_RUNS onOff=true code=true rooted=false against=CODE requires=null accepts=--A2J3A4P5 | on: JMM 2026-12-minimal loadBuffering | off: JMM 2026-12-minimal | scope: JMM 2026-12-minimal loadBuffering(com.acme.**)=false | on: JMM 2026-12-typical | off: JMM 2026-12-typical loadBuffering=false | scope: JMM 2026-12-typical loadBuffering(com.acme.**)=false
            incoherentPlainReads WIDENING RUN UNKNOWN onOff=true code=false rooted=false against=RUN requires=null accepts=---J3-- | on: JMM 2026-12-minimal incoherentPlainReads | off: JMM 2026-12-minimal | on: JMM 2026-12-typical incoherentPlainReads | off: JMM 2026-12-typical
            pendingLoads WIDENING REWRITE UNKNOWN onOff=false code=false rooted=true against=CODE requires=null accepts=--A2J3A4P5 | on: JMM 2026-12-minimal pendingLoads | off: JMM 2026-12-minimal | scope: JMM 2026-12-minimal pendingLoads(com.acme.**)=false | on: JMM 2026-12-typical pendingLoads | off: JMM 2026-12-typical | scope: JMM 2026-12-typical pendingLoads(com.acme.**)=false
            compilerReorderings WIDENING RUN UNKNOWN onOff=true code=true rooted=false against=CODE requires=null accepts=-X1A2J3A4P5 | on: JMM 2026-12-minimal compilerReorderings | off: JMM 2026-12-minimal | scope: JMM 2026-12-minimal compilerReorderings(com.acme.**)=false | on: JMM 2026-12-typical | off: JMM 2026-12-typical compilerReorderings=false | scope: JMM 2026-12-typical compilerReorderings(com.acme.**)=false
            hoistedReads WIDENING RUN UNKNOWN onOff=true code=true rooted=false against=CODE requires=null accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal hoistedReads | off: JMM 2026-12-minimal | scope: JMM 2026-12-minimal hoistedReads(com.acme.**)=false | on: JMM 2026-12-typical | off: JMM 2026-12-typical hoistedReads=false | scope: JMM 2026-12-typical hoistedReads(com.acme.**)=false
            storeScheduling WIDENING RUN UNKNOWN onOff=true code=true rooted=false against=CODE requires=compilerReorderings accepts=------ | on: JMM 2026-12-minimal storeScheduling | off: JMM 2026-12-minimal | scope: JMM 2026-12-minimal storeScheduling(com.acme.**)=false | on: JMM 2026-12-typical storeScheduling | off: JMM 2026-12-typical | scope: JMM 2026-12-typical storeScheduling(com.acme.**)=false
            loadScheduling WIDENING RUN UNKNOWN onOff=true code=true rooted=false against=CODE requires=compilerReorderings accepts=------ | on: JMM 2026-12-minimal loadScheduling | off: JMM 2026-12-minimal | scope: JMM 2026-12-minimal loadScheduling(com.acme.**)=false | on: JMM 2026-12-typical loadScheduling | off: JMM 2026-12-typical | scope: JMM 2026-12-typical loadScheduling(com.acme.**)=false
            lockElision WIDENING RUN UNKNOWN onOff=true code=true rooted=false against=CODE requires=compilerReorderings accepts=------ | on: JMM 2026-12-minimal lockElision | off: JMM 2026-12-minimal | scope: JMM 2026-12-minimal lockElision(com.acme.**)=false | on: JMM 2026-12-typical | off: JMM 2026-12-typical lockElision=false | scope: JMM 2026-12-typical lockElision(com.acme.**)=false
            lockCoarsening WIDENING RUN UNKNOWN onOff=true code=true rooted=false against=CODE requires=compilerReorderings accepts=------ | on: JMM 2026-12-minimal lockCoarsening | off: JMM 2026-12-minimal | scope: JMM 2026-12-minimal lockCoarsening(com.acme.**)=false | on: JMM 2026-12-typical | off: JMM 2026-12-typical lockCoarsening=false | scope: JMM 2026-12-typical lockCoarsening(com.acme.**)=false
            wordTearing WIDENING RUN UNKNOWN onOff=true code=false rooted=false against=RUN requires=null accepts=S0--J3A4- | on: JMM 2026-12-minimal wordTearing | off: JMM 2026-12-minimal | on: JMM 2026-12-typical wordTearing | off: JMM 2026-12-typical
            unalignedTearing WIDENING RUN UNKNOWN onOff=true code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal unalignedTearing | off: JMM 2026-12-minimal | on: JMM 2026-12-typical | off: JMM 2026-12-typical unalignedTearing=false
            bulkCopyOrder WIDENING RUN UNKNOWN onOff=true code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal bulkCopyOrder | off: JMM 2026-12-minimal | on: JMM 2026-12-typical bulkCopyOrder | off: JMM 2026-12-typical
            spuriousCasFailures WIDENING RUN UNKNOWN onOff=true code=true rooted=false against=CODE requires=null accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal spuriousCasFailures | off: JMM 2026-12-minimal | scope: JMM 2026-12-minimal spuriousCasFailures(com.acme.**)=false | on: JMM 2026-12-typical | off: JMM 2026-12-typical spuriousCasFailures=false | scope: JMM 2026-12-typical spuriousCasFailures(com.acme.**)=false
            historyDepth WIDENING RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            dependencyOrdering NARROWING RUN CHEAP onOff=false code=false rooted=true against=OBJECT_CLASS requires=null accepts=---J3-- | on: JMM 2026-12-minimal dependencyOrdering | off: JMM 2026-12-minimal | scope: JMM 2026-12-minimal dependencyOrdering(com.acme.**)=false | on: JMM 2026-12-typical | off: JMM 2026-12-typical dependencyOrdering=false | scope: JMM 2026-12-typical dependencyOrdering(com.acme.**)=false
            unsteppedArrays NARROWING REWRITE CHEAP onOff=false code=false rooted=true against=CODE requires=null accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal unsteppedArrays | off: JMM 2026-12-minimal | scope: JMM 2026-12-minimal unsteppedArrays(com.acme.**)=false | on: JMM 2026-12-typical unsteppedArrays | off: JMM 2026-12-typical | scope: JMM 2026-12-typical unsteppedArrays(com.acme.**)=false
            strictJdk NARROWING RUN CHEAP onOff=true code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal strictJdk | off: JMM 2026-12-minimal | on: JMM 2026-12-typical strictJdk | off: JMM 2026-12-typical
            realIo ENVIRONMENT RUN CHEAP onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            processors ENVIRONMENT RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            virtualThreads ENVIRONMENT RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            timeZone ENVIRONMENT RUN CHEAP onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            locale ENVIRONMENT RUN CHEAP onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            platform ENVIRONMENT RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            identityHashBits ENVIRONMENT RUN CHEAP onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            shutdownHooks ENVIRONMENT RUN UNKNOWN onOff=true code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal | off: JMM 2026-12-minimal shutdownHooks=false | on: JMM 2026-12-typical | off: JMM 2026-12-typical shutdownHooks=false
            interrupts WIDENING RUN UNKNOWN onOff=true code=false rooted=false against=THREAD requires=null accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal interrupts | off: JMM 2026-12-minimal | on: JMM 2026-12-typical interrupts | off: JMM 2026-12-typical
            spuriousWakeups WIDENING RUN UNKNOWN onOff=true code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal spuriousWakeups | off: JMM 2026-12-minimal | on: JMM 2026-12-typical | off: JMM 2026-12-typical spuriousWakeups=false
            hashSalt ENVIRONMENT RUN CHEAP onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            faults WIDENING RUN UNKNOWN onOff=false code=false rooted=false against=THREAD requires=null accepts=S0X1A2J3A4P5
            faultPoint ENVIRONMENT REWRITE UNKNOWN onOff=false code=false rooted=false against=METHOD requires=null accepts=S0X1A2J3A4P5
            networkCapacity WIDENING RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            networkLatency WIDENING RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            datagrams WIDENING RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            networkResets WIDENING RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            networkPartitions WIDENING RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            networkInterfaces ENVIRONMENT RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            diskWriteback WIDENING RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            directorySync WIDENING RUN UNKNOWN onOff=true code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal directorySync | off: JMM 2026-12-minimal | on: JMM 2026-12-typical directorySync | off: JMM 2026-12-typical
            gc WIDENING RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            preciseGc WIDENING REWRITE SLOW_INSTRUMENTED onOff=true code=false rooted=false against=RUN requires=null implies={gc=0.0} accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal preciseGc | off: JMM 2026-12-minimal | on: JMM 2026-12-typical preciseGc | off: JMM 2026-12-typical
            shortLivedLocals WIDENING REWRITE SLOW_INSTRUMENTED onOff=true code=false rooted=false against=RUN requires=null implies={preciseGc=true} accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal shortLivedLocals | off: JMM 2026-12-minimal | on: JMM 2026-12-typical shortLivedLocals | off: JMM 2026-12-typical
            heapSize WIDENING RUN SLOW_INSTRUMENTED onOff=false code=false rooted=false against=RUN requires=null implies={preciseGc=true} accepts=S0X1A2J3A4P5
            stepLimit LIMIT RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            timeLimit LIMIT RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            busyTime WIDENING RUN UNKNOWN onOff=true code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal busyTime | off: JMM 2026-12-minimal | on: JMM 2026-12-typical | off: JMM 2026-12-typical busyTime=false
            spinWaits NARROWING RUN UNKNOWN onOff=false code=false rooted=false against=METHOD requires=null accepts=S0X1A2J3A4P5
            spinHeuristic NARROWING RUN CHEAP onOff=true code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal | off: JMM 2026-12-minimal spinHeuristic=false | on: JMM 2026-12-typical | off: JMM 2026-12-typical spinHeuristic=false
            spinLoop NARROWING RUN UNKNOWN onOff=false code=false rooted=false against=LOOP requires=null accepts=S0X1A2J3A4P5
            workingLoop WIDENING RUN UNKNOWN onOff=false code=false rooted=false against=LOOP requires=null accepts=S0X1A2J3A4P5
            aggressiveSpins NARROWING RUN UNKNOWN onOff=false code=false rooted=false against=LOOP requires=null accepts=S0X1A2J3A4P5
            loopDepthLimit LIMIT RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            loopCarriedLimit LIMIT RUN UNKNOWN onOff=false code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5
            strictStalls NARROWING RUN CHEAP onOff=true code=false rooted=false against=RUN requires=null accepts=S0X1A2J3A4P5 | on: JMM 2026-12-minimal strictStalls | off: JMM 2026-12-minimal | on: JMM 2026-12-typical strictStalls | off: JMM 2026-12-typical""";
}
