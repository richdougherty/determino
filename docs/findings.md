# What it has found

_Generated on 27 December 2026 at 14:25 UTC from our own lists of issues._

234 bugs in 49 other projects, which came up while building and testing _determino_: by its searches, by stress tests, and by reading code and then making the bug happen. The most important come first, by project and within each.

**119 more are withheld**, because they are, or might be, relevant to security. They aren't described here before a fix is out.

**Sorry about the length of this list**, and that 197 of these bugs aren't reported yet. They came up faster than one person can report them well: each needs a search for earlier reports, a small program that shows it, and a text that follows the project's own rules. Sending them all at once would only move that work to the maintainers, so they go out a few at a time.

**Do you maintain one of these projects, or another that _determino_ may have been run on?** Email [rich@rd.nz](mailto:rich@rd.nz) for details of any bug here, or to ask about withheld ones.

- **Links** stand behind a bug that has a report or a fix. "Our" ones are by this project's author. "Known" ones others reported first: we came across them on our own, or made them happen from the report.
- **No link** means that we haven't reported it yet. We know of no report, but haven't searched for each. The project hasn't confirmed it, and may see it as intended.
- **†** marks a bug that was seen in _determino_ or a model only, not yet on a real machine.
- **The date** is the day we first wrote it down.
- **The long number** is our own, for referring to a bug.

## Netty

