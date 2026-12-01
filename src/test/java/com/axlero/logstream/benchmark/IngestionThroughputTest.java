package com.axlero.logstream.benchmark;

import com.axlero.logstream.pipeline.AsyncLogBatchProcessor;
import com.axlero.logstream.pipeline.LogEntry;
import com.axlero.logstream.pipeline.LogIndexer;
import com.axlero.logstream.streaming.LiveTailWebSocketHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies sustained >= 10,000 logs/sec ingestion & Lucene disk-index throughput
 * through AsyncLogBatchProcessor -> LogIndexer.
 */
class IngestionThroughputTest {

    @TempDir
    Path tempDir;

    private LogIndexer indexer;
    private AsyncLogBatchProcessor processor;

    @BeforeEach
    void setUp() throws Exception {
        indexer = new LogIndexer(tempDir.resolve("lucene-index").toString());
        ReflectionTestUtils.setField(indexer, "ramBufferMb", 256.0);
        ReflectionTestUtils.setField(indexer, "refreshIntervalMs", 1000L);
        ReflectionTestUtils.setField(indexer, "commitIntervalSeconds", 30L);
        ReflectionTestUtils.setField(indexer, "maxMergedSegmentMb", 512.0);
        ReflectionTestUtils.setField(indexer, "segmentsPerTier", 10.0);
        indexer.init();

        processor = new AsyncLogBatchProcessor(indexer, new LiveTailWebSocketHandler());
        ReflectionTestUtils.setField(processor, "bufferCapacity", 250000);
        ReflectionTestUtils.setField(processor, "batchSize", 5000);
        ReflectionTestUtils.setField(processor, "flushIntervalMs", 50L);
        ReflectionTestUtils.setField(processor, "websocketSampleRate", 10);
        processor.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (processor != null) processor.flushAndClose();
        if (indexer != null) indexer.close();
    }

    @Test
    void sustainedIngestionAndIndexingExceeds10kLogsPerSecond() {
        int totalLogs = 100_000;
        long now = System.currentTimeMillis();

        long startNs = System.nanoTime();
        for (int i = 0; i < totalLogs; i++) {
            processor.enqueue(new LogEntry(
                    now + i,
                    (i % 10 == 0) ? "ERROR" : "INFO",
                    "order-service",
                    42L,
                    "Processed checkout transaction id=" + i
            ));
        }
        // Drain all remaining buffered logs into Lucene
        processor.flushAndClose();
        long elapsedNs = Math.max(1L, System.nanoTime() - startNs);

        double seconds = elapsedNs / 1_000_000_000.0;
        double throughput = totalLogs / seconds;
        System.out.printf("End-to-End Ingestion+Lucene Throughput: %,d logs in %.2fs = %,.0f logs/sec (dropped=%d)%n",
                totalLogs, seconds, throughput, processor.getTotalDropped());

        assertEquals(0L, processor.getTotalDropped(), "Zero logs should be dropped");
        assertEquals(totalLogs, processor.getTotalIndexed(), "All logs should be indexed");
        assertTrue(throughput >= 10_000.0,
                String.format("Throughput %.0f logs/sec is below 10,000 logs/sec target", throughput));
    }
}
