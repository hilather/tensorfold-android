package com.thinkoff.tensorfold;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Regression tests for DraftHeadBuilder across arbitrary checkpoint source names. */
public class DraftHeadBuilderTest {

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static File makeSyntheticCheckpoint(File dir, int E, int D, int MI) throws Exception {
        int guBytes = E * (2 * MI) * D * 2;
        int dnBytes = E * D * MI * 2;
        JSONObject hdr = new JSONObject();
        hdr.put("mtp.layers.0.mlp.experts.gate_up_proj", new JSONObject()
                .put("dtype", "BF16")
                .put("shape", new int[]{E, 2 * MI, D})
                .put("data_offsets", new long[]{0, guBytes}));
        hdr.put("mtp.layers.0.mlp.experts.down_proj", new JSONObject()
                .put("dtype", "BF16")
                .put("shape", new int[]{E, D, MI})
                .put("data_offsets", new long[]{guBytes, (long) guBytes + dnBytes}));
        byte[] hdrBytes = hdr.toString().getBytes(StandardCharsets.UTF_8);

        String shardName = "model-00011-of-00011.safetensors";
        File shard = new File(dir, shardName);
        try (FileOutputStream fos = new FileOutputStream(shard)) {
            fos.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(hdrBytes.length).array());
            fos.write(hdrBytes);
            // Non-zero BF16 pattern (0x3F80 = 1.0f)
            byte[] buf = new byte[4096];
            for (int i = 0; i < buf.length; i += 2) {
                buf[i] = (byte) 0x80;
                buf[i + 1] = (byte) 0x3F;
            }
            long rem = (long) guBytes + dnBytes;
            while (rem > 0) {
                int chunk = (int) Math.min(rem, buf.length);
                fos.write(buf, 0, chunk);
                rem -= chunk;
            }
        }

        JSONObject idx = new JSONObject().put("weight_map", new JSONObject()
                .put("mtp.layers.0.mlp.experts.gate_up_proj", shardName)
                .put("mtp.layers.0.mlp.experts.down_proj", shardName));
        Files.write(new File(dir, "model.safetensors.index.json").toPath(),
                idx.toString().getBytes(StandardCharsets.UTF_8));
        return dir;
    }

    private static void writeSparseDraftHead(File dir, long hlen, byte firstHeaderByte, long payloadBytes) throws Exception {
        File f = new File(dir, DraftHeadBuilder.FILE_NAME);
        try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
            raf.setLength(0);
            raf.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(hlen).array());
            raf.writeByte(firstHeaderByte);
            raf.setLength(8L + hlen + payloadBytes);
        }
    }

    private static void deleteTree(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k);
        }
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("tf-draft-test").toFile();
        try {
            // 1. End-to-end build with both original and longer Heretic checkpoint names
            File ckpt = new File(tmp, "ckpt");
            ckpt.mkdirs();
            makeSyntheticCheckpoint(ckpt, 2, 32, 32);

            String[] names = {
                    "Qwen4-35B-A3B-NVFP4",
                    "Qwen4-35B-A3B-Heretic-NVFP4",
                    "custom-very-long-checkpoint-name-2026-test"
            };
            for (int i = 0; i < names.length; i++) {
                File outDir = new File(tmp, "out-" + i);
                outDir.mkdirs();
                final int[] calls = {0};
                boolean ok = DraftHeadBuilder.build(ckpt, outDir, names[i], (done, total) -> {
                    calls[0]++;
                    return true;
                });
                check(ok, "build succeeded for " + names[i]);
                check(calls[0] == 2, "progress called once per expert");
                File outFile = new File(outDir, DraftHeadBuilder.FILE_NAME);
                check(outFile.isFile(), "output file exists for " + names[i]);

                try (RandomAccessFile raf = new RandomAccessFile(outFile, "r")) {
                    byte[] lb = new byte[8];
                    raf.readFully(lb);
                    long hlen = ByteBuffer.wrap(lb).order(ByteOrder.LITTLE_ENDIAN).getLong();
                    check(hlen > 0 && hlen % 8 == 0, "8-byte aligned header for " + names[i]);
                    byte[] hb = new byte[(int) hlen];
                    raf.readFully(hb);
                    JSONObject parsed = new JSONObject(new String(hb, StandardCharsets.UTF_8).trim());
                    check(names[i].equals(parsed.getJSONObject("__metadata__").getString("source_checkpoint")),
                            "metadata source_checkpoint matches " + names[i]);
                }
            }

            // 2. present() accepts both original (279080) and Heretic (279088) header sizes
            File pDir = new File(tmp, "present");
            pDir.mkdirs();
            check(!DraftHeadBuilder.present(pDir), "missing file is not present");

            writeSparseDraftHead(pDir, 279080L, (byte) '{', DraftHeadBuilder.EXPECTED_DATA_BYTES);
            check(DraftHeadBuilder.present(pDir), "original checkpoint header length accepted");

            writeSparseDraftHead(pDir, 279088L, (byte) '{', DraftHeadBuilder.EXPECTED_DATA_BYTES);
            check(DraftHeadBuilder.present(pDir), "Heretic checkpoint header length accepted");
            check(new File(pDir, DraftHeadBuilder.FILE_NAME).length() == DraftHeadBuilder.expectedSize(),
                    "expectedSize() matches Heretic checkpoint total size");

            // 3. present() rejects truncated, non-JSON, or unaligned files
            writeSparseDraftHead(pDir, 279088L, (byte) '{', DraftHeadBuilder.EXPECTED_DATA_BYTES - 1);
            check(!DraftHeadBuilder.present(pDir), "truncated payload rejected");

            writeSparseDraftHead(pDir, 279088L, (byte) 'X', DraftHeadBuilder.EXPECTED_DATA_BYTES);
            check(!DraftHeadBuilder.present(pDir), "non-JSON header rejected");

            writeSparseDraftHead(pDir, 279084L, (byte) '{', DraftHeadBuilder.EXPECTED_DATA_BYTES);
            check(!DraftHeadBuilder.present(pDir), "unaligned header rejected");

            System.out.println("DraftHeadBuilderTest: OK");
        } finally {
            deleteTree(tmp);
        }
    }
}
