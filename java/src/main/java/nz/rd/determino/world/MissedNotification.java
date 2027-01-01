package nz.rd.determino.world;

/**
 * A thread that waits for a notification which came before it waited: an entry of {@link World#missedNotifications}.
 *
 * @param thread the thread that waits
 * @param monitor the object or the {@code Condition} that it waits on, such as {@code shop.Till@4711}
 * @param location where the program waits, such as {@code shop.Till.await:15}
 * @param notification the last notification of the monitor, when no thread was waiting: {@code NOTIFY}, also for {@code notifyAll}, or
 *     {@code SIGNAL}
 */
public record MissedNotification(EmulatedThread thread, String monitor, String location, Race.Access notification) {
    @Override
    public String toString() {
        return thread.name().orElse(thread.id()) + " is waiting on " + monitor + " at " + location + ", last "
                + (notification.op() == Race.Op.SIGNAL ? "signalled" : "notified") + " by " + notification.threadName() + " at "
                + notification.location() + ", step " + notification.step() + ", while no thread was waiting";
    }
}
