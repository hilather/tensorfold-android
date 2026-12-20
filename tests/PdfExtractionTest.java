package com.thinkoff.tensorfold;

import java.io.File;
import java.nio.file.Files;

/**
 * Tests real PDF text extraction via PdfTextExtractor + pdfbox-android on the bundled tests/sample.pdf.
 */
public class PdfExtractionTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) throw new IllegalArgumentException("Pass path to tests/sample.pdf");
        byte[] pdfBytes = Files.readAllBytes(new File(args[0]).toPath());
        DocumentAttachment.Extracted ext = PdfTextExtractor.extractFromBytes(null, pdfBytes, "sample.pdf");
        if (ext.pageCount != 2) {
            throw new AssertionError("Expected 2 pages, got " + ext.pageCount);
        }
        check(!ext.looksScanned, "bundled sample.pdf must not look scanned");
        check(ext.text.contains("--- page 1 ---"), "missing page 1 marker: " + ext.text);
        check(ext.text.contains("Hello from page 1"), "missing page 1 text: " + ext.text);
        check(ext.text.contains("--- page 2 ---"), "missing page 2 marker: " + ext.text);
        check(ext.text.contains("Quarterly revenue reached 42 million"), "missing page 2 text: " + ext.text);
        System.out.println("PdfExtractionTest: OK (2 pages extracted)");
    }
}
