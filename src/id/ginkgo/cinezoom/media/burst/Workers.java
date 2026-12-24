package id.ginkgo.cinezoom.media.burst;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Splits picture work over the processor cores. */
final class Workers implements AutoCloseable {
    interface Strip {
        void run(int from, int to);
    }

    private final ExecutorService pool;

    Workers(int threads) {
        pool = Executors.newFixedThreadPool(threads);
    }

    void strips(int total, int size, Strip work) {
        List<Future<?>> parts = new ArrayList<>();
        for (int from = 0; from < total; from += size) {
            final int start = from;
            final int end = Math.min(total, from + size);
            parts.add(pool.submit(() -> work.run(start, end)));
        }
        try {
            for (Future<?> part : parts) part.get();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof OutOfMemoryError) throw (OutOfMemoryError) e.getCause();
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        pool.shutdownNow();
    }
}
