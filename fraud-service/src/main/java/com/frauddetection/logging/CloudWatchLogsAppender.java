package com.frauddetection.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.encoder.Encoder;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.cloudwatchlogs.CloudWatchLogsClient;
import software.amazon.awssdk.services.cloudwatchlogs.CloudWatchLogsClientBuilder;
import software.amazon.awssdk.services.cloudwatchlogs.model.CreateLogGroupRequest;
import software.amazon.awssdk.services.cloudwatchlogs.model.CreateLogStreamRequest;
import software.amazon.awssdk.services.cloudwatchlogs.model.InputLogEvent;
import software.amazon.awssdk.services.cloudwatchlogs.model.PutLogEventsRequest;
import software.amazon.awssdk.services.cloudwatchlogs.model.ResourceAlreadyExistsException;

import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Ships Logback events to CloudWatch Logs asynchronously.
 *
 * <p>The appender is deliberately independent of the Spring application
 * context so that bootstrap failures and other early log events are shipped
 * as well. When no log group is configured the appender stays disabled and
 * console logging remains the only sink.</p>
 */
public class CloudWatchLogsAppender extends AppenderBase<ILoggingEvent> {

    private static final int MAX_BATCH_EVENTS = 500;
    private static final int MAX_EVENT_BYTES = 256 * 1024;
    private static final int MAX_BATCH_BYTES = 900_000;
    private static final int MAX_QUEUE_EVENTS = 20_000;

    private final BlockingQueue<InputLogEvent> queue = new LinkedBlockingQueue<>(MAX_QUEUE_EVENTS);
    private final AtomicLong droppedEvents = new AtomicLong();
    private final Object enqueueLock = new Object();

    private String logGroup;
    private String logStreamPrefix = "fraud-detection";
    private String region = "us-east-1";
    private String endpointOverride;
    private long flushIntervalMillis = 1_000;
    private Encoder<ILoggingEvent> encoder;

    private CloudWatchLogsClient client;
    private Thread shippingThread;
    private volatile boolean running;
    private String logStreamName;
    private long lastTimestamp;

    public void setLogGroup(String logGroup) {
        this.logGroup = logGroup;
    }

    public void setLogStreamPrefix(String logStreamPrefix) {
        this.logStreamPrefix = logStreamPrefix;
    }

    public void setRegion(String region) {
        this.region = region;
    }

    public void setEndpointOverride(String endpointOverride) {
        this.endpointOverride = endpointOverride;
    }

    public void setFlushIntervalMillis(long flushIntervalMillis) {
        this.flushIntervalMillis = flushIntervalMillis;
    }

    public void setEncoder(Encoder<ILoggingEvent> encoder) {
        this.encoder = encoder;
    }

    @Override
    public void start() {
        if (!StringUtils.hasText(logGroup)) {
            addInfo("CloudWatch logging is disabled because no log group was configured");
            return;
        }
        if (encoder == null) {
            addError("CloudWatch logging is disabled because no encoder was configured");
            return;
        }

        try {
            encoder.setContext(getContext());
            encoder.start();

            if (client == null) {
                CloudWatchLogsClientBuilder builder = CloudWatchLogsClient.builder()
                        .region(Region.of(StringUtils.hasText(region) ? region : "us-east-1"));
                if (StringUtils.hasText(endpointOverride)) {
                    builder.endpointOverride(URI.create(endpointOverride));
                }
                client = builder.build();
            }

            ensureLogGroup();
            logStreamName = trimSlashes(logStreamPrefix) + "/" + hostname() + "-"
                    + ProcessHandle.current().pid() + "-" + UUID.randomUUID().toString().substring(0, 8);
            ensureLogStream();

            running = true;
            shippingThread = new Thread(this::shipLoop, "cloudwatch-log-shipper");
            shippingThread.setDaemon(true);
            shippingThread.start();
            super.start();
        } catch (RuntimeException exception) {
            addError("Unable to start CloudWatch logging appender", exception);
            cleanup();
        }
    }

