package ai.muse.passport;
import java.util.concurrent.TimeUnit;

/** Repeats a download that failed for a passing reason, within a total time budget. */
final class Retry {
    interface Attempt {void run(long remainingMillis) throws Exception;}
    interface Check {void run() throws InterruptedException;}
    interface Permanent {}
    private Retry(){}

    static void run(long budgetMillis,long[] delays,Check check,Attempt attempt) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(budgetMillis);
        for(int i=0;;i++) {
            check.run();
            try{attempt.run(Math.max(1,left(deadline)));return;}
            catch(Exception e) {
                check.run();
                if(e instanceof Permanent || e instanceof InterruptedException || i>=delays.length || left(deadline)<=delays[i])throw e;
                for(long until=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(delays[i]);System.nanoTime()<until;){check.run();Thread.sleep(20);}
            }
        }
    }
    private static long left(long deadline){return TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime());}
}
