package com.thinkoff.tensorfold;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Android PDF text extraction using {@code com.tom-roush:pdfbox-android} (Apache-2.0) and
 * scanned-page rendering via {@link PdfRenderer} when vision is enabled.
 */
final class PdfTextExtractor {
    private PdfTextExtractor() {}

    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);
    private static final int MAX_PDF_PAGES = 500;

    static void ensureInit(Context ctx) {
        if (ctx != null && INITIALIZED.compareAndSet(false, true)) {
            PDFBoxResourceLoader.init(ctx.getApplicationContext());
        }
    }

    /**
     * Extracts text page-by-page from a PDF byte array with {@code --- page N ---} markers.
     * Safe to call on a background thread (and from JVM tests once PDFBox is on the classpath).
     */
    static DocumentAttachment.Extracted extractFromBytes(Context ctx, byte[] pdfBytes, String fileName) throws IOException {
        ensureInit(ctx);
        if (pdfBytes == null || pdfBytes.length == 0) {
            throw new IOException("PDF file is empty.");
        }
        if (pdfBytes.length > DocumentAttachment.MAX_FILE_BYTES) {
            throw new IOException("PDF file is larger than 20 MB.");
        }
        try (PDDocument doc = PDDocument.load(new ByteArrayInputStream(pdfBytes))) {
            if (doc.isEncrypted()) {
                throw new IOException("This PDF is password-protected and cannot be read.");
            }
            int pages = doc.getNumberOfPages();
            if (pages <= 0) {
                return new DocumentAttachment.Extracted(fileName, "application/pdf", "", 0, true, 0);
            }
            int limit = Math.min(pages, MAX_PDF_PAGES);
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            StringBuilder out = new StringBuilder();
            for (int p = 1; p <= limit; p++) {
                stripper.setStartPage(p);
                stripper.setEndPage(p);
                String pageText = DocumentAttachment.normalizeLineEndings(stripper.getText(doc)).trim();
                if (out.length() > 0) out.append("\n\n");
                out.append("--- page ").append(p).append(" ---");
                if (!pageText.isEmpty()) {
                    out.append('\n').append(pageText);
                }
            }
            if (pages > limit) {
                out.append("\n\n[PDF truncated after ").append(limit).append(" of ").append(pages).append(" pages]");
            }
            String fullText = out.toString();
            boolean scanned = DocumentAttachment.isLikelyScannedPdf(limit, fullText);
            return new DocumentAttachment.Extracted(fileName, "application/pdf", fullText, pages, scanned, 0);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Could not read PDF: " + e.getMessage(), e);
        }
    }

    /**
     * Renders a single PDF page (0-indexed) onto a white Bitmap scaled to fit the engine's pixel budget.
     * Used when a PDF appears to be scanned and {@code caps.vision} is true.
     */
    static Bitmap renderPageAsBitmap(Context ctx, Uri uri, int pageIndex, EngineCaps caps) throws IOException {
        if (ctx == null || uri == null) throw new IOException("Missing PDF URI.");
        EngineCaps c = caps != null ? caps : EngineCaps.DEFAULT;
        try (ParcelFileDescriptor pfd = ctx.getContentResolver().openFileDescriptor(uri, "r")) {
            if (pfd == null) throw new IOException("Could not open PDF.");
            try (PdfRenderer renderer = new PdfRenderer(pfd)) {
                if (renderer.getPageCount() <= 0 || pageIndex < 0 || pageIndex >= renderer.getPageCount()) {
                    throw new IOException("PDF has no page " + (pageIndex + 1) + ".");
                }
                try (PdfRenderer.Page page = renderer.openPage(pageIndex)) {
                    int pw = Math.max(1, page.getWidth());
                    int ph = Math.max(1, page.getHeight());
                    // Render at ~2x PDF points (144 dpi) capped by the engine's pixel budget.
                    int[] target = ImageAttachment.computeTargetSize(pw * 2, ph * 2, c.imageMaxPixels, c.imageMultiple);
                    Bitmap bmp = Bitmap.createBitmap(target[0], target[1], Bitmap.Config.ARGB_8888);
                    Canvas canvas = new Canvas(bmp);
                    canvas.drawColor(Color.WHITE);
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    return bmp;
                }
            }
        }
    }
}
