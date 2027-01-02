package kinkin.aeternum.resourcepack;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 自托管材质包 HTTP 服务：固定内容寻址路径、只读字节缓存、有界下载池与异步收尾。
 *
 * <p>HTTP 报文解析与响应行/头部格式化交给 JDK {@link HttpServer}；每个请求的交换处理在
 * 虚拟线程上运行，真正的 ZIP 响应写入提交到有界 {@link ThreadPoolExecutor}（核心线程数
 * {@code worker_threads}、最大线程数 {@code max_concurrent_downloads}、队列上限
 * {@code max_pending_requests}）。队列满导致提交被拒时，由持有 {@link HttpExchange} 的
 * 处理线程直接返回 503，因此不需要像直接让 HttpServer 执行器拒单那样被迫断连。所有请求
 * 共享启动时校验过的只读 ZIP 字节，不重新压缩或计算哈希；下载工作线程不访问 Bukkit API。</p>
 */
public final class SelfHostedPackServer {
    private static final long ERROR_LOG_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(60);
    private static final long SHUTDOWN_GRACE_SECONDS = 5;
    private static final String ZIP_CONTENT_TYPE = "application/zip";
    private static final String IMMUTABLE_CACHE_CONTROL = "public, max-age=31536000, immutable";
    private static final String TEXT_CONTENT_TYPE = "text/plain; charset=utf-8";

    private final String bindAddress;
    private final int requestedPort;
    private final int workerThreads;
    private final int maxConcurrentDownloads;
    private final int maxPendingRequests;
    private final String sha1;
    private final String expectedPath;
    private final Logger logger;
    private volatile byte[] cachedPack;
    private volatile boolean running;
    private volatile boolean stopping;
    private volatile HttpServer server;
    private volatile ThreadPoolExecutor downloadPool;
    private volatile ExecutorService exchangeExecutor;
    private volatile Thread shutdownThread;
    private final AtomicLong nextErrorLogNanos = new AtomicLong(0L);
    private final AtomicLong suppressedErrors = new AtomicLong(0L);
    private final AtomicInteger threadSequence = new AtomicInteger(0);

    /**
     * 创建尚未监听的服务实例；{@code port} 可为 0（测试用临时端口）。
     */
    public SelfHostedPackServer(String bindAddress, int port, int workerThreads,
                                int maxConcurrentDownloads, int maxPendingRequests,
                                String sha1, byte[] packBytes, Logger logger) {
        if (bindAddress == null || bindAddress.isBlank()) {
            throw new IllegalArgumentException("bindAddress must not be blank");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port out of range: " + port);
        }
        if (workerThreads < 1 || maxConcurrentDownloads < 1 || maxPendingRequests < 1
                || workerThreads > maxConcurrentDownloads) {
            throw new IllegalArgumentException("invalid HTTP worker limits");
        }
        if (sha1 == null || !sha1.matches("^[0-9a-f]{40}$")) {
            throw new IllegalArgumentException("sha1 must be 40 lowercase hexadecimal characters");
        }
        if (packBytes == null || packBytes.length == 0) {
            throw new IllegalArgumentException("packBytes must not be empty");
        }
        this.bindAddress = bindAddress;
        this.requestedPort = port;
        this.workerThreads = workerThreads;
        this.maxConcurrentDownloads = maxConcurrentDownloads;
        this.maxPendingRequests = maxPendingRequests;
        this.sha1 = sha1;
        this.expectedPath = "/packs/" + sha1 + ".zip";
        this.cachedPack = packBytes;
        this.logger = logger;
    }

    /**
     * 绑定地址、创建下载池与虚拟线程处理执行器并启动监听。失败时释放已创建资源并抛出异常。
     */
    public synchronized void start() throws IOException {
        if (this.running) {
            return;
        }
        if (this.stopping) {
            throw new IllegalStateException("server has already been stopped");
        }
        HttpServer created = null;
        ThreadPoolExecutor pool = null;
        ExecutorService exchanges = null;
        try {
            InetSocketAddress address = new InetSocketAddress(
                    InetAddress.getByName(this.bindAddress), this.requestedPort);
            created = HttpServer.create(address, 64);
            pool = new ThreadPoolExecutor(
                    this.workerThreads,
                    this.maxConcurrentDownloads,
                    60L,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(this.maxPendingRequests),
                    new WorkerThreadFactory(),
                    new ThreadPoolExecutor.AbortPolicy());
            pool.allowCoreThreadTimeOut(true);
            exchanges = Executors.newThreadPerTaskExecutor(
                    Thread.ofVirtual()
                            .name("AeternumSeasons-PackHTTP-Handler-", 0)
                            .factory());
            created.setExecutor(exchanges);
            created.createContext("/", this::handleExchange);
            this.downloadPool = pool;
            this.exchangeExecutor = exchanges;
            this.server = created;
            this.running = true;
            created.start();
        } catch (IOException | RuntimeException error) {
            this.running = false;
            this.server = null;
            this.downloadPool = null;
            this.exchangeExecutor = null;
            if (created != null) {
                try {
                    created.stop(0);
                } catch (RuntimeException ignored) {
                    // 关闭失败不影响向上抛出原始错误。
                }
            }
            if (pool != null) {
                pool.shutdownNow();
            }
            if (exchanges != null) {
                exchanges.shutdownNow();
            }
            if (error instanceof IOException io) {
                throw io;
            }
            throw new IOException(error);
        }
    }