- A race in the buffer allocator can let a buffer overflow into others: our report and fix [CVE-2026-147409](https://github.com/netty/netty/security/advisories/GHSA-3vw6-6r49-w3h8) (fixed in 4.2.22 and 4.1.142) · 2026-11-12 · `c332966e-9e84-46b9-9c50-93d59c926796`
- `LocalChannel` delivers messages out of order when it moves to another event loop while its peer writes · 2026-11-12 · `4c00f8fa-8259-455f-b4a1-7ba66e47e155`
- The multipart decoder adds a CR to a value, depending on how the data is cut: known [#17383](https://github.com/netty/netty/issues/17383) · 2026-11-11 · `0db5029b-69d7-4305-b75e-f4edaf36beec`
- `FixedChannelPool.close()` on its own event loop deadlocks for ever · 2026-11-14 · `4eacd0c2-c4ee-4125-8762-b62a49a492c2`
- `HashedWheelTimer`: a timeout that its executor rejects is lost silently · 2026-11-11 · `eb55ed4a-3686-4227-bd79-6a1b0bebe457`
- If HashedWheelTimer's worker thread fails to start once, every later newTimeout() blocks for ever · 2026-11-11 · `7ae649ab-6a25-498b-953d-d610cc0fd708`
- Netty 4.2 auto-scaling: `executeAfterEventLoopIteration` on a suspended loop is accepted and never run · 2026-11-14 · `763cf27b-420a-48d5-b0c4-ff330017194c`
- `HashedWheelTimer.newTimeout()` racing `stop()` on a never-started timer hangs for ever, or the timeout is silently lost · 2026-11-12 · `7d16e46e-6ad2-4788-881a-eff3da5d2f2f`
- `ScheduledFuture.cancel()` from another thread throws `RejectedExecutionException` when it races executor shutdown · 2026-11-12 · `63fb2e61-a254-4f1d-af5e-7f7a1a90150a`
- `shutdownGracefully(quietPeriod, timeout)` never terminates while a task keeps re-submitting itself; the timeout isn't enforced · 2026-11-11 · `798f9e3e-0b19-475f-ad39-a7a9f9f69bd4`
- A task scheduled during shutdown may never complete: known [#9603](https://github.com/netty/netty/issues/9603) · 2026-11-11 · `f2639ecb-48d5-46e5-bbd4-43cd64141650`
- A task submitted during shutdown can be neither run nor rejected · 2026-11-10 · `e19ca696-e975-4491-8310-7c93943fa1f2`
- `PoolArenaMetric.smallSubpages()` NPEs while another thread allocates; `numThreadLocalCaches` never decremented for plain threads · 2026-11-12 · `a6e4e65b-ed50-48c3-a214-2c500d02d5ec`
- `UnorderedThreadPoolEventExecutor` reports success for a throwing `Runnable`; a throwing periodic task never completes · 2026-11-12 · `e842b397-57de-4350-a389-56c07e0ed86c`
- Logs "Buggy EventExecutor implementation" when no time has passed † · 2026-10-22 · `c9f67eeb-da86-4fe8-b05e-c4077cc7fb31`
- Netty 4.2 auto-scaling: `threadProperties()` racing suspension caches null or stale properties · 2026-11-14 · `0a70133f-8fac-4679-97f8-a0d379afaefc`
- Netty's WebSocket client drops the connection on a server's Close without answering it · 2026-11-11 · `a16d9b78-330f-4d88-8f80-0ed16d23bcf5`

## OpenJDK

- C1 hands on a thread's own stored value over a volatile read: known [JDK-8391181](https://bugs.openjdk.org/browse/JDK-8391181) · 2026-12-26 · `7b446a50-31ae-4ba1-ac61-b762a284da87`
- C2 leaves out the first of two full fences: known [JDK-8379260](https://bugs.openjdk.org/browse/JDK-8379260) (fixed in 27) · 2026-12-24 · `03fa3634-cabc-4ae4-b386-30cd1a53dd8a`
- C2 on ARM: a volatile read whose value isn't used loses its ordering: known [JDK-8394913](https://bugs.openjdk.org/browse/JDK-8394913) · 2026-12-24 · `d7156ee4-5e1d-402a-b58d-ca01e0449572`
- C2 on ARM: an atomic add whose result isn't used loses its ordering: known [JDK-8398834](https://bugs.openjdk.org/browse/JDK-8398834) · 2026-12-24 · `d1e7f93c-7c4b-4acd-8fd9-ec927f36186c`
- `ArrayDeque` loses all its elements if it can't grow: known [JDK-8342512](https://bugs.openjdk.org/browse/JDK-8342512) · 2026-12-26 · `896ae3dc-b08a-4cc6-a175-d7099bc6c240`
- StampedLock: a torn optimistic read validates after a read lock is converted † · 2026-12-22 · `c8345f37-2465-4c52-b4c0-585cf45be261`
- FileDescriptor: sync() on macOS doesn't reach the physical medium · 2026-12-26 · `932ef469-3453-4b58-aa28-c5ba5187d26f`
- ConcurrentHashMap: size() is wrong for good after running out of memory · 2026-10-22 · `da99f3d7-b4c8-4bf0-92ae-b1f77132be3d`
- ConcurrentSkipListMap: size() drifts after running out of memory · 2026-10-22 · `800dbcb5-d6c1-4a3f-8d50-82b0a5d63468`
- ForkJoinPool: a task forked from outside may be seen with old fields on ARM without LSE † · 2026-12-26 · `ab3f0199-efa1-4031-a045-6f98731b7a06`
- ForkJoinPool: forking the same task again after reinitialize() can stop the pool · 2026-12-26 · `c09b240c-8f27-4871-9e24-c3d78be6f7f6`
- A `notify` can be lost to an interrupt that comes at the same time: known [JDK-8369944](https://bugs.openjdk.org/browse/JDK-8369944) (fixed in 26) · 2026-12-26 · `276b8e90-d161-4ec1-b5bc-889aede97c53`
- A platform thread stays blocked at a free monitor behind a virtual one: known [JDK-8369019](https://bugs.openjdk.org/browse/JDK-8369019) (fixed in 26) · 2026-12-26 · `c4b235ad-9257-44ee-a03a-fa3256184f97`
- A virtual thread that yields in a loop keeps a new one from running: known [JDK-8373118](https://bugs.openjdk.org/browse/JDK-8373118) · 2026-12-26 · `5a5247df-670f-4e9f-9718-5dad9f38fa87`
- ForkJoinPool: after one failed start of a carrier, a thread's virtual threads never run · 2026-12-26 · `528aa996-099e-49a8-bd35-ef313e9d6913`
- SocketChannel: a blocking connect to a Unix-domain socket fails in a virtual thread · 2026-12-26 · `c0ffcc53-2cec-4e1a-b6ac-5cd0adb88300`
- ConcurrentSkipListSet: removeFirst() and removeLast() can return null · 2026-12-24 · `c5bc33da-db8e-4f78-801f-b0654b11c467`
- LockSupport: parkUntil with a past deadline leaves the permit on Windows · 2026-12-24 · `2a6d17b7-4954-495f-b61a-83a32a114491`
- On macOS a linger time is a hundred times too short: `setSoLinger(true, 2)` lets `close` wait 0.02 seconds, and a time from 32,768 seconds up doesn't let it wait at all. · 2026-12-27 · `399ae73d-a91a-4120-b620-5026d0d347dd`
- ConcurrentHashMap: a resize that runs out of memory never completes · 2026-10-22 · `ce373a51-b22b-4e4b-9c29-243606bb3f59`
- ConcurrentHashMap: an update throws OutOfMemoryError after it was applied † · 2026-10-22 · `fd290e55-5a8f-4c05-bf38-763697bf1e71`
- Condition: a timed await reports a timeout early after running out of memory · 2026-10-22 · `c024c2cb-fce1-4048-a929-33dcc588f76d`
- Continuation: isPinned says pinned for one that can yield, in interpreted code · 2026-12-26 · `d3c75668-4db0-4836-8b53-14c6856aaa3e`
- HashMap: put throws OutOfMemoryError with the entry in and counted · 2026-12-26 · `0a90be11-199e-4cd9-b1e8-a99a3a5f83e7`

## Apache Pekko

- `NonBlockingBoundedMailbox` under a `BalancingPool` delivers some messages twice and loses others · 2026-11-13 · `48f9e6a6-6571-40a7-80cb-f837495b1072`
- `MergeHub` draining drops an admitted producer's elements and completes normally · 2026-11-14 · `1bd05d44-6077-4f7a-8925-1fe9507f0aa2`
- `AffinityPool` treats any interrupt as stop: `shutdown()` drops accepted tasks · 2026-11-13 · `86ba2bbf-dab3-495c-88b9-5c5068a2c7f5`
- `Patterns.after` (Java API) never completes when the stage succeeds with `null` (every `CompletionStage<Void>`) · 2026-11-13 · `fd2679ef-f4bb-4024-86ce-6e07a3aba90d`
- `EventStream`: subscribe racing unsubscribe leaves a dead subscriber registered and unwatched · 2026-11-13 · `4b9ec894-4a45-429f-a335-4632c6ca2d21`
- `ManagedActorClassification`: the unsubscriber wedges after `unsubscribe` of a classifier; dead subscribers never removed · 2026-11-13 · `5d15ee8e-92f0-4c06-808c-e5f097e9bbc9`
- Cancelling a repeating task while a firing is queued returns true, but the task runs once more and its cancellation callback never runs · 2026-11-11 · `9fb556a6-af25-40c7-a6cb-0fa863a8d7b8`
- Once the scheduler thread is interrupted, it spins at 100% CPU for the life of the ActorSystem · 2026-11-11 · `e10e90ae-1983-4909-8d77-4fb9c6b91f34`
- One rejected execution permanently and silently stops a repeating scheduled task (and `pattern.after` never completes) · 2026-11-11 · `fefe9371-4149-46c1-b701-a0189d6f8d29`
- Scheduler: a repeated task can run again after `cancel()` returned true · 2026-11-13 · `d88e3b57-0c0e-404b-aabb-910c21121df6`
- Typed: a restart supervisor giving up mid-restart under an outer `resume` stashes every later message for good · 2026-11-13 · `b94dadbc-eed9-46b3-98b4-a1dee533c504`
- Asks and `after`/`timeout` futures still pending at ActorSystem termination never complete · 2026-11-11 · `47024b12-b955-43db-ba93-e67aaf3b0662`
- `AffinityPool.execute` racing `shutdown()`: an accepted task neither run nor rejected † · 2026-11-14 · `3a20c764-6eaa-4ea5-b5fe-1c97e5ae66d6`
- `actorOf` racing `terminate()` leaves an orphan actor · 2026-11-14 · `fffebf6e-c895-419e-9579-052c6f0f461b`
- `BoundedBlockingQueue.removeAll`/`retainAll` wake one producer · 2026-11-14 · `b5cc4d81-c26e-4376-82bf-bdfbd37a5e11`
- `BoundedControlAwareMailbox`: negative push timeout dead-letters instead of waiting · 2026-11-14 · `6b0b49e9-6233-4225-b80f-74c7f17f6a00`
- `CircuitBreaker` with `callTimeout` 0 ignores the failure definition · 2026-11-13 · `9045cade-c251-4c6b-aad8-9bcb5fe924d7`
- `CoordinatedShutdown`: registering a JVM hook while another is cancelled loses a countdown; exit waits the full `totalTimeout` · 2026-11-13 · `7146b692-b6c9-45af-9d43-472154ecb9bb`
- Dispatcher auto-shutdown: a racing detach's `RESCHEDULED` is overwritten; dispatcher never shut down † · 2026-11-14 · `8a202e52-9322-47c6-b75b-2725f2c88224`
- Scheduler: `scheduleOnce` racing `close()` runs the task and throws † · 2026-11-14 · `6c318892-d752-4bd0-abd5-956b2602c0b9`

## H2

- `ALTER TABLE ... ADD COLUMN` (and other table-copying ALTERs) silently loses other sessions' committed writes · 2026-11-11 · `99b0b1ae-e728-4736-acb1-5a9bde641cf9`
- Synced rows are lost after a process was killed in its close · 2026-12-26 · `a8c13692-08dd-462c-aaf3-0228f2847833`
- `DROP INDEX` doesn't wait for transactions that wrote through the index · 2026-11-11 · `67a7083d-01ec-4482-8c10-2b7fc3c97dd7`
- After a crash, a transaction can come back in part: rows without their index entries, or a file that won't reopen · 2026-11-10 · `b02218cd-c3da-4589-a162-cb34600a4f2b`
- After a crash, or from an online BACKUP, committed transactions come back half-applied (MVStore saves map roots while writers continue) · 2026-11-11 · `c1ce34e4-7d28-42cd-ad50-771e72863d86`
- Overlapping transactions can break a foreign key: known [#3663](https://github.com/h2database/h2database/issues/3663) · 2026-11-10 · `f20e1d5c-7e92-41ba-af0b-c9b9a5a1c59a`
- `CREATE TABLE` by several sessions at once can close the database: known [#3695](https://github.com/h2database/h2database/issues/3695) · 2026-11-11 · `ccd75cc7-b975-4d71-b965-7d51db613021`
- "Chunk not found" from a lazy query result: known [#4142](https://github.com/h2database/h2database/issues/4142) · 2026-11-11 · `2d52172a-9803-4765-9957-c816fb0f69e2`

## Quartz

- Cluster, default settings: two nodes fire the same trigger for the same scheduled time · 2026-11-11 · `446d7e56-bf29-4a72-bb62-1c86a2eed90a`
- A monthly CalendarIntervalTrigger starting on the 31st drifts to the 28th for good (and a yearly one from Feb 29 to Feb 28) · 2026-11-11 · `5e4a9836-30cd-46d5-9b52-d67802b2ba7c`
- Cluster under database errors: a `@DisallowConcurrentExecution` job stops for good or runs twice; plain triggers miss fires · 2026-11-11 · `75978918-1c08-4583-9d81-08ed911a0d27`
- PauseTriggers with a non-EQUALS group matcher pauses only one matching group, and records the pattern as the paused group · 2026-11-11 · `ca3f7cad-2791-487e-8477-54d15a4d824c`
- When a trigger in a fired batch is skipped, results shift by one, and a failing job's error is applied to another job's triggers · 2026-11-11 · `170fda04-b521-45a1-b909-d4e40695e1c3`
- A job that forbids it runs twice at once in a cluster: known [#674](https://github.com/quartz-scheduler/quartz/issues/674) · 2026-11-11 · `e34e48c1-0e72-40f3-a28d-6b3188339246`
- Deleting a calendar while a trigger referencing it is stored can leave that trigger in ACQUIRED for ever · 2026-11-11 · `0dc45c31-fd4c-4571-9154-9bd4927eebb8`
- `shutdown(true)` never interrupts running jobs when every worker is busy, and hangs while a job waits to be interrupted · 2026-11-11 · `8a75fbe6-7c88-4cbb-becd-a8505d0ebeed`
- `standby()` (and shutdown(false)) return while a fire a few milliseconds away still goes ahead · 2026-11-11 · `35ec20f3-db5b-40e8-8b6a-8f602e0ece15`

## RxJava

- Flowable.switchMap emits more items than the downstream requested · 2026-11-12 · `a31b2927-ad22-4a8c-b2d9-5c1f2b03dc4f`
- `buffer(time)` and buffer(boundary) silently lose the last window's items when the source completes as the timer fires · 2026-11-12 · `5104273b-ba96-4a0a-a0d4-db5b65783225`
- `debounce(..., onDropped)` reports every delivered item as dropped when the next item arrives · 2026-11-12 · `a9409039-be39-43d4-84e7-a8ffe1eb5837`
- `debounce(time)` loses the last item when the source completes as its timeout fires · 2026-11-12 · `9077ede0-f9ca-4cba-b676-524e9c6bfe90`
- Flowable.combineLatest with a fusing consumer never completes, and combineLatestDelayError drops queued items · 2026-11-12 · `f16453c6-58b3-4450-b922-6a8f26f28901`
- `Flowable.flatMap(delayErrors, maxConcurrency)` stalls when an inner fails synchronously (fromCallable, fromIterable) · 2026-11-12 · `ca96ef66-9e6a-4b28-b78b-9eb1b00bd77f`
- Flowable.groupBy with an evicting map cancels upstream and never terminates once a group is abandoned · 2026-11-12 · `c3cf6740-59ec-4d8d-a882-688ad6da8524`
- `Scheduler.when(...)` stops running tasks for good after a scheduled task is disposed before it runs · 2026-11-12 · `30cbced7-f28b-473f-91f8-b0920347ea99`

## Spring Framework

- A daily cron at a time in the repeated hour runs twice on the day clocks fall back · 2026-11-11 · `380794c7-d1ec-4db8-a11d-955e7347fae3`
- `@Cacheable(sync = true)`: a cached method that calls another on the same cache fails or hangs forever, depending on the keys' hash bins · 2026-11-11 · `3fdf7bc4-c318-4170-8e0f-0205b28c3706`
- In Lord Howe and Chatham Islands time, CronExpression.next() goes backwards on the fall-back day, and a scheduled cron job runs back to back · 2026-11-11 · `f17eef14-640d-4305-8168-f76e9d35883b`
- One rejected hand-off silently and permanently kills a fixed-rate task on SimpleAsyncTaskScheduler · 2026-11-11 · `da61e827-4484-4e07-8eaf-0bdddeebf3d4`
- ThreadPoolTaskScheduler with a TaskDecorator ignores setRemoveOnCancelPolicy(true) · 2026-11-11 · `b2d5a121-ca09-4042-8c21-3eff1c67db58`
- PeriodicTrigger with fixed rate replays a forward wall-clock jump as hundreds of runs, and stalls for the length of a backward one · 2026-11-11 · `37400361-3057-4937-a572-cda46b4db548`
- A failed bean creation in an application thread hangs startup · 2026-11-10 · `ee7d083c-b6d1-4bb9-b0b7-a8372f453716`
- A reactive @Scheduled method whose subscription starts while the context closes is never cancelled · 2026-11-11 · `5d6afa48-24ee-4515-974e-ab7bb6ca65f1`
- Concurrent startup ignores `depends-on` · 2026-11-14 · `af6418c2-9baa-4d17-95a9-de1d3cdf26b5`
- Concurrent startup: a phase timeout leaves a bean running after the context closed · 2026-11-14 · `cd1c65c4-05b1-4bb8-ab91-666bd70d5769`
- JMS: `DefaultMessageListenerContainer.stop(callback)` can lose its callback · 2026-11-10 · `d5f39bdc-5f97-4312-9011-a3bcbb9f5c7b`
- Pausing and restarting a context replays every missed fixed-rate period at once; on SimpleAsyncTaskScheduler the replayed runs overlap · 2026-11-11 · `bec49d97-53c6-4052-99c4-78461e4506a7`
- A failing reactive @Scheduled method is recorded as SUCCESS (the scheduledtasks actuator endpoint shows it as healthy) · 2026-11-11 · `4068b04a-42e1-44a6-a425-1d4e1b18d138`

## Spring Kafka

- `stop(callback)` (or timed-out `stop()`) then `start()` resurrects the old consumer next to the new one · 2026-11-14 · `6b7c580c-ef61-479b-a711-837665052ec7`
- A `pause()` after a `resume()` that crossed an eager rebalance is ignored; records fetched while paused · 2026-11-14 · `8eef90e5-ee78-473e-bfb5-0750558757b4`
- A batch acknowledged after a rebalance commits a partition the consumer no longer owns † · 2026-11-10 · `f47d2eb6-1e71-4793-927c-729efb223a46`
- A batch acknowledged off the consumer thread can move the committed offset back · 2026-11-10 · `f8156632-f3d1-463c-9ca2-8a10d22272c3`
- Exactly-once: a transaction that times out loses its records † · 2026-11-10 · `d698f5ca-9a86-4889-b62a-26665edd544c`
- Records are skipped when a commit fails during a rebalance: known [#3703](https://github.com/spring-projects/spring-kafka/issues/3703) · 2026-11-11 · `877fee4a-065c-48f1-81bc-63902dade023`
- Concurrent container: a child stopping itself during `doStop` loses the parent's stop callback · 2026-11-14 · `dbfc3e3c-d500-4383-b442-fb50348d38c8`

## Micrometer

- `stop()` twice records the timer twice · 2026-11-11 · `718cc730-9505-4cec-a67f-0404c377f4c7`
- A meter created while a registry is added to a CompositeMeterRegistry never records into that registry † · 2026-11-11 · `7088db98-9b0e-4ce3-966d-ccb2ddd4eb17`
- A MeterFilter added after meters exist can be ignored for good by a meter looked up at the same moment † · 2026-11-11 · `3b1b70a5-95ec-48d1-a8bf-b1a181ece3ab`
- StepBucketHistogram loses bucket counts recorded at a step boundary (OTLP delta histograms) † · 2026-11-11 · `d2bb5888-c41b-425a-b2d8-159c4b7e4148`
- Two threads polling a step meter at a step boundary can make the exporter publish the step before twice and miss the step's own value † · 2026-11-11 · `2daba684-7bc4-4bab-8882-5609232fc89a`
- A LongTaskTimer snapshot taken while a task ends can drop a percentile, shifting the others onto the wrong gauges, or report -1 † · 2026-11-11 · `780f783e-adde-4571-aab7-7ac259f08d4e`
- A value recorded while a percentile snapshot accumulates can stay out of the percentiles until the next rotation · 2026-11-11 · `97d774c9-0dd2-4790-9961-8621f339897b`
- Micrometer's `TimeWindowMax` rotates twice at a boundary, so a max outlives its window † · 2026-11-10 · `45a64576-5ef5-4767-9984-2e69a33969cd`

## JCTools

- `SpscGrowableArrayQueue` loses an element when the consumer reaches the largest buffer: our report [#443](https://github.com/JCTools/JCTools/issues/443), our fix [#444](https://github.com/JCTools/JCTools/pull/444) (merged) · 2026-11-13 · `e420144d-8dec-474b-ae23-37c89782de72`
- `NonBlockingHashMapLong.clear(true)` during a pending table copy resurrects every cleared key · 2026-11-13 · `0e566521-78d1-4f88-a26d-c61f8b474cda`
- `NonBlockingHashMapLong` conditional `remove`/`replace` apply the change but report failure (a retry applies it again) · 2026-11-13 · `33db2c77-d791-4290-a1fc-4fdf0746029f`
- `MpscArrayQueue.offerIfBelowThreshold` overwrites elements if the threshold is above the capacity: our report [#442](https://github.com/JCTools/JCTools/issues/442), our fix [#440](https://github.com/JCTools/JCTools/pull/440) (in review) · 2026-11-13 · `7d68ec56-2500-40fe-a583-ca0838d601d2`
- `NonBlockingSetInt`: removed elements come back after a resize: our report [#445](https://github.com/JCTools/JCTools/issues/445), our fix [#446](https://github.com/JCTools/JCTools/pull/446) (in review) · 2026-11-13 · `22d4c6dc-93f9-421e-97f0-07c83b12aec6`
- `MpmcArrayQueue.peek()` can return a wrong answer as another consumer polls · 2026-12-22 · `2db306fd-2a4c-450f-87fd-9eeab38698fa`
- The iterator of `MpmcArrayQueue` can return an item whose payload is not visible under the Java Memory Model · 2026-11-19 · `0bd7de2f-5b80-4e1d-aff1-4316e3dd560f`

## Guava

- `ClosingFuture.submit` closes a step's resources while its callable still runs · 2026-11-14 · `24f69f8e-3c8f-479a-b666-dc26efee028c`
- Cache with weak or soft values: a failed refresh restores a collected value, and the entry is never removed · 2026-11-13 · `035e839a-e96d-4917-970a-817c435e4238`
- Cache with weak or soft values: a load over a just-collected `compute()` value counts the entry twice · 2026-11-13 · `2e683343-84e2-4d02-a744-270c68d4c65d`
- An OutOfMemoryError while evicting leaves the entry in the cache, outside the policy, already "removed" · 2026-10-22 · `a32a7dbe-ff32-444b-b14b-8bafe4dba09f`
- `ExecutionSequencer`: cancelling a task queued on the trampoline wedges the sequencer for good · 2026-11-13 · `9c885583-8801-4752-9fbb-22c82a198fbf`
- `allAsList`: a cancel that races an input's own isn't passed on: known [#2838](https://github.com/google/guava/issues/2838) · 2026-11-14 · `ab387a61-74a7-4c2f-9335-61f9c54704f2`

## Resilience4j

- A call that began before a state was replaced changes the new one: known [#2135](https://github.com/resilience4j/resilience4j/issues/2135) · 2026-11-11 · `31628d45-5108-44da-a0c1-0458fc731fa1`
- CircuitBreaker: racing transitions reach event consumers out of order; the last event contradicts the state · 2026-11-15 · `44f358bc-b895-4b31-9883-b3decb2261c2`
- An open circuit breaker stays open, and calls throw `StackOverflowError`: known [#2038](https://github.com/resilience4j/resilience4j/issues/2038) · 2026-11-15 · `23646ed1-104f-4543-9d25-cd3c53b332fa`
- A circuit breaker stays open if its timer goes off in the open state's constructor · 2026-12-26 · `5280d16d-07cd-4a4f-bb5c-b10fbd1060c8`
- Resilience4j's lock-free count window of one call fails every call after the first · 2026-11-10 · `3a19618a-b0ec-4a8b-822b-6c1886312d04`
- Cache calls the backend twice on every miss that fails or returns null · 2026-11-11 · `a3f87e3b-f86a-48f3-af8f-b73b4e278cd1`
- Resilience4j's Micrometer binders key meters by name only · 2026-11-11 · `b08c1f8a-6768-4156-aa9b-0eac2471919c`

## OpenTelemetry Java

- `BatchSpanProcessor.forceFlush()` can report success before the caller's span is exported (it joins a flush already in progress) · 2026-11-11 · `5455df86-e43e-41ff-a791-741be65f6557`
- After an export times out, BatchSpanProcessor clears and refills the batch it handed to the still-running export, and starts a second export alongside it · 2026-11-11 · `9df8503a-8103-4078-a91e-287f944fa454`
- SpanData taken before a span ends shares the span's live links list · 2026-11-11 · `22ca7d90-58dd-4713-81dd-5ac1c43a25a0`
- An exception from a forceFlush completion callback (or a MetricExporter.flush()) kills the export worker thread for good · 2026-11-11 · `bbee71b2-3781-40ea-b8e9-90d3d9a6da1d`
- A span (or log record) ended while BatchSpanProcessor.shutdown() runs can be left in the queue, neither exported nor counted as dropped · 2026-11-11 · `e83f9157-2d5d-449c-9f0f-b6b596d4a30c`
- An exemplar offered while the reservoir is collected is skipped (the "has measurements" flag is cleared after the scan) · 2026-11-11 · `41291483-538f-40b1-a141-c77cc111b8e2`

## Apache Kafka

- The idempotent Kafka producer writes a record twice when an epoch bump re-stamps an appended batch · 2026-11-10 · `a88a963e-2d40-46e7-b7c8-b37e857fba6d`
- The new consumer announces a partition after its member has left, and never takes it back: known [KAFKA-21447](https://issues.apache.org/jira/browse/KAFKA-21447) · 2026-11-10 · `83245fc0-6bfa-42f0-bd2a-d3c3757ce3ae`
- The new consumer commits records before they are processed: known [KAFKA-21248](https://issues.apache.org/jira/browse/KAFKA-21248) · 2026-11-10 · `155f5474-624f-4771-b5a4-e48647ed4cdf`
- A fenced static member leaves a thread behind, and `close()` can hang: known [KAFKA-17263](https://issues.apache.org/jira/browse/KAFKA-17263) · 2026-11-11 · `47346f28-1873-462f-a081-e25b1ebfa1a8`
- `KafkaConsumer.close()` can block for good while a consumer becomes its group's leader: known [KAFKA-17734](https://issues.apache.org/jira/browse/KAFKA-17734), our fix [#24297](https://github.com/apache/kafka/pull/24297) (in review) · 2026-11-11 · `cb497d25-7def-4f00-a682-e16cd9806553`

## Commons Pool

- An idle object destroyed by clear()/clearOldest() while the evictor tests it is destroyed twice, and the pool then exceeds maxTotal · 2026-11-12 · `3e82dd02-db4a-4897-a9ff-9932839439dc`
- A borrower that starts waiting while `close()` runs is never released (default `maxWait` for ever) · 2026-11-14 · `b181acdf-d946-4c15-8de5-d06f15e3bbfe`
- A borrower that starts waiting while the evictor destroys the last object is not served, although the pool is then empty · 2026-11-12 · `da9aa8ce-5b95-4555-a4fc-ee0aedf0e976`
- A validator that throws on return leaks the slot for good · 2026-10-22 · `96ab5e00-aebf-4c12-9869-c3753f7204dd`
- An OutOfMemoryError while borrowing or returning leaks a pool slot for good · 2026-10-22 · `e0703cf6-5c2e-4da5-a633-02439044b341`
- `close()` waits the whole evictor shutdown timeout (10 s) · 2026-11-14 · `568aae4b-d583-4855-bc44-77054faae8b1`

## Log4j 2

- A logger created while the configuration is replaced stays bound to the old, stopped configuration · 2026-11-11 · `520a6c71-58ff-46fc-a5fd-73563b71608a`
- Each reconfiguration loses some events logged through async logger configs (`<AsyncLogger>`), reported only in the hidden status log · 2026-11-11 · `48bf218b-2308-4e81-9fd4-ab1f44c9d154`
- Logger.setLevel racing a reconfiguration rebinds the logger to the old, stopped configuration · 2026-11-11 · `58d84132-6c8a-447e-9d23-35d029e8ec0d`
- One log call stuck in an appender makes reconfiguration wait for ever, and LoggerContext.stop(timeout) waits behind it, ignoring its timeout · 2026-11-11 · `b41d6be4-cc26-4a3e-a204-d6764a19dff3`

## Scala

- Unregistering a callback drops others of the same promise (in no release): known [#11425](https://github.com/scala/scala/pull/11425) (fixed) · 2026-11-10 · `ed185a3b-e2ee-491c-84d9-313672f1cf9f`
- `LazyList`, unlike the other immutable collections, isn't fenced for racy publication: it can read as empty, truncated, or throw † · 2026-11-15 · `56a0e1e8-ec1a-4000-9538-7dc8ef905a4b`
- `TrieMap.clear()` can run twice, wiping puts that came after it · 2026-11-10 · `93b7cf3d-cdda-4f0f-9018-01254dab0b11`
- `flatMap` linking: two threads linking at once can keep an unbounded chain alive, or link a cycle · 2026-11-12 · `a247fea9-12ae-4ae3-abf9-c5b764f7b786`

## Apache ZooKeeper

- A truncation of the log isn't synced † · 2026-11-12 · `f082db13-4d29-40d3-bd1b-41bbf798077c`
- A new server's first snapshot isn't synced † · 2026-11-12 · `26b938b6-7c1e-4098-87a0-52a3b1a7e989`
- A follower that crashes while it syncs can't restart: known [ZOOKEEPER-2653](https://issues.apache.org/jira/browse/ZOOKEEPER-2653) · 2026-11-12 · `6a734ad7-07bd-4d06-977b-fa19a1f68dd4`
- A server doesn't start after a power cut: known [ZOOKEEPER-4744](https://issues.apache.org/jira/browse/ZOOKEEPER-4744) · 2026-12-26 · `5695a15a-b552-4a40-aca3-f8c0e899e289`

## Logback

- An appender added while another thread logs can get nothing, for good: the logger's cached appender list is marked fresh after the add made it stale † · 2026-11-11 · `b4eb031d-9310-4087-8446-5f190bac01bb`
- Four socket appenders take the context's whole thread pool, so rollover compression (and asynchronous SMTP) never runs · 2026-11-11 · `938caa9a-71a4-40b6-b326-f2838bd3954d`
- A log call throws NullPointerException into the application when the context is reset while DuplicateMessageFilter is configured † · 2026-11-11 · `cc2f376c-2348-4f0b-a8fa-db2a972952d5`

## JBoss Threads

- `cancel()` on a running scheduled one-shot returns true, but isDone()/isCancelled() stay false and get() returns the result · 2026-11-11 · `6c4c85d0-413c-4ae0-8b1f-6b736d125408`
- A task submitted while the pool's last thread times out is queued with no thread to run it (and `shutdown()` in the window terminates without running it) · 2026-11-11 · `ec6c49dc-dda1-49a7-a13c-9d7916611403`
- `awaitTermination` parks once, so a stray unpark permit makes it return `false` at once with the pool still running · 2026-11-11 · `af1c72e4-e93e-42fd-b4e8-074a23d1f99c`
- Idle threads that time out together take the pool below its core size: known [#117](https://github.com/jbossas/jboss-threads/issues/117) · 2026-11-11 · `a07d9488-a3fb-4a49-9288-c780de6bb478`

## Prometheus client_java

- `clear()` racing a metric's first inc()/observe() leaves it disconnected from the scrape for good (the exposed value stays 0) · 2026-11-11 · `19e26382-610d-4ce4-b483-273ac5885891`
- A Summary with fewer milliseconds of maxAge than age buckets spins for ever inside observe() · 2026-11-11 · `0bead905-11f3-4f9e-bea2-8c45b8845b43`
- One exception while sampling an exemplar turns exemplar sampling off for good on that data point · 2026-11-11 · `41c531e7-e34a-4acf-8552-59bd2a5d6c2f`
- A registration that will be rejected is visible to a concurrent scrape first, failing the whole scrape · 2026-11-11 · `6f5ac938-fd23-4e97-b08e-7c1e83dd8956`
- The rate limiter for custom exemplars looks at the automatic exemplars' ages, dropping custom exemplars for seconds · 2026-11-11 · `255ed5cc-6d33-4a9e-8a91-75a0613b5722`

## Commons Lang

- `AbstractCircuitBreaker`: listeners see racing transitions out of order · 2026-11-14 · `8c497fe2-a9c0-4dd7-8f0f-6d7b304f25f4`
- Circuit breakers: a manual `open()`/`close()` racing a state check is undone · 2026-11-14 · `e7c17539-935d-4641-8680-be472131c126`

## logstash-logback-encoder

- When the server closes the connection in the middle of a batch, buffered events are reported as sent and silently lost · 2026-11-11 · `c79aa9a3-ae0c-49de-b03f-2e6dc0ab405b`
- Adding a listener while the TCP appender is sending makes it reconnect and send the same event twice · 2026-11-11 · `7d09d0d3-977f-4638-9781-0052f2c2982e`

## Brave

- One SpanHandler that throws silently stops every later handler, including the Zipkin reporter · 2026-11-11 · `a972c6e0-96b7-42ce-ac92-aff642905858`
- A span that is tagged after its end can stop the reporter's thread: known [#1280](https://github.com/openzipkin/brave/issues/1280) · 2026-11-11 · `0e891060-b098-4460-948a-62bbad75985a`
- BoundarySampler samples one boundary too many (double the rate at 0.0001), and CountingSampler truncates its rate (0.53 gives 52%) · 2026-11-11 · `9f1dabf8-0c1e-4fb6-a5ce-7db0ab9d99dd`

## Atomikos

- Resurrects finished transactions after a crash during a log checkpoint (the reopened partial log version isn't truncated) · 2026-11-12 · `39469a3d-ea59-4452-94b0-28fdfeb4bc13`
- Calls `afterCompletion` twice, on two threads, when a transaction times out during its commit · 2026-11-12 · `4662de97-338a-4f95-b8ec-3b68c868cb66`

## Commons IO

- ReversedLinesFileReader drops an empty line from a file without a trailing newline · 2026-11-10 · `5183c9f4-c3ee-4f2e-8d54-45a15673d141`
- `FileAlterationMonitor`: timed-out `stop()` then `start()` leaves the old thread spinning with duplicate events · 2026-11-14 · `5981a033-a64d-45c3-a098-386146764ed0`

## Failsafe

- A CircuitBreaker result recorded against a replaced state undoes an operator's open() or close() · 2026-11-11 · `021652cb-c89c-44dc-a8ca-a0329bb46ea6`
- After a sync Timeout interrupts one attempt, every later attempt treats any interrupt as its own: a real interrupt is swallowed and retries go on · 2026-11-11 · `49b27f38-69ef-4bde-b2f7-fcee591c362b`

## zipkin-reporter

- `flush()` returns before all spans are sent: known [#29](https://github.com/openzipkin/zipkin-reporter-java/issues/29) · 2026-11-11 · `d9df2a8a-078d-4d6d-b9ec-f44fa4cd1dfa`
- A span reported while close() runs is counted but never sent nor dropped; and close() of a never-used reporter waits its full timeout · 2026-11-11 · `a428ea86-4a89-4610-b8be-6784e64c6100`

## Lettuce

- Multi-database failover: a command dispatched during the switch is stranded on the old database · 2026-11-11 · `5512d5d6-f27d-4ab0-bd8a-08334e6f26d7`
- Failover circuit breaker: a failure counted in a replaced generation can open the re-closed breaker † · 2026-11-11 · `cb0ba3d6-d6da-4e1c-849e-942fb4d427c8`

## Apache Curator

- Recipes apply a write twice when its reply is lost · 2026-11-11 · `8db15e4f-eb54-4977-bff4-a72259303318`

## Dropwizard

- A Meter with SlidingTimeWindowMovingAverages loses marks made at a one-second boundary † · 2026-11-11 · `74f9a7a4-2321-47f3-9e81-7829c3cf0d70`

## Linux

- ext4: after a failed write-back a new page reads as zeros, though a later write and `fsync` succeed · 2026-12-27 · `e3629dcb-880f-4486-8544-a9a3db5d16fa`

## Caffeine

- Scheduled cleanup stops for good when the cache's Ticker reads slightly behind the scheduler's clock · 2026-11-11 · `3a83783f-2001-4880-adc4-7e09e5a524cb`
- An entry written while maintenance runs doesn't get its expiry scheduled; it waits for the next, possibly far, scheduled fire · 2026-11-11 · `159d70d9-427c-48c4-9630-3fc6fea169ea`
- One rejected hand-off of the scheduled cleanup to the cache's executor stops scheduled cleanup for good · 2026-11-11 · `166b63d9-bf26-42f4-a48e-e20599e725a0`
- An OutOfMemoryError in `put` leaves an entry the eviction policy never sees · 2026-10-22 · `444e148a-d33b-4505-b76a-082ef08e27a6`
- An OutOfMemoryError while the write buffer grows makes every later write spin forever · 2026-10-22 · `93994fc4-077b-4ace-94e5-f26918342e00`

## OkHttp

- A WebSocket fails with a ping timeout after the peer's close if the app closes more than one ping interval later · 2026-11-12 · `70523d1c-5ebd-4982-addb-13d66bf18a1c`
- A WebSocket reports onClosed before its own close frame is sent, then onFailure as well · 2026-11-12 · `644c52bf-cc90-48b8-8023-b9497a19168c`
- An open WebSocket takes a maxRequestsPerHost slot from ordinary calls to its host · 2026-11-12 · `cbe7023f-2b16-450d-96bc-dcdc030bd865`
- OkHttp 5.2+: the Dispatcher idle callback runs while calls are still running and queued · 2026-11-12 · `6fd8cb5d-2a9a-4483-9414-948fb667fa5d`
- The connection pool's cleanup task can be cancelled while a connection is pooled, so that idle connection is never evicted · 2026-11-12 · `6a645850-0c86-408d-9514-8ad76477ec74`

## Apache HttpCore 5

- A lease isn't served when a connection is discarded (`OFFLOCK` pool): known [#722](https://github.com/apache/httpcomponents-core/pull/722) (fixed in 5.5.1) · 2026-11-11 · `473a22ef-74f7-46d2-abe7-c15e56048e45`
- The OFFLOCK pool leaks a permit when a route's segment is cleaned up mid-lease · 2026-11-10 · `63901ae1-f5b0-49c6-afb7-76fb9cb98458`
- The OFFLOCK pool loses a wakeup, so a lease times out with a connection idle · 2026-11-10 · `bce48a7b-f7e4-4d6e-b228-cc920896e441`

## c3p0

- A pool reset during a checkout leaks that physical connection for good · 2026-11-12 · `02204d31-3ceb-4227-bbb1-6e626aea5d9e`
- A getConnection() waiting when unreturnedConnectionTimeout destroys the overdue connection is never served · 2026-11-12 · `c8351b5a-5931-4ecb-b5ec-010204a2b385`
- `Connection.abort()` on a pooled connection permanently costs the pool a slot · 2026-11-12 · `a90474a4-3e90-44f0-a698-3c077f818f84`

## OpenJ9

- ReferenceQueue: remove() returns null when two threads wait in it · 2026-12-26 · `fe70aaec-f5f9-46c3-9d36-807e38c4a586`
- Endless recursion becomes a loop: known [#24550](https://github.com/eclipse-openj9/openj9/issues/24550) · 2026-12-25 · `c61e4a41-dd1f-451e-92f5-ed2b2f9d4307`
- System.in: a virtual thread that reads it keeps its carrier · 2026-12-26 · `ffb9bf83-19d5-4077-a514-24f72556a1bf`

## Vert.x

- Closing a named WorkerExecutor with an ordered task queued behind the context's own executeBlocking kills a worker thread and stalls the context's ordered executeBlocking queue for good · 2026-11-11 · `e2bd7b76-1e4f-4fa9-862a-10904189a39e`
- A periodic timer stops for good, silently, when one tick's exception escapes; cancelTimer still returns true · 2026-11-11 · `77affe65-05a4-4e24-a18c-d47324ea8925`
- A deployVerticle racing vertx.close() starts the verticle, and close completes with it still deployed (its stop() never runs) · 2026-11-11 · `219175d0-dad8-4bd9-99d6-ca1b24fed5d3`
- Undeploying a worker verticle while a task runs lets a later task run concurrently on the same worker context · 2026-11-11 · `77459a88-805b-4048-804d-c6342a4901d2`

## Jetty

- `HttpClient`: `Request.abort()` racing `send()` is lost (request waits past its timeout, or NPE and the listener is never called) · 2026-11-14 · `ebc827ea-67a1-4a20-a1b1-4bd9f2756c49`
- `QueuedThreadPool.execute` racing `stop()` strands a job (neither run nor closed) · 2026-11-14 · `d2ea4517-4367-40c3-8f6a-f71e83e08d84`
- `ReservedThreadExecutor.stop()` interrupts the next job · 2026-11-14 · `2c837724-7270-4b85-955e-813bf664c2e3`
- A `NullPointerException` when an idle timeout cancels a pending write: known [#16092](https://github.com/jetty/jetty.project/issues/16092) (fixed) · 2026-11-12 · `06c60484-a059-4bbc-aa94-6122a7f61298`

## cats-effect

- `Dispatcher`: submissions during release are accepted and never run, with no error · 2026-11-13 · `62558c58-b9d0-4fff-b143-b40fe9f6fc73`
- Work given to a parallel `Dispatcher` just before its release is dropped: known [#3506](https://github.com/typelevel/cats-effect/issues/3506) · 2026-11-13 · `c17db81f-459b-4007-8e09-37db169ab9a4`

## HikariCP

- With `minimumIdle=0` a waiting `getConnection()` isn't served: known [#906](https://github.com/brettwooldridge/HikariCP/issues/906) · 2026-11-12 · `2a831487-c114-44ec-877e-eac6ca9e2001`
- `close()` stalls for 10 seconds when a connection is closing during shutdown · 2026-11-10 · `ac098740-a975-48b1-b407-7edba2ec4c34`

## gRPC Java

- In-process transport: a call cancelled after the server closed never gets `onClose`, so hedged calls hang · 2026-11-11 · `7546b76c-bd2d-4483-89c8-8ddf1d7ff1cb`

## pgjdbc

- The timeout of one query can cancel the next query on the statement · 2026-11-10 · `8e59e0f1-a176-4f9d-ba1e-5440e1da03d9`

## Disruptor

- `halt()`/`shutdown()` while a handler group starts can leave a handler thread running (blocked, or spinning with busy-spin) · 2026-11-13 · `4815be47-aeb7-4b13-bebc-7d7a5152f2f7`

## JeroMQ

- Closing a context can print a `ClosedChannelException` and its stack trace, though nothing went wrong · 2026-12-27 · `a2e4ac68-8cc9-4477-bc4f-b62bcff6fe7b`

## Narayana

- `TransactionReaper.terminate(false)` can spin forever and flood the log when transactions are still running · 2026-11-11 · `450db6c4-8e28-4101-8649-10db79936eb6`

## ActiveMQ

- Two threads can change a subscription's list of dispatched messages at once · 2026-12-23 · `ff2b8f44-173b-4cba-95d4-b31c3dda6fdd`

## Bucket4j

- Reports a refill wait that is too short (rounded down), so callers that sleep for it are refused again with "wait 0" · 2026-11-11 · `a09b7e7a-796b-494e-82c2-7bac8ec94afc`

## jcstress

- The sample `AdvancedJMM_10_WrongListReleaseOrder` catches the wrong exception † · 2026-12-22 · `4a9caff9-bede-4fad-8acc-430a5c9eebd1`
