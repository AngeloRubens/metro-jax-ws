package com.sun.xml.ws.api.streaming;

import java.io.ByteArrayInputStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import javax.xml.stream.XMLStreamReader;

import org.junit.Test;

/** MEASUREMENT ONLY, not part of the PR. Multi-threaded throughput and GC, A/B in one JVM in alternating phases. */
public class StaxLoadBenchTest {

    private static byte[] message(int approxBytes, boolean nonAscii) {
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\"?><S:Envelope xmlns:S=\"http://schemas.xmlsoap.org/soap/envelope/\"><S:Body><ns:r xmlns:ns=\"urn:x\">");
        int i = 0;
        while (sb.length() < approxBytes) {
            sb.append("<ns:item id=\"").append(i++).append("\"><ns:name>")
              .append(nonAscii ? "café € Grüße" : "plain ascii text value")
              .append("</ns:name><ns:qty>42</ns:qty></ns:item>");
        }
        sb.append("</ns:r></S:Body></S:Envelope>");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** returns {messages, gcCount, gcMillis} for one phase */
    private static long[] phase(final String systemId, final byte[] xml, int threads, long millis) throws Exception {
        final AtomicBoolean stop = new AtomicBoolean();
        final AtomicLong ops = new AtomicLong();
        List<GarbageCollectorMXBean> gcs = ManagementFactory.getGarbageCollectorMXBeans();
        System.gc();
        long c0 = 0, t0 = 0;
        for (GarbageCollectorMXBean g : gcs) { c0 += g.getCollectionCount(); t0 += g.getCollectionTime(); }
        Thread[] ts = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            ts[i] = new Thread(() -> {
                long n = 0, sink = 0;
                try {
                    while (!stop.get()) {
                        XMLStreamReader r = XMLStreamReaderFactory.create(systemId, new ByteArrayInputStream(xml), "UTF-8", true);
                        try {
                            while (r.hasNext()) {
                                if (r.next() == XMLStreamReader.CHARACTERS) sink += r.getTextLength();
                            }
                        } finally {
                            r.close();
                        }
                        n++;
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                ops.addAndGet(n);
                if (sink == 42) System.out.print("");
            });
            ts[i].start();
        }
        Thread.sleep(millis);
        stop.set(true);
        for (Thread t : ts) t.join();
        long c1 = 0, t1 = 0;
        for (GarbageCollectorMXBean g : gcs) { c1 += g.getCollectionCount(); t1 += g.getCollectionTime(); }
        return new long[] {ops.get(), c1 - c0, t1 - t0};
    }

    @Test
    public void load() throws Exception {
        int threads = Runtime.getRuntime().availableProcessors();
        long millis = 4000;
        System.out.println("BENCH java " + System.getProperty("java.version") + " cpus " + threads + " maxHeapMB " + Runtime.getRuntime().maxMemory() / (1 << 20)
                + " gcs " + ManagementFactory.getGarbageCollectorMXBeans().stream().map(GarbageCollectorMXBean::getName).collect(java.util.stream.Collectors.toList()));
        for (boolean nonAscii : new boolean[] {false, true}) {
            for (int size : new int[] {1_000, 10_000}) {
                byte[] xml = message(size, nonAscii);
                phase(null, xml, threads, 2000);          // warm up both paths
                phase("urn:s", xml, threads, 2000);
                int rounds = 5;
                double[] opsNew = new double[rounds], opsOld = new double[rounds], gcNew = new double[rounds], gcOld = new double[rounds], gcmsNew = new double[rounds], gcmsOld = new double[rounds];
                for (int k = 0; k < rounds; k++) {
                    for (int w = 0; w < 2; w++) {
                        boolean isNew = (k + w) % 2 == 0;
                        long[] p = phase(isNew ? null : "urn:s", xml, threads, millis);
                        double sec = millis / 1000.0;
                        if (isNew) { opsNew[k] = p[0] / sec; gcNew[k] = p[1] / sec; gcmsNew[k] = p[2] / sec; }
                        else { opsOld[k] = p[0] / sec; gcOld[k] = p[1] / sec; gcmsOld[k] = p[2] / sec; }
                    }
                }
                Arrays.sort(opsNew); Arrays.sort(opsOld); Arrays.sort(gcNew); Arrays.sort(gcOld); Arrays.sort(gcmsNew); Arrays.sort(gcmsOld);
                int m = rounds / 2;
                System.out.printf("BENCH nonAscii=%s docBytes=%d threads=%d | InputStreamReader: %.0f msg/s, %.1f GC/s, %.0f ms GC/s | parser decodes: %.0f msg/s, %.1f GC/s, %.0f ms GC/s | throughput %+.1f%%%n",
                        nonAscii, xml.length, threads, opsOld[m], gcOld[m], gcmsOld[m], opsNew[m], gcNew[m], gcmsNew[m], 100.0 * (opsNew[m] - opsOld[m]) / opsOld[m]);
            }
        }
    }
}
