import java.util.*;
import java.util.concurrent.*;
import org.quartz.*;
import org.quartz.impl.StdSchedulerFactory;

public class Quartz {
    static final CountDownLatch LEFT = new CountDownLatch(4);
    static final Queue<String> SAID = new ConcurrentLinkedQueue<>();
    public static class J implements Job {
        @Override public void execute(JobExecutionContext c) { SAID.add(c.getJobDetail().getKey().getName()); LEFT.countDown(); }
    }

    public static void main(String[] a) throws Exception {
        Properties p = new Properties();
        p.setProperty("org.quartz.threadPool.threadCount", "2");
        p.setProperty("org.quartz.scheduler.skipUpdateCheck", "true");
        Scheduler s = new StdSchedulerFactory(p).getScheduler();
        s.start();
        s.scheduleJob(JobBuilder.newJob(J.class).withIdentity("often").build(),
                TriggerBuilder.newTrigger().withSchedule(SimpleScheduleBuilder.simpleSchedule().withIntervalInMilliseconds(50).withRepeatCount(2)).build());
        s.scheduleJob(JobBuilder.newJob(J.class).withIdentity("late").build(), TriggerBuilder.newTrigger().startAt(new Date(System.currentTimeMillis() + 500)).build());
        LEFT.await();
        s.shutdown(true);
        System.out.println(SAID + " " + s.isShutdown());
        var cron = new CronExpression("0 15 10 ? * MON-FRI");
        cron.setTimeZone(TimeZone.getTimeZone("UTC"));
        System.out.println(cron.getNextValidTimeAfter(new Date(0)).getTime());
    }
}