    /**
     * 实际绑定的端口；尚未启动或已停止时为配置端口。
     */
    public int boundPort() {
        HttpServer current = this.server;
        return current == null ? this.requestedPort : current.getAddress().getPort();
    }

    public boolean isRunning() {
        return this.running && !this.stopping && this.server != null;
    }

    /**
     * 处理一次 HTTP 交换：校验方法/路径，校验通过后把响应写入提交到有界下载池。
     */
    private void handleExchange(HttpExchange exchange) {
        try {
            String method = exchange.getRequestMethod();
            boolean head = "HEAD".equals(method);
            if (!"GET".equals(method) && !head) {
                this.sendText(exchange, 405, "Method Not Allowed", true, "Allow: GET, HEAD");
                return;
            }
            URI uri = exchange.getRequestURI();
            if (uri.getScheme() != null || uri.getRawAuthority() != null
                    || uri.getRawQuery() != null || !this.expectedPath.equals(uri.getRawPath())) {
                this.sendText(exchange, 404, "Not Found", !head);
                return;
            }
            byte[] pack = this.cachedPack;
            if (this.stopping || pack == null) {
                if (!this.stopping) {
                    this.logRateLimited("resource pack cache is unavailable", null);
                }
                this.sendText(exchange, 503, "Service Unavailable", !head, "Retry-After: 1");
                return;
            }
            ThreadPoolExecutor pool = this.downloadPool;
            if (pool == null) {
                this.sendText(exchange, 503, "Service Unavailable", !head, "Retry-After: 1");
                return;
            }
            DownloadTask task = new DownloadTask(exchange, pack, head);
            try {
                pool.execute(task);
            } catch (RejectedExecutionException overloaded) {
                this.logRateLimited(
                        "rejected resource pack request because the HTTP queue is full", null);
                this.sendText(exchange, 503, "Service Unavailable", !head, "Retry-After: 1");
                return;
            }
            task.await();
        } catch (Throwable error) {
            if (this.running) {
                this.logRateLimited("resource pack request failed", error);
            }
        } finally {
            try {
                exchange.close();
            } catch (RuntimeException ignored) {
                // 连接可能已被客户端或停止流程关闭。
            }
        }
    }

    /**
     * 发送不进入下载池的小型文本响应；成功资源请求才使用长期缓存头。
     */
    private void sendText(HttpExchange exchange, int status, String message, boolean includeBody,
                          String... extraHeaders) throws IOException {
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", TEXT_CONTENT_TYPE);
        headers.set("Cache-Control", "no-store");
        for (String header : extraHeaders) {
            int colon = header.indexOf(':');
            if (colon > 0) {
                headers.set(header.substring(0, colon).trim(), header.substring(colon + 1).trim());
            }
        }
        byte[] body = message.getBytes(StandardCharsets.US_ASCII);
        if (includeBody) {
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        } else {
            headers.set("Content-Length", String.valueOf(body.length));
            exchange.sendResponseHeaders(status, -1);
        }
    }

    /**
     * 停止监听并异步收尾：立即拒绝新请求，后台调用 {@link HttpServer#stop(int)} 给在途交换
     * 有限收尾时间，再关闭下载池/虚拟线程执行器并释放缓存。调用线程不等待下载结束。
     */
    public void stop() {
        HttpServer current;
        ThreadPoolExecutor pool;
        ExecutorService exchanges;
        synchronized (this) {
            if (this.stopping) {
                return;
            }
            this.stopping = true;
            this.running = false;
            current = this.server;
            this.server = null;
            pool = this.downloadPool;
            this.downloadPool = null;
            exchanges = this.exchangeExecutor;
            this.exchangeExecutor = null;
        }
        if (current == null) {
            if (pool != null) {
                this.cancelQueuedTasks(pool.shutdownNow());
            }
            if (exchanges != null) {
                exchanges.shutdownNow();
            }
            this.cachedPack = null;
            return;
        }
        Thread reaper = new Thread(() -> this.shutdown(current, pool, exchanges),
                "AeternumSeasons-PackHTTP-Shutdown");
        reaper.setDaemon(true);
        this.shutdownThread = reaper;
        reaper.start();
    }

