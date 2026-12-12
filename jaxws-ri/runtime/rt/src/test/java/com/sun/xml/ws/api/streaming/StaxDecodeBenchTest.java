package com.sun.xml.ws.api.streaming;

import java.io.ByteArrayInputStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import javax.xml.stream.XMLStreamReader;

import org.junit.Test;

/** MEASUREMENT ONLY, not part of the PR. A/B in one JVM: no system id = new path, system id = InputStreamReader path. */
public class StaxDecodeBenchTest {

    private static byte[] message(int approxBytes, boolean nonAscii, String cs) {
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\"?><S:Envelope xmlns:S=\"http://schemas.xmlsoap.org/soap/envelope/\"><S:Body><ns:r xmlns:ns=\"urn:x\">");
        int i = 0;
        while (sb.length() < approxBytes) {
            sb.append("<ns:item id=\"").append(i++).append("\"><ns:name>")
              .append(nonAscii ? "café € Grüße 日本" : "plain ascii text value")
              .append("</ns:name><ns:qty>42</ns:qty></ns:item>");
        }
        sb.append("</ns:r></S:Body></S:Envelope>");
        return sb.toString().getBytes(java.nio.charset.Charset.forName(cs));
    }

    private static long drain(String systemId, byte[] xml, String enc, int n) throws Exception {
        long sink = 0;
        for (int i = 0; i < n; i++) {
            XMLStreamReader r = XMLStreamReaderFactory.create(systemId, new ByteArrayInputStream(xml), enc, true);
            try {
                while (r.hasNext()) {
                    if (r.next() == XMLStreamReader.CHARACTERS) {
                        sink += r.getTextLength();
                    }
                }
            } finally {
                r.close();
            }
        }
        return sink;
    }

    @Test
    public void bench() throws Exception {
        Object mx = ManagementFactory.getThreadMXBean();
        Class<?> api = Class.forName("com.sun.management.ThreadMXBean");
        api.getMethod("setThreadAllocatedMemoryEnabled", boolean.class).invoke(mx, true);
        Method alloc = api.getMethod("getThreadAllocatedBytes", long.class);
        long tid = Thread.currentThread().getId();
        System.out.println("BENCH java " + System.getProperty("java.version") + " factory " + XMLStreamReaderFactory.get().getClass().getName());
        String[][] cases = {{"UTF-8", "false"}, {"UTF-8", "true"}, {"ISO-8859-1", "false"}};
        int[] sizes = {300, 1_000, 10_000, 100_000, 1_000_000};
        long sink = 0;
        for (String[] c : cases) {
            for (int size : sizes) {
                byte[] xml = message(size, Boolean.parseBoolean(c[1]), c[0]);
                int n = Math.max(20, 3_000_000 / xml.length);
                sink += drain(null, xml, c[0], n * 5);          // warm up both paths
                sink += drain("urn:s", xml, c[0], n * 5);
                int rounds = 11;
                long[] tNew = new long[rounds], tOld = new long[rounds], aNew = new long[rounds], aOld = new long[rounds];
                for (int k = 0; k < rounds; k++) {
                    for (int which = 0; which < 2; which++) {
                        boolean isNew = (k + which) % 2 == 0;     // alternate the order
                        long a0 = (Long) alloc.invoke(mx, tid);
                        long t0 = System.nanoTime();
                        sink += drain(isNew ? null : "urn:s", xml, c[0], n);
                        long t = (System.nanoTime() - t0) / n;
                        long a = ((Long) alloc.invoke(mx, tid) - a0) / n;
                        if (isNew) { tNew[k] = t; aNew[k] = a; } else { tOld[k] = t; aOld[k] = a; }
                    }
                }
                Arrays.sort(tNew); Arrays.sort(tOld); Arrays.sort(aNew); Arrays.sort(aOld);
                System.out.printf("BENCH %s nonAscii=%s docBytes=%d | InputStreamReader: %d ns/op %d B/op | parser decodes: %d ns/op %d B/op | time %+.1f%% alloc %d B%n",
                        c[0], c[1], xml.length, tOld[rounds / 2], aOld[rounds / 2], tNew[rounds / 2], aNew[rounds / 2],
                        100.0 * (tNew[rounds / 2] - tOld[rounds / 2]) / tOld[rounds / 2], aNew[rounds / 2] - aOld[rounds / 2]);
            }
        }
        System.out.println("BENCH sink " + sink);
    }
}
