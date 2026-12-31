import com.github.kagkarlsson.scheduler.*;
import com.github.kagkarlsson.scheduler.task.helper.*;
import com.github.kagkarlsson.scheduler.task.schedule.FixedDelay;
import com.zaxxer.hikari.*;
import java.time.*;
import java.util.concurrent.*;

/** Work kept in a table: one that comes back, one asked for once. */
public class DbSchedulers {
    public static void main(String[] a) throws Exception {
        HikariConfig h = new HikariConfig(); h.setJdbcUrl("jdbc:h2:mem:s;DB_CLOSE_DELAY=-1");
        try (HikariDataSource d = new HikariDataSource(h); var c = d.getConnection()) {
            c.createStatement().execute("create table scheduled_tasks (task_name varchar(100), task_instance varchar(100), task_data blob, execution_time timestamp(9) with time zone, picked boolean, picked_by varchar(50), last_success timestamp(9) with time zone, last_failure timestamp(9) with time zone, consecutive_failures int, last_heartbeat timestamp(9) with time zone, version bigint, primary key (task_name, task_instance))");
            CountDownLatch often = new CountDownLatch(3), once = new CountDownLatch(1);
            RecurringTask<Void> r = Tasks.recurring("often", FixedDelay.of(Duration.ofMillis(100))).execute((i, x) -> often.countDown());
            OneTimeTask<String> o = Tasks.oneTime("once", String.class).execute((i, x) -> { System.out.println("once " + i.getId() + " " + i.getData()); once.countDown(); });
            Scheduler s = Scheduler.create(d, o).startTasks(r).threads(2).pollingInterval(Duration.ofMillis(50)).build();
            s.start();
            s.schedule(o.instance("7", "data"), Instant.now().plusMillis(100));
            once.await(); often.await();
            System.out.println("three times");
            s.stop();
        }
        System.exit(0);
    }
}
