package com.axlero.logstream;

import com.axlero.logstream.grpc.LogIngestionServiceGrpc;
import com.axlero.logstream.grpc.LogMessage;
import com.axlero.logstream.grpc.LogResponse;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.ClientResponseObserver;
import io.grpc.stub.MetadataUtils;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

public class LoadTestClient {

    private static final String[] SERVICES = {
            "order-service", "payment-service", "auth-service", "inventory-service", "gateway-proxy"
    };

    public static void main(String[] args) throws InterruptedException {
        ManagedChannel channel = ManagedChannelBuilder.forAddress("localhost", 9090)
                .usePlaintext()
                .build();

        Metadata metadata = new Metadata();
        Metadata.Key<String> apiKeyHeader = Metadata.Key.of("x-api-key", Metadata.ASCII_STRING_MARSHALLER);
        metadata.put(apiKeyHeader, "super-secret-ingestor-key-2026");

        LogIngestionServiceGrpc.LogIngestionServiceStub stub = LogIngestionServiceGrpc.newStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata));

        CountDownLatch finishLatch = new CountDownLatch(1);
        int totalLogs = 50_000;
        int targetLogsPerSec = 12_500; // Target >= 12,000 logs/sec without ERROR/WARN popups

        ClientResponseObserver<LogMessage, LogResponse> responseObserver =
                new ClientResponseObserver<>() {
                    @Override
                    public void beforeStart(ClientCallStreamObserver<LogMessage> requestStream) {
                    }

                    @Override
                    public void onNext(LogResponse response) {
                        System.out.println("SERVER RESPONSE: " + response.getStatusMessage());
                    }

                    @Override
                    public void onError(Throwable t) {
                        System.err.println("Ingestion error: " + t.getMessage());
                        finishLatch.countDown();
                    }

                    @Override
                    public void onCompleted() {
                        finishLatch.countDown();
                    }
                };

        var requestObserver = (ClientCallStreamObserver<LogMessage>) stub.streamLogs(responseObserver);

        System.out.println("Starting load test: Sending " + totalLogs + " INFO/DEBUG logs at ~" + targetLogsPerSec + " logs/sec...");
        long startTime = System.nanoTime();
        long intervalNanos = 1_000_000_000L / targetLogsPerSec;
        int pacingBatch = 250; // Batch pacing avoids Windows 1ms timer undershoot
        ThreadLocalRandom random = ThreadLocalRandom.current();

        for (int i = 0; i < totalLogs; i++) {
            while (!requestObserver.isReady()) {
                LockSupport.parkNanos(100_000L);
            }

            String service = SERVICES[random.nextInt(SERVICES.length)];
            String level = random.nextInt(100) < 90 ? "INFO" : "DEBUG";
            int responseTime = 10 + random.nextInt(170);

            String message = "Handled HTTP request " + i
                    + " service=" + service
                    + " status=200 response_time=" + responseTime + "ms";

            LogMessage messageProto = LogMessage.newBuilder()
                    .setTimestamp(String.valueOf(System.currentTimeMillis()))
                    .setServiceName(service)
                    .setLevel(level)
                    .setResponseTime(responseTime)
                    .setMessage(message)
                    .build();

            requestObserver.onNext(messageProto);

            if ((i + 1) % pacingBatch == 0) {
                long expectedTime = startTime + (i + 1) * intervalNanos;
                long sleepNanos = expectedTime - System.nanoTime();
                if (sleepNanos > 0) {
                    LockSupport.parkNanos(sleepNanos);
                }
            }
        }

        requestObserver.onCompleted();
        boolean completed = finishLatch.await(30, TimeUnit.SECONDS);

        long timeTakenMs = Math.max(1, (System.nanoTime() - startTime) / 1_000_000L);
        double throughput = (totalLogs * 1000.0) / timeTakenMs;

        System.out.println("=================================================");
        System.out.printf("✅ Sent %,d logs in %,d ms%n", totalLogs, timeTakenMs);
        System.out.printf("🚀 Ingestion Throughput: %,.2f logs/second%n", throughput);
        System.out.println("Completed successfully: " + completed);
        System.out.println("=================================================");

        channel.shutdown().awaitTermination(5, TimeUnit.SECONDS);
    }
}