    /**
     * 供测试等待异步关闭完成；生产代码无需调用。
     */
    public boolean awaitStopped(long timeoutMillis) {
        Thread reaper = this.shutdownThread;
        if (reaper == null) {
            return this.stopping;
        }
        try {
            reaper.join(timeoutMillis);
            return !reaper.isAlive();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void shutdown(HttpServer serverToStop, ThreadPoolExecutor pool, ExecutorService exchanges) {
        try {
            if (pool != null) {
                this.cancelQueuedTasks(this.drainQueue(pool));
            }
            try {
                serverToStop.stop((int) SHUTDOWN_GRACE_SECONDS);
            } catch (RuntimeException error) {
                this.logRateLimited("could not stop resource pack HTTP server cleanly", error);
            }
            if (pool != null) {
                this.cancelQueuedTasks(pool.shutdownNow());
                try {
                    pool.awaitTermination(1, TimeUnit.SECONDS);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
            }
            if (exchanges != null) {
                exchanges.shutdownNow();
                try {
                    exchanges.awaitTermination(1, TimeUnit.SECONDS);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
            }
        } finally {
            if (pool != null && !pool.isTerminated()) {
                this.cancelQueuedTasks(pool.shutdownNow());
            }
            if (exchanges != null && !exchanges.isShutdown()) {
                exchanges.shutdownNow();
            }
            this.cachedPack = null;
        }
    }

    private void cancelQueuedTasks(List<Runnable> queued) {
        for (Runnable runnable : queued) {
            if (runnable instanceof DownloadTask task) {
                task.cancel();
            }
        }
    }

    private List<Runnable> drainQueue(ThreadPoolExecutor pool) {
        List<Runnable> queued = new ArrayList<>();
        pool.getQueue().drainTo(queued);
        return queued;
    }

    /**
     * 单个下载响应任务：在有界平台线程池中写响应，完成后唤醒等待中的虚拟处理线程。
     */
    private final class DownloadTask implements Runnable {
        private final HttpExchange exchange;
        private final byte[] pack;
        private final boolean head;
        private final CountDownLatch done = new CountDownLatch(1);

        private DownloadTask(HttpExchange exchange, byte[] pack, boolean head) {
            this.exchange = exchange;
            this.pack = pack;
            this.head = head;
        }

        @Override
        public void run() {
            try {
                Headers headers = this.exchange.getResponseHeaders();
                headers.set("Content-Type", ZIP_CONTENT_TYPE);
                headers.set("ETag", "\"" + SelfHostedPackServer.this.sha1 + "\"");
                headers.set("Cache-Control", IMMUTABLE_CACHE_CONTROL);
                if (this.head) {
                    headers.set("Content-Length", String.valueOf(this.pack.length));
                    this.exchange.sendResponseHeaders(200, -1);
                } else {
                    this.exchange.sendResponseHeaders(200, this.pack.length);
                    try (OutputStream output = this.exchange.getResponseBody()) {
                        output.write(this.pack);
                    }
                }
            } catch (Throwable error) {
                if (SelfHostedPackServer.this.running) {
                    SelfHostedPackServer.this.logRateLimited("resource pack response failed", error);
                }
            } finally {
                this.done.countDown();
            }
        }

        /**
         * 未开始执行的任务在关闭被取消时只需唤醒处理线程，让其关闭交换。
         */
        private void cancel() {
            this.done.countDown();
        }

        private void await() {
            boolean interrupted = false;
            while (true) {
                try {
                    this.done.await();
                    break;
                } catch (InterruptedException error) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void logRateLimited(String message, Throwable error) {
        long now = System.nanoTime();
        long next = this.nextErrorLogNanos.get();
        if (now < next) {
            this.suppressedErrors.incrementAndGet();
            return;
        }
        if (this.nextErrorLogNanos.compareAndSet(next, now + ERROR_LOG_INTERVAL_NANOS)) {
            long suppressed = this.suppressedErrors.getAndSet(0L);
            String suffix = suppressed > 0 ? " (suppressed " + suppressed + " similar messages)" : "";
            if (error == null) {
                this.logger.warning("[AeternumSeasons] " + message + suffix);
            } else {
                this.logger.log(Level.WARNING, "[AeternumSeasons] " + message + suffix, error);
            }
        } else {
            this.suppressedErrors.incrementAndGet();
        }
    }

    /**
     * 有界工作线程工厂；线程为守护线程并带固定前缀便于排查泄漏。
     */
    private final class WorkerThreadFactory implements ThreadFactory {
        @Override
        public Thread newThread(Runnable task) {
            Thread thread = new Thread(task,
                    "AeternumSeasons-PackHTTP-Worker-"
                            + SelfHostedPackServer.this.threadSequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
