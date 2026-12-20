package com.thinkoff.tensorfold;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Pure-Java file attachment extraction, formatting, and validation (Section 2).
 *
 * Handles UTF-8 with ISO-8859-1 fallback, BOM removal, line-ending normalization, binary rejection,
 * 20 MB hard read cap, CSV 2,000-char row capping, scanned-PDF detection, and {@code <file>} framing.
 */
final class DocumentAttachment {
    private DocumentAttachment() {}

    static final long MAX_FILE_BYTES = 20L * 1024L * 1024L; // 20 MB
    static final int CSV_MAX_ROW_CHARS = 2000;
    private static final int BINARY_PROBE_BYTES = 8192;

    static final String[] DOCUMENT_MIME_TYPES = {
            "text/*",
            "application/pdf",
            "application/json",
            "text/csv",
            "text/markdown",
            "application/xml",
            "application/javascript",
            "application/x-javascript",
            "application/x-sh",
            "application/x-yaml"
    };

    static final String[] DOCUMENT_AND_IMAGE_MIME_TYPES = {
            "text/*",
            "application/pdf",
            "application/json",
            "text/csv",
            "text/markdown",
            "application/xml",
            "application/javascript",
            "application/x-javascript",
            "application/x-sh",
            "application/x-yaml",
            "image/*"
    };

    static final class Extracted {
        final String fileName;
        final String mimeType;
        final String text;
        final int pageCount;       // > 0 for PDFs, 0 for plain text / code / csv / md
        final boolean looksScanned;
        final int trimmedCsvRows;

        Extracted(String fileName, String mimeType, String text, int pageCount,
                  boolean looksScanned, int trimmedCsvRows) {
            this.fileName = sanitizeFileName(fileName);
            this.mimeType = mimeType == null ? "" : mimeType;
            this.text = text == null ? "" : text;
            this.pageCount = Math.max(0, pageCount);
            this.looksScanned = looksScanned;
            this.trimmedCsvRows = Math.max(0, trimmedCsvRows);
        }

        boolean isPdf() {
            return pageCount > 0 || isPdfMimeOrName(fileName, mimeType);
        }

        Extracted withText(String replacementText) {
            return new Extracted(fileName, mimeType, replacementText, pageCount, looksScanned, trimmedCsvRows);
        }
    }

    /** Reads at most {@code maxBytes} from {@code in}; throws IOException if the stream exceeds the cap. */
    static byte[] readBounded(InputStream in, long maxBytes) throws IOException {
        if (in == null) throw new IOException("Could not open file.");
        long cap = Math.max(1L, maxBytes);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        long total = 0L;
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n == 0) continue;
            total += n;
            if (total > cap) {
                throw new IOException("File is larger than " + (cap / (1024L * 1024L)) + " MB.");
            }
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    /**
     * Decodes a text/markdown/CSV/JSON/code byte buffer:
     * - rejects binary NUL bytes
     * - decodes strictly as UTF-8, falling back to ISO-8859-1 on invalid UTF-8 sequences
     * - strips a leading UTF-8 BOM
     * - normalizes CRLF and CR line endings to LF
     * - caps wide CSV/TSV rows at 2,000 characters
     */
    static Extracted extractTextBytes(byte[] raw, String fileName, String mimeType) throws IOException {
        if (raw == null) throw new IOException("Empty file.");
        if (raw.length > MAX_FILE_BYTES) {
            throw new IOException("File is larger than 20 MB.");
        }
        if (looksBinary(raw)) {
            throw new IOException("This file looks like binary data, not text.");
        }

        String decoded = decodeUtf8OrLatin1(raw);
        if (!decoded.isEmpty() && decoded.charAt(0) == '\uFEFF') {
            decoded = decoded.substring(1);
        }
        decoded = normalizeLineEndings(decoded);

        int trimmedRows = 0;
        if (isCsv(fileName, mimeType)) {
            CsvResult cr = capCsvRows(decoded, CSV_MAX_ROW_CHARS);
            decoded = cr.text;
            trimmedRows = cr.trimmedRows;
        }
        return new Extracted(fileName, mimeType, decoded, 0, false, trimmedRows);
    }

