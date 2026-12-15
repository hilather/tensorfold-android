package com.thinkoff.tensorfold;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Unit tests for manifest schema 1 and schema 2 (mixed-repo overrides, validation, and shipped manifest).
 */
public final class ManifestSchemaTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static void checkFails(String json, String what) {
        try {
            ModelDownloader.parseManifest(json);
            throw new AssertionError("Expected failure: " + what);
        } catch (Exception expected) {
            // ok
        }
    }

    public static void main(String[] args) throws Exception {
        String s1 = "{"
                + "\"schema\":1,"
                + "\"name\":\"Stock Model\","
                + "\"folder\":\"Qwen4-Stock\","
                + "\"repo\":\"RadixArk/Qwen4-35B-A3B-NVFP4\","
                + "\"revision\":\"7d83fac3c8f038eebf69d6373e332853fb5001a7\","
                + "\"totalBytes\":100,"
                + "\"files\":["
                + "{\"path\":\"config.json\",\"size\":100,\"sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}"
                + "]}";
        ModelDownloader.Manifest m1 = ModelDownloader.parseManifest(s1);
        check(m1.schema == 1, "schema 1");
        check("Qwen4-Stock".equals(m1.folder), "folder");
        check(m1.fileUrl(m1.files.get(0)).equals(
                "https://huggingface.co/RadixArk/Qwen4-35B-A3B-NVFP4/resolve/7d83fac3c8f038eebf69d6373e332853fb5001a7/config.json"),
                "schema 1 url: " + m1.fileUrl(m1.files.get(0)));

        String s2 = "{"
                + "\"schema\":2,"
                + "\"name\":\"Heretic Mixed\","
                + "\"folder\":\"Qwen4-35B-A3B-Heretic-NVFP4\","
                + "\"repo\":\"yanauto/Qwen4-35B-A3B-Heretic-NVFP4\","
                + "\"revision\":\"839340506dfd6c3dbfe0c9fdee2cc3704e011528\","
                + "\"totalBytes\":300,"
                + "\"files\":["
                + "{\"path\":\"config.json\",\"size\":100,\"sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"},"
                + "{\"path\":\"model-00001-of-00011.safetensors\",\"size\":200,\"sha256\":\"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\","
                + "\"repo\":\"matt/qwen4-ple4\",\"revision\":\"deadbeef1234\"}"
                + "]}";
        ModelDownloader.Manifest m2 = ModelDownloader.parseManifest(s2);
        check(m2.schema == 2, "schema 2");
        check(m2.fileUrl(m2.files.get(0)).equals(
                "https://huggingface.co/yanauto/Qwen4-35B-A3B-Heretic-NVFP4/resolve/839340506dfd6c3dbfe0c9fdee2cc3704e011528/config.json"),
                "plain file url");
        check(m2.fileUrl(m2.files.get(1)).equals(
                "https://huggingface.co/matt/qwen4-ple4/resolve/deadbeef1234/model-00001-of-00011.safetensors"),
                "overridden file url: " + m2.fileUrl(m2.files.get(1)));

        // Validation failures
        checkFails(s2.replace("matt/qwen4-ple4", "../evil/repo"), "traversal repo");
        checkFails(s2.replace("matt/qwen4-ple4", "onlyone"), "repo without slash");
        checkFails(s2.replace("matt/qwen4-ple4", "a/b/c"), "repo with extra slash");
        checkFails(s2.replace("deadbeef1234", "../../main"), "traversal revision");
        checkFails(s2.replace("config.json", "../secret.json"), "traversal path");
        checkFails(s2.replace("Qwen4-35B-A3B-Heretic-NVFP4", "../outside"), "traversal folder");
        checkFails(s2.replace("\"schema\":2", "\"schema\":3"), "unsupported schema 3");
        checkFails(s2.replace("\"schema\":2", "\"schema\":1"), "override in schema 1 rejected");

        // Verify shipped manifest asset
        String shippedPath = args.length > 0 ? args[0] : "app/src/main/assets/qwen4.manifest.json";
        String shippedJson = new String(Files.readAllBytes(Paths.get(shippedPath)), StandardCharsets.UTF_8);
        ModelDownloader.Manifest shipped = ModelDownloader.parseManifest(shippedJson);
        check(shipped.schema == 2, "shipped schema 2");
        check("yanauto/Qwen4-35B-A3B-Heretic-NVFP4".equals(shipped.repo), "shipped repo");
        check("839340506dfd6c3dbfe0c9fdee2cc3704e011528".equals(shipped.revision), "shipped rev");
        check("Qwen4-35B-A3B-Heretic-NVFP4".equals(shipped.folder), "shipped folder");
        check(shipped.files.size() == 26, "shipped 26 files");
        long sum = 0;
        for (ModelDownloader.ManifestFile f : shipped.files) {
            check(f.sha256.matches("[0-9a-f]{64}"), "valid sha256 for " + f.path);
            sum += f.size;
        }
        check(sum == shipped.totalBytes, "totalBytes matches sum");
        System.out.println("ManifestSchemaTest: ok (schema 1, schema 2, validation, and shipped Heretic manifest verified)");
    }
}
