
package com.axlero.logstream.service;

import com.axlero.logstream.grpc.LogMessage;
import com.axlero.logstream.grpc.LogResponse;
import com.axlero.logstream.pipeline.AsyncLogBatchProcessor;
import com.axlero.logstream.pipeline.LogEntry;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class LogServiceImplTest {

    private AsyncLogBatchProcessor asyncLogBatchProcessor;
    private LogServiceImpl logService;

    @BeforeEach
    void setUp() {
        asyncLogBatchProcessor = mock(AsyncLogBatchProcessor.class);

        when(asyncLogBatchProcessor.enqueue(any(LogEntry.class)))
                .thenReturn(true);

        logService = new LogServiceImpl(asyncLogBatchProcessor);
    }

    @Test
    void shouldEnqueueIncomingLog() {
        StreamObserver<LogResponse> responseObserver = mock(StreamObserver.class);
        StreamObserver<LogMessage> requestObserver =
                logService.streamLogs(responseObserver);

        LogMessage message = LogMessage.newBuilder()
                .setTimestamp("2026-11-23T10:15:30Z")
                .setLevel("ERROR")
                .setServiceName("payment-service")
                .setMessage("Payment processing failed")
                .build();

        requestObserver.onNext(message);

        ArgumentCaptor<LogEntry> captor =
                ArgumentCaptor.forClass(LogEntry.class);

        verify(asyncLogBatchProcessor).enqueue(captor.capture());

        LogEntry entry = captor.getValue();

        assertEquals(
                java.time.Instant.parse("2026-11-23T10:15:30Z").toEpochMilli(),
                entry.timestamp()
        );
        assertEquals("ERROR", entry.level());
        assertEquals("payment-service", entry.service());
        assertEquals("Payment processing failed", entry.message());
        assertEquals(0L, entry.responseTime());

        verifyNoInteractions(responseObserver);
    }

    @Test
    void shouldUseCurrentTimeWhenTimestampIsInvalid() {
        StreamObserver<LogResponse> responseObserver = mock(StreamObserver.class);
        StreamObserver<LogMessage> requestObserver =
                logService.streamLogs(responseObserver);

        long beforeCall = System.currentTimeMillis();

        LogMessage message = LogMessage.newBuilder()
                .setTimestamp("invalid-timestamp")
                .setLevel("INFO")
                .setServiceName("auth-service")
                .setMessage("User authenticated")
                .build();

        requestObserver.onNext(message);

        long afterCall = System.currentTimeMillis();

        ArgumentCaptor<LogEntry> captor =
                ArgumentCaptor.forClass(LogEntry.class);

        verify(asyncLogBatchProcessor).enqueue(captor.capture());

        LogEntry entry = captor.getValue();

        assertTrue(entry.timestamp() >= beforeCall);
        assertTrue(entry.timestamp() <= afterCall);
        assertEquals("INFO", entry.level());
        assertEquals("auth-service", entry.service());
        assertEquals("User authenticated", entry.message());
    }

    @Test
    void shouldUseCurrentTimeWhenTimestampIsBlank() {
        StreamObserver<LogResponse> responseObserver = mock(StreamObserver.class);
        StreamObserver<LogMessage> requestObserver =
                logService.streamLogs(responseObserver);

        long beforeCall = System.currentTimeMillis();

        LogMessage message = LogMessage.newBuilder()
                .setTimestamp("   ")
                .setLevel("WARN")
                .setServiceName("inventory-service")
                .setMessage("Low stock warning")
                .build();

        requestObserver.onNext(message);

        long afterCall = System.currentTimeMillis();

        ArgumentCaptor<LogEntry> captor =
                ArgumentCaptor.forClass(LogEntry.class);

        verify(asyncLogBatchProcessor).enqueue(captor.capture());

        LogEntry entry = captor.getValue();

        assertTrue(entry.timestamp() >= beforeCall);
        assertTrue(entry.timestamp() <= afterCall);
        assertEquals("WARN", entry.level());
        assertEquals("inventory-service", entry.service());
        assertEquals("Low stock warning", entry.message());
    }

    @Test
    void shouldReturnSuccessfulResponseWhenStreamCompletes() {
        StreamObserver<LogResponse> responseObserver = mock(StreamObserver.class);
        StreamObserver<LogMessage> requestObserver =
                logService.streamLogs(responseObserver);

        requestObserver.onNext(LogMessage.newBuilder()
                .setLevel("INFO")
                .setServiceName("auth-service")
                .setMessage("First log")
                .build());

        requestObserver.onNext(LogMessage.newBuilder()
                .setLevel("ERROR")
                .setServiceName("payment-service")
                .setMessage("Second log")
                .build());

        requestObserver.onCompleted();

        ArgumentCaptor<LogResponse> responseCaptor =
                ArgumentCaptor.forClass(LogResponse.class);

        verify(responseObserver).onNext(responseCaptor.capture());
        verify(responseObserver).onCompleted();

        LogResponse response = responseCaptor.getValue();

        assertTrue(response.getSuccess());
        assertEquals(
                "Successfully ingested 2 logs (Enqueued: 2).",
                response.getStatusMessage()
        );

        verify(asyncLogBatchProcessor, times(2))
                .enqueue(any(LogEntry.class));
    }

    @Test
    void shouldNotSendSuccessResponseWhenStreamErrors() {
        StreamObserver<LogResponse> responseObserver = mock(StreamObserver.class);
        StreamObserver<LogMessage> requestObserver =
                logService.streamLogs(responseObserver);

        requestObserver.onError(
                new RuntimeException("Simulated stream failure")
        );

        verifyNoInteractions(responseObserver);
        verifyNoInteractions(asyncLogBatchProcessor);
    }
}