    static String decodeUtf8OrLatin1(byte[] raw) {
        if (raw == null || raw.length == 0) return "";
        CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            CharBuffer cb = dec.decode(ByteBuffer.wrap(raw));
            return cb.toString();
        } catch (CharacterCodingException e) {
            return new String(raw, StandardCharsets.ISO_8859_1);
        }
    }

    static String normalizeLineEndings(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replace("\r\n", "\n").replace('\r', '\n');
    }

    static boolean looksBinary(byte[] raw) {
        int probe = Math.min(raw.length, BINARY_PROBE_BYTES);
        for (int i = 0; i < probe; i++) {
            if (raw[i] == 0) return true;
        }
        return false;
    }

    static boolean isCsv(String fileName, String mimeType) {
        String m = mimeType == null ? "" : mimeType.toLowerCase(Locale.ROOT);
        if (m.contains("csv") || m.contains("tab-separated-values")) return true;
        String n = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return n.endsWith(".csv") || n.endsWith(".tsv");
    }

    static boolean isPdfMimeOrName(String fileName, String mimeType) {
        String m = mimeType == null ? "" : mimeType.toLowerCase(Locale.ROOT);
        if ("application/pdf".equals(m) || m.endsWith("/pdf")) return true;
        String n = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return n.endsWith(".pdf");
    }

    static boolean isImageMimeOrName(String fileName, String mimeType) {
        String m = mimeType == null ? "" : mimeType.toLowerCase(Locale.ROOT);
        if (m.startsWith("image/")) return true;
        String n = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".webp");
    }

    static final class CsvResult {
        final String text;
        final int trimmedRows;
        CsvResult(String text, int trimmedRows) {
            this.text = text;
            this.trimmedRows = trimmedRows;
        }
    }

    /** Caps every line in a CSV/TSV string at {@code maxRowChars} characters. */
    static CsvResult capCsvRows(String text, int maxRowChars) {
        if (text == null || text.isEmpty() || maxRowChars <= 0) return new CsvResult("", 0);
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder(text.length());
        int trimmed = 0;
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) sb.append('\n');
            String line = lines[i];
            if (line.length() > maxRowChars) {
                int cut = maxRowChars;
                if (cut > 0 && Character.isLowSurrogate(line.charAt(cut))) cut--;
                sb.append(line, 0, cut).append('…');
                trimmed++;
            } else {
                sb.append(line);
            }
        }
        return new CsvResult(sb.toString(), trimmed);
    }

    /**
     * Heuristic for scanned PDFs: true when pageCount > 0 and selectable non-whitespace text
     * (excluding {@code --- page N ---} markers) is nearly empty.
     */
    static boolean isLikelyScannedPdf(int pageCount, String extractedText) {
        if (pageCount <= 0) return false;
        if (extractedText == null || extractedText.isEmpty()) return true;
        String stripped = extractedText.replaceAll("(?m)^--- page \\d+ ---$", "");
        int nonWs = 0;
        for (int i = 0; i < stripped.length(); i++) {
            if (!Character.isWhitespace(stripped.charAt(i))) nonWs++;
        }
        if (nonWs < 25) return true;
        return (nonWs / (double) pageCount) < 15.0;
    }

    /**
     * Formats the file block placed before the user's words in the message sent to the model:
     * {@code Attached file: report.pdf (4 pages)\n\n<file>\n...\n</file>\n\n<user text>}
     */
    static String formatForModel(String fileName, int pageCount, String extractedText, String userPrompt) {
        String cleanName = sanitizeFileName(fileName);
        StringBuilder sb = new StringBuilder();
        sb.append("Attached file: ").append(cleanName);
        if (pageCount == 1) {
            sb.append(" (1 page)");
        } else if (pageCount > 1) {
            sb.append(" (").append(pageCount).append(" pages)");
        }
        String safeBody = neutralizeClosingFence(extractedText == null ? "" : extractedText);
        sb.append("\n\n<file>\n").append(safeBody);
        if (!safeBody.endsWith("\n")) sb.append('\n');
        sb.append("</file>");
        String user = userPrompt == null ? "" : userPrompt.trim();
        if (!user.isEmpty()) {
            sb.append("\n\n").append(user);
        }
        return sb.toString();
    }

    /** Prevents literal {@code </file>} inside an untrusted document from closing the fence prematurely. */
    private static String neutralizeClosingFence(String s) {
        if (s.indexOf("</file>") < 0 && s.indexOf("</FILE>") < 0) return s;
        return s.replaceAll("(?i)</file>", "<\\\\/file>");
    }

    /** Chip label shown in the composer and user chat bubble: e.g. "report.pdf · 4 pages · ~2,300 tokens". */
    static String chipLabel(String fileName, int pageCount, int tokenCount) {
        StringBuilder sb = new StringBuilder();
        sb.append(sanitizeFileName(fileName));
        if (pageCount == 1) {
            sb.append(" · 1 page");
        } else if (pageCount > 1) {
            sb.append(" · ").append(pageCount).append(" pages");
        }
        if (tokenCount > 0) {
            sb.append(" · ~").append(ContextWindow.formatCount(tokenCount)).append(" tokens");
        }
        return sb.toString();
    }

    static String sanitizeFileName(String raw) {
        if (raw == null) return "attachment.txt";
        String s = raw.replace('\r', ' ').replace('\n', ' ').trim();
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0 && slash + 1 < s.length()) s = s.substring(slash + 1);
        return s.isEmpty() ? "attachment.txt" : s;
    }
}
