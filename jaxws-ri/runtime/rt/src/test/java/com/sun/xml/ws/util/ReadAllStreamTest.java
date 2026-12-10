/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Distribution License v. 1.0, which is available at
 * http://www.eclipse.org/org/documents/edl-v10.php.
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */

package com.sun.xml.ws.util;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.Random;

import org.junit.Assert;
import org.junit.Test;

public class ReadAllStreamTest {

    private static byte[] data(int n) {
        byte[] b = new byte[n];
        new Random(n).nextBytes(b);
        return b;
    }

    private static byte[] drain(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[777];
        int r;
        while ((r = in.read(buf, 0, buf.length)) != -1) {
            out.write(buf, 0, r);
        }
        return out.toByteArray();
    }

    /** Delivers at most {@code step} bytes per read call. */
    private static final class Trickle extends InputStream {
        private final InputStream in;
        private final int step;
        Trickle(byte[] b, int step) { this.in = new ByteArrayInputStream(b); this.step = step; }
        @Override public int read() throws IOException { return in.read(); }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            return in.read(b, off, Math.min(len, step));
        }
    }

    /** Whether the stream moved data to its temp file (the file stream creates the file when it is used). */
    private static boolean spilledToFile(ReadAllStream r) throws Exception {
        Field fs = ReadAllStream.class.getDeclaredField("fileStream");
        fs.setAccessible(true);
        Object file = fs.get(r);
        Field tf = file.getClass().getDeclaredField("tempFile");
        tf.setAccessible(true);
        return tf.get(file) != null;
    }

    @Test
    public void contentIsPreservedAcrossChunkBoundaries() throws IOException {
        // 512, 1536, 3584, 7680 and 8192 are where the in-memory chunks end, then every 8192
        int[] sizes = {0, 1, 511, 512, 513, 1535, 1536, 1537, 3583, 3584, 3585, 7679, 7680, 7681,
                8191, 8192, 8193, 16383, 16384, 16385, 100000};
        for (int n : sizes) {
            for (int step : new int[] {1, 100, 100000}) {
                byte[] d = data(n);
                ReadAllStream r = new ReadAllStream();
                try {
                    r.readAll(new Trickle(d, step), 4000000);
                    Assert.assertArrayEquals("size " + n + " step " + step, d, drain(r));
                } finally {
                    r.close();
                }
            }
        }
    }

    /** The in-memory limit is still checked on the 8192 grid, as it was with fixed 8K chunks. */
    @Test
    public void spillsToFileExactlyWhenTheFirstGridPointAboveTheLimitIsReached() throws Exception {
        for (long limit : new long[] {0, 1000, 8191, 8192, 10000, 16384}) {
            for (int n : new int[] {0, 1, 1000, 8191, 8192, 8193, 10000, 16383, 16384, 16385, 20000, 30000}) {
                byte[] d = data(n);
                ReadAllStream r = new ReadAllStream();
                try {
                    r.readAll(new ByteArrayInputStream(d), limit);
                    boolean expected = n >= ((limit / 8192) + 1) * 8192;
                    Assert.assertEquals("limit " + limit + " n " + n, expected, spilledToFile(r));
                    Assert.assertArrayEquals("limit " + limit + " n " + n, d, drain(r));
                } finally {
                    r.close();
                }
            }
        }
    }

    @Test
    public void smallMessageDoesNotRetainFullChunk() throws IOException {
        ReadAllStream r = new ReadAllStream();
        try {
            r.readAll(new ByteArrayInputStream(data(300)), 4000000);
            Assert.assertTrue("retained " + r.retainedMemoryBytes(), r.retainedMemoryBytes() <= 512);
        } finally {
            r.close();
        }
    }

    @Test
    public void retainedMemoryIsNeverMoreThanWithFixedChunksAndWithinTwiceTheMessage() throws IOException {
        for (int n : new int[] {0, 1, 600, 5000, 7680, 7681, 8191, 8192, 8193, 20000, 100000}) {
            ReadAllStream r = new ReadAllStream();
            try {
                r.readAll(new ByteArrayInputStream(data(n)), 4000000);
                int fixed = ((n + 8191) / 8192) * 8192 + (n % 8192 == 0 ? 8192 : 0); // last, empty-or-partial 8K chunk included
                Assert.assertTrue("n=" + n + " retained " + r.retainedMemoryBytes(), r.retainedMemoryBytes() <= Math.max(fixed, 8192));
                Assert.assertTrue("n=" + n + " retained " + r.retainedMemoryBytes(), r.retainedMemoryBytes() <= 2 * n + 512);
            } finally {
                r.close();
            }
        }
    }
}