    @Override
    protected void append(ILoggingEvent event) {
        if (!running || encoder == null) {
            return;
        }
        try {
            byte[] encodedBytes = encoder.encode(event);
            if (encodedBytes.length > MAX_EVENT_BYTES) {
                droppedEvents.incrementAndGet();
                addWarn("Dropping a log event larger than the CloudWatch per-event limit");
                return;
            }
            String encoded = new String(encodedBytes, StandardCharsets.UTF_8).trim();
            synchronized (enqueueLock) {
                long timestamp = Math.max(Math.max(0, event.getTimeStamp()), lastTimestamp);
                lastTimestamp = timestamp;
                InputLogEvent entry = InputLogEvent.builder()
                        .timestamp(timestamp)
                        .message(encoded)
                        .build();
                if (!queue.offer(entry)) {
                    droppedEvents.incrementAndGet();
                }
            }
        } catch (RuntimeException exception) {
            addWarn("Unable to encode a log event for CloudWatch", exception);
        }
    }

    private void shipLoop() {
        List<InputLogEvent> batch = new ArrayList<>(MAX_BATCH_EVENTS);
        while (running || !queue.isEmpty()) {
            try {
                InputLogEvent first = queue.poll(flushIntervalMillis, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                batch.add(first);
                queue.drainTo(batch, MAX_BATCH_EVENTS - 1);

                if (!batch.isEmpty()) {
                    putLogEvents(batch);
                    batch.clear();
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                drainRemaining(batch);
                return;
            } catch (RuntimeException exception) {
                addError("Unable to ship a batch of log events to CloudWatch", exception);
                batch.clear();
            }
        }
        drainRemaining(batch);
    }

    private void drainRemaining(List<InputLogEvent> batch) {
        InputLogEvent entry;
        while ((entry = queue.poll()) != null) {
            batch.add(entry);
        }
        if (!batch.isEmpty()) {
            try {
                putLogEvents(batch);
            } catch (RuntimeException exception) {
                addError("Unable to ship the final CloudWatch log batch", exception);
            }
        }
    }

    private void putLogEvents(List<InputLogEvent> batch) {
        List<InputLogEvent> ordered = batch.stream()
                .sorted(java.util.Comparator.comparingLong(InputLogEvent::timestamp))
                .toList();
        List<InputLogEvent> chunk = new ArrayList<>();
        int chunkBytes = 0;
        for (InputLogEvent event : ordered) {
            int eventBytes = event.message().getBytes(StandardCharsets.UTF_8).length;
            if (!chunk.isEmpty() && chunkBytes + eventBytes > MAX_BATCH_BYTES) {
                sendChunk(chunk);
                chunk.clear();
                chunkBytes = 0;
            }
            chunk.add(event);
            chunkBytes += eventBytes;
        }
        if (!chunk.isEmpty()) {
            sendChunk(chunk);
        }
    }

    private void sendChunk(List<InputLogEvent> chunk) {
        client.putLogEvents(PutLogEventsRequest.builder()
                .logGroupName(logGroup)
                .logStreamName(logStreamName)
                .logEvents(List.copyOf(chunk))
                .build());
    }

    private void ensureLogGroup() {
        try {
            client.createLogGroup(CreateLogGroupRequest.builder().logGroupName(logGroup).build());
        } catch (ResourceAlreadyExistsException ignored) {
            // The log group is normally created by Terraform. Reusing it is expected.
        }
    }

    private void ensureLogStream() {
        try {
            client.createLogStream(CreateLogStreamRequest.builder()
                    .logGroupName(logGroup)
                    .logStreamName(logStreamName)
                    .build());
        } catch (ResourceAlreadyExistsException ignored) {
            // A UUID makes collisions unlikely; tolerate a retried startup anyway.
        }
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception ignored) {
            return "unknown-host";
        }
    }

    private static String trimSlashes(String value) {
        if (!StringUtils.hasText(value)) {
            return "fraud-detection";
        }
        return value.strip().replaceAll("^/+", "").replaceAll("/+$", "");
    }

    /**
     * Allows tests to inject a client. Logback itself uses the no-argument
     * constructor and the configured region and endpoint.
     */
    void setClient(CloudWatchLogsClient client) {
        this.client = client;
    }

    @Override
    public void stop() {
        running = false;
        if (shippingThread != null) {
            shippingThread.interrupt();
            try {
                shippingThread.join(10_000);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
        super.stop();
        cleanup();
        if (droppedEvents.get() > 0) {
            addWarn("Dropped " + droppedEvents.get() + " log events because the CloudWatch queue was full");
        }
    }

    private void cleanup() {
        if (client != null) {
            try {
                client.close();
            } catch (SdkException ignored) {
                // Nothing useful can be done while the logging system is shutting down.
            }
            client = null;
        }
    }
}
