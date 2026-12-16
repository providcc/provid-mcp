package cc.provid.mcp.data.application;

import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.data.core.spi.JdbcDialect;

import java.sql.*;
import java.util.concurrent.*;
import java.util.function.*;

// Each call owns one worker, including queueing, permission checks and comparison windows.
public final class QueryTask {
    private final String user;
    private final Thread worker;
    private volatile Connection connection;
    private volatile JdbcDialect dialect;
    private volatile String cancelled;
    private static final ConcurrentMap<Thread, QueryTask> active = new ConcurrentHashMap<>();

    private QueryTask(String user, Thread worker) {
        this.user = user;
        this.worker = worker;
    }

    public static void attach(Connection c, JdbcDialect dialect) {
        var task = active.get(Thread.currentThread());
        if (task == null) return;
        task.dialect = dialect;
        task.connection = c;
        if (c != null && task.cancelled != null) throw new Problem(503, task.cancelled);
    }

    public static void revoke(String user) {
        active.values()
                .forEach(
                        t -> {
                            if (t.user.equals(user)) t.stop("CANCELLED");
                        });
    }

    private void stop(String reason) {
        cancelled = reason;
        worker.interrupt();
        var c = connection;
        var d = dialect;
        if (c != null) {
            try {
                if (d != null) d.cancel(c);
                else c.abort(Thread::startVirtualThread);
            } catch (SQLException ignored) {
                /* Result is discarded even when abort is unsupported. */
            }
        }
    }

    public static <T> T run(
            String user, long millis, BooleanSupplier connected, Callable<T> operation) {
        var result = new FutureTask<T>(operation);
        Thread thread = Thread.ofVirtual().unstarted(result);
        var task = new QueryTask(user, thread);
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        active.put(thread, task);
        thread.start();
        try {
            while (true) {
                long left = end - System.nanoTime();
                if (left <= 0) {
                    task.stop("QUERY_TIMEOUT");
                    throw new Problem(504, "QUERY_TIMEOUT");
                }
                try {
                    T value = result.get(Math.min(left, 500_000_000L), TimeUnit.NANOSECONDS);
                    if (task.cancelled != null) throw new Problem(503, task.cancelled);
                    return value;
                } catch (TimeoutException e) {
                    if (task.cancelled != null) throw new Problem(503, task.cancelled);
                    if (!connected.getAsBoolean()) {
                        task.stop("CLIENT_DISCONNECTED");
                        throw new Problem(499, "CLIENT_DISCONNECTED");
                    }
                }
            }
        } catch (InterruptedException e) {
            task.stop("CANCELLED");
            Thread.currentThread().interrupt();
            throw new Problem(503, "CANCELLED");
        } catch (ExecutionException e) {
            if (task.cancelled != null) throw new Problem(503, task.cancelled);
            if (e.getCause() instanceof Problem p) throw p;
            throw new Problem(503, "QUERY_FAILED");
        } finally {
            active.remove(thread);
        }
    }
}
