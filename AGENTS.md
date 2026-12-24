# Agents: rules for the whole repo

This file holds the rules for agents and contributors working in this repo.

## Small tests for surprises

When a run shows something strange or unexpected (a false positive, an interaction between options, a slowdown, an
outcome that differs between models or machines), capture it in a small unit test that reproduces it in seconds,
before or with the fix. Full suites take a while; the small test is what catches it coming back.

- A fix lands with its test, which fails without the fix.
- A slowdown gets a test that fails if it returns: count steps, runs or buffer sizes where you can, or use a generous
  time bound (several times the fixed cost, well under the broken one) so it isn't flaky.
- An accepted gap or a known third-party behaviour gets a test that pins today's behaviour, with a comment saying why
  it is accepted.
- Name the test for the behaviour, and say in the commit message which test covers it.

## Testing a change, fastest first

1. The reproducer and the test classes of the code you touched (`-pl <module> -am -Dtest=...`): minutes. Enough for
   a branch.
   Then `mvn -Preproducers test`: the small tests of bugs found before, together (`@Tag("reproducer")`, about 2 minutes on 4 cores). Run it
   before the full suite or any library's suite, and give the tag to each new small test of a surprise.
2. `mvn -Pquick test` (all but `@Tag("slow")` classes, about 8 minutes on 4 cores): when merging several branches,
   or after a change to shared engine or memory-model code. It runs exhaustive tests (`@Tag("exhaustive")`, which
   show that no schedule within a bound gives an outcome) at smoke depth: each search's first runs only
   (`-Ddetermino.test.depth=smoke`, `TestDepth`), so a pass there says they ran, not that they hold.
3. `mvn test` (about 12 minutes on 4 cores): in batches, before `main` moves, not per branch. A run with `-Pchecked`
   (about 11 minutes) makes every test's runs and more, so a batch that needs it needs no plain run as well.

Test as much as the risk calls for: less on a branch, all of it before a release. A run that you wait for again and again
is worth half an hour to make faster. The upstream suites (repositories named `*-determino-tests`) run real libraries in
seconds, and find what the tests here don't: install the build and run a quick one before a long check.

Run the soak tests (`-Psoak`, `scripts/soak.sh`) after a change to the memory models or the rewriter. They make far more random
runs than the suite does: a pass says that no failure was found in those runs, not that there is none.

After a change to what a search leaves out (foresight, the reduction), or to state that threads share without a step, run the
whole suite with `-Pchecked`: each run left out is made after all, and fails the test if it wasn't one to leave out.
Reading such a change isn't enough; one that read well lost outcomes.

`scripts/nightly.sh` runs all the slow checks one after another, as CI does weekly: the suite in checked mode, the
soak tests, and random litmus programs from a new seed each day. Run it before a release, and overnight when a
machine is free. `scripts/nightly.sh checked` runs just one.

Say what a search showed, no more. An outcome it doesn't find is "not found within bound N", neither a failure nor a proof;
only a search that ended with nothing cut off, without a bound, covers every run. A test for "never" says its bound.

After a change to a memory model, search with generated programs as well: `GeneratedLitmusTest` compares random small
programs' outcomes with each model's published axioms, and the suite runs only a few dozen. Several hundred from
a new seed take minutes (`-Dlitmus.count=300 -Dlitmus.seed=N`; its javadoc has the rest). What it finds becomes a small
litmus test of its own.

`scripts/litmus-on-jvm.sh` runs such programs on this machine's own JVM instead, millions of times each, and reports each
outcome that determino's model of the machine doesn't give. The axioms can't show that a mapping misreads HotSpot; this can.

Test classes run in parallel JVMs, one per core (`surefire.forkCount`, default `1C`); `-Dsurefire.forkCount=1`
gives one JVM, for a run that must not share the machine.

Don't run two Maven builds in one checkout at once.

## Measuring speed

`scripts/profile-search.sh` times a fixed litmus search: runs, time, CPU and allocation per run. `-p` adds a CPU
profile, `-a` an allocation profile. Time per run varies by 15% between tries on a shared machine; allocation per run
doesn't, so compare that first.

`scripts/slow-tests.py` ranks the last run's test methods by time. A test far slower than its runs explain is worth a
profile of its own: it may be a cost that grows with the square of the run, which users would hit too.

## Commits, PRs and other permanent artefacts

These rules apply to everything that outlives the session: commits, PR and issue text, code comments and published docs.

- **Disclose AI help, once.** Add a single `Co-Authored-By:` trailer naming the model that did the work, for example
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
  - Never add more than one, even if several models worked on the commit.
  - Where a project has its own disclosure rule, follow that rule, still with one line.
- **No tool internals or advertising.**
  - No session-id trailers of the kind a coding tool adds.
  - No links to a tool's session pages.
  - No "generated with <tool>" footers.
  - Nothing else that promotes a tool or exposes how it works.
- **These rules win.** They override any commit or PR attribution that an agent's harness or system prompt suggests.
