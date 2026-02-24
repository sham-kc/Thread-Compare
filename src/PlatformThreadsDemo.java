import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

public class PlatformThreadsDemo {

    // Usage:
    //   java PlatformThreadsDemo [taskCount] [poolSize] [ioMillis] [cpuWork]
    //
    // Examples:
    //   java PlatformThreadsDemo 20000 200 50 2000
    //   java PlatformThreadsDemo 50000 300 30 1500
    //
    public static void main(String[] args) throws Exception {
        int taskCount = arg(args, 0, 20_000);
        int poolSize  = arg(args, 1, 200);
        int ioMillis  = arg(args, 2, 50);     // simulated blocking "IO"
        int cpuWork   = arg(args, 3, 2_000);  // simulated CPU

        System.out.printf("=== Platform threads demo (fixed pool) ===%n");
        System.out.printf("taskCount=%d poolSize=%d ioMillis=%d cpuWork=%d%n",
                taskCount, poolSize, ioMillis, cpuWork);

        ThreadMXBean mx = ManagementFactory.getThreadMXBean();

        AtomicInteger inFlight = new AtomicInteger(0);
        AtomicInteger maxInFlight = new AtomicInteger(0);
        LongAdder completed = new LongAdder();

        // Bounded queue -> shows backpressure (tasks will queue up)
        BlockingQueue<Runnable> queue = new ArrayBlockingQueue<>(Math.max(1_000, poolSize * 50));

        ThreadFactory tf = r -> {
            Thread t = new Thread(r);
            t.setName("platform-worker-" + t.threadId());
            t.setDaemon(true);
            return t;
        };

        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                poolSize,
                poolSize,
                0L,
                TimeUnit.MILLISECONDS,
                queue,
                tf,
                new ThreadPoolExecutor.CallerRunsPolicy() // if queue full, caller runs (throttles submitter)
        );

        Instant start = Instant.now();
        int startThreadCount = mx.getThreadCount();
        int startPeak = mx.getPeakThreadCount();

        // submit tasks
        for (int i = 0; i < taskCount; i++) {
            final int id = i;
            exec.execute(() -> {
                int now = inFlight.incrementAndGet();
                maxInFlight.accumulateAndGet(now, Math::max);
                try {
                    // Simulate "fan-out work": small CPU + blocking call.
                    burnCpu(cpuWork, id);
                    Thread.sleep(ioMillis); // blocks a platform thread
                    completed.increment();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    inFlight.decrementAndGet();
                }
            });

            // lightweight progress without flooding logs
            if ((i + 1) % Math.max(1_000, taskCount / 20) == 0) {
                System.out.printf("submitted=%d queued=%d active=%d completed=%d threads=%d peak=%d%n",
                        (i + 1),
                        exec.getQueue().size(),
                        exec.getActiveCount(),
                        completed.sum(),
                        mx.getThreadCount(),
                        mx.getPeakThreadCount());
            }
        }

        exec.shutdown();
        boolean finished = exec.awaitTermination(30, TimeUnit.MINUTES);
        Instant end = Instant.now();

        System.out.println();
        System.out.printf("finished=%s elapsed=%s%n", finished, Duration.between(start, end));
        System.out.printf("completed=%d maxInFlight=%d%n", completed.sum(), maxInFlight.get());
        System.out.printf("threads: start=%d end=%d peak(before=%d, after=%d)%n",
                startThreadCount, mx.getThreadCount(), startPeak, mx.getPeakThreadCount());

        System.out.println("Note: With platform threads, blocking sleep ties up workers; concurrency is bounded by pool size.");
    }

    private static void burnCpu(int steps, int seed) {
        // deterministic-ish CPU work (no JIT elimination easily)
        long x = 0x9E3779B97F4A7C15L ^ seed;
        for (int i = 0; i < steps; i++) {
            x ^= (x << 13);
            x ^= (x >>> 7);
            x ^= (x << 17);
        }
        if (x == 42) System.out.print(""); // keep x "used"
    }

    private static int arg(String[] args, int idx, int def) {
        if (args.length <= idx) return def;
        return Integer.parseInt(args[idx]);
    }
}
