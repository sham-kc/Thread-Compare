import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

public class VirtualThreadsDemo {

    // Usage:
    //   java VirtualThreadsDemo [taskCount] [ioMillis] [cpuWork]
    //
    // Examples:
    //   java VirtualThreadsDemo 20000 50 2000
    //   java VirtualThreadsDemo 100000 30 1500
    //
    public static void main(String[] args) throws Exception {
        int taskCount = arg(args, 0, 20_000);
        int ioMillis  = arg(args, 1, 50);     // simulated blocking "IO"
        int cpuWork   = arg(args, 2, 2_000);  // simulated CPU

        System.out.printf("=== Virtual threads demo (JDK 21) ===%n");
        System.out.printf("taskCount=%d ioMillis=%d cpuWork=%d%n",
                taskCount, ioMillis, cpuWork);

        ThreadMXBean mx = ManagementFactory.getThreadMXBean();

        AtomicInteger inFlight = new AtomicInteger(0);
        AtomicInteger maxInFlight = new AtomicInteger(0);
        LongAdder completed = new LongAdder();

        Instant start = Instant.now();
        int startThreadCount = mx.getThreadCount();
        int startPeak = mx.getPeakThreadCount();

        // Virtual-thread-per-task executor (JDK 21+)
        try (ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor()) {

            // We'll use a CompletionService to gather results without storing all Futures.
            CompletionService<Void> cs = new ExecutorCompletionService<>(exec);

            for (int i = 0; i < taskCount; i++) {
                final int id = i;
                cs.submit(() -> {
                    int now = inFlight.incrementAndGet();
                    maxInFlight.accumulateAndGet(now, Math::max);

                    // Name is handy for debugging (optional)
                    // Thread.currentThread().setName("vt-" + id);

                    try {
                        burnCpu(cpuWork, id);
                        Thread.sleep(ioMillis); // blocks the *virtual* thread; carrier threads can run others
                        completed.increment();
                    } finally {
                        inFlight.decrementAndGet();
                    }
                    return null;
                });

                if ((i + 1) % Math.max(1_000, taskCount / 20) == 0) {
                    System.out.printf("submitted=%d inFlight=%d completed=%d threads=%d peak=%d%n",
                            (i + 1),
                            inFlight.get(),
                            completed.sum(),
                            mx.getThreadCount(),
                            mx.getPeakThreadCount());
                }
            }

            // Drain completions
            for (int i = 0; i < taskCount; i++) {
                cs.take(); // waits for each task to finish
            }
        }

        Instant end = Instant.now();

        System.out.println();
        System.out.printf("elapsed=%s%n", Duration.between(start, end));
        System.out.printf("completed=%d maxInFlight=%d%n", completed.sum(), maxInFlight.get());
        System.out.printf("threads: start=%d end=%d peak(before=%d, after=%d)%n",
                startThreadCount, mx.getThreadCount(), startPeak, mx.getPeakThreadCount());

        System.out.println("Note: With virtual threads, many blocking tasks can be in-flight without needing huge OS thread pools.");
    }

    private static void burnCpu(int steps, int seed) {
        long x = 0x9E3779B97F4A7C15L ^ seed;
        for (int i = 0; i < steps; i++) {
            x ^= (x << 13);
            x ^= (x >>> 7);
            x ^= (x << 17);
        }
        if (x == 42) System.out.print("");
    }

    private static int arg(String[] args, int idx, int def) {
        if (args.length <= idx) return def;
        return Integer.parseInt(args[idx]);
    }
}
