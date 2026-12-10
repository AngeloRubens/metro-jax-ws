/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Distribution License v. 1.0, which is available at
 * http://www.eclipse.org/org/documents/edl-v10.php.
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */

package com.sun.xml.ws.api.streaming;

import java.io.ByteArrayInputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import com.sun.xml.ws.streaming.XMLReaderException;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

public class XMLStreamReaderFactoryEncodingTest {

    private static String textOf(byte[] xml, String encoding) throws Exception {
        XMLStreamReader r = XMLStreamReaderFactory.create(null, new ByteArrayInputStream(xml), encoding, true);
        try {
            StringBuilder sb = new StringBuilder();
            while (r.hasNext()) {
                int e = r.next();
                if (e == XMLStreamConstants.START_ELEMENT) {
                    sb.append('<').append(r.getLocalName()).append('>');
                } else if (e == XMLStreamConstants.CHARACTERS) {
                    sb.append(r.getText());
                }
            }
            return sb.toString();
        } finally {
            r.close();
        }
    }

    private static byte[] doc(String body, Charset cs) {
        return ("<a><b>" + body + "</b></a>").getBytes(cs);
    }

    @Test
    public void decodesTheDeclaredCharset() throws Exception {
        String body = "café € 😀 ü";
        for (String enc : new String[] {"UTF-8", "utf-8", "UTF-16LE", "UTF-16BE"}) {
            Assert.assertEquals(enc, "<a><b>" + body, textOf(doc(body, Charset.forName(enc)), enc));
        }
        Assert.assertEquals("<a><b>café", textOf(doc("café", StandardCharsets.ISO_8859_1), "ISO-8859-1"));
        Assert.assertEquals("<a><b>café", textOf(doc("café", Charset.forName("windows-1252")), "windows-1252"));
    }

    @Test
    public void contentTypeCharsetWinsOverXmlDeclaration() throws Exception {
        byte[] xml = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><a>é</a>".getBytes(StandardCharsets.UTF_8);
        Assert.assertEquals("<a>é", textOf(xml, "UTF-8"));
    }

    @Test
    public void utf8ByteOrderMarkIsAccepted() throws Exception {
        byte[] body = doc("x", StandardCharsets.UTF_8);
        byte[] xml = new byte[body.length + 3];
        xml[0] = (byte) 0xEF; xml[1] = (byte) 0xBB; xml[2] = (byte) 0xBF;
        System.arraycopy(body, 0, xml, 3, body.length);
        Assert.assertEquals("<a><b>x", textOf(xml, "UTF-8"));
    }

    @Test
    public void systemIdIsStillUsed() throws Exception {
        XMLStreamReader r = XMLStreamReaderFactory.create("urn:test:sys", new ByteArrayInputStream(doc("x", StandardCharsets.UTF_8)), "UTF-8", true);
        try {
            r.next();
            Assert.assertEquals("urn:test:sys", r.getLocation().getSystemId());
        } finally {
            r.close();
        }
    }

    @Test
    public void utf32WithoutEndiannessIsBigEndian() throws Exception {
        Assert.assertEquals("<a><b>x", textOf(doc("x", Charset.forName("UTF-32")), "UTF-32"));
    }

    @Test
    public void asciiBytesAboveSevenBitAreReplaced() throws Exception {
        byte[] x = {'<', 'a', '>', (byte) 0xE9, '<', '/', 'a', '>'};
        Assert.assertEquals("<a>\ufffd", textOf(x, "US-ASCII"));
    }

    /**
     * Documents a deliberate difference: U+FFFE and U+FFFF are not XML 1.0 characters. Woodstox rejects
     * them when it decodes UTF-8 itself, while the previous InputStreamReader path let them through.
     */
    @Test
    public void utf8NonCharactersAreRejectedByTheStaxDecoder() throws Exception {
        byte[] x = {'<', 'a', '>', (byte) 0xEF, (byte) 0xBF, (byte) 0xBF, '<', '/', 'a', '>'};
        try {
            textOf(x, "UTF-8");
            Assert.fail("U+FFFF is not an XML character");
        } catch (XMLReaderException expected) {
            // expected
        }
    }

    @Test
    public void readerReportsTheEncodingItWasGiven() throws Exception {
        XMLStreamReader r = XMLStreamReaderFactory.create(null, new ByteArrayInputStream(doc("x", StandardCharsets.UTF_8)), "UTF-8", true);
        try {
            Assert.assertNotNull(r.getEncoding());
        } finally {
            r.close();
        }
    }

    @Test(expected = RuntimeException.class)
    public void emptyEncodingIsReported() throws Exception {
        textOf(doc("x", StandardCharsets.UTF_8), "");
    }

    @Test(expected = RuntimeException.class)
    public void unsupportedEncodingIsReported() throws Exception {
        textOf(doc("x", StandardCharsets.UTF_8), "no-such-charset");
    }

    @Test
    public void creatingAReaderForAKnownEncodingDoesNotAllocateADecoderBuffer() throws Exception {
        // com.sun.management is not readable from this module, so go through reflection
        Object mx = ManagementFactory.getThreadMXBean();
        java.lang.reflect.Method allocated;
        try {
            Class<?> api = Class.forName("com.sun.management.ThreadMXBean");
            Assume.assumeTrue(api.isInstance(mx));
            Assume.assumeTrue((Boolean) api.getMethod("isThreadAllocatedMemorySupported").invoke(mx));
            api.getMethod("setThreadAllocatedMemoryEnabled", boolean.class).invoke(mx, true);
            allocated = api.getMethod("getThreadAllocatedBytes", long.class);
        } catch (ReflectiveOperationException e) {
            Assume.assumeNoException(e);
            return;
        }
        byte[] xml = doc("hello", StandardCharsets.UTF_8);
        for (int i = 0; i < 2000; i++) {   // warm up, also fills the parser's buffer recycler
            textOf(xml, "UTF-8");
        }
        long id = Thread.currentThread().getId();
        int n = 500;
        long before = (Long) allocated.invoke(mx, id);
        for (int i = 0; i < n; i++) {
            textOf(xml, "UTF-8");
        }
        long perReader = ((Long) allocated.invoke(mx, id) - before) / n;
        // An InputStreamReader allocates an 8 KiB decoder buffer per reader; the whole read of this tiny document must stay below that.
        Assert.assertTrue("allocated " + perReader + " bytes per reader", perReader < 8192);
    }
}
