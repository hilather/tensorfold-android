package com.thinkoff.tensorfold;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Tests Qwen4 <think>...</think> streaming parser (including chunk-split tags, Stop mid-think,
 * budget-exhausted mid-think, and stripping old thinking from chat history).
 */
public final class ThinkParserTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        // 1. Plain answer with no <think> block
        ThinkParser.State plain = ThinkParser.parse("Hello world");
        check(!plain.hasThink && !plain.inThink, "plain hasThink");
        check("Hello world".equals(plain.answer), "plain answer: " + plain.answer);
        check("".equals(plain.thinking), "plain thinking");

        // 2. Complete <think>...</think> block
        ThinkParser.State full = ThinkParser.parse("<think>\nStep 1: 2+2=4\n</think>\nThe answer is 4.");
        check(full.hasThink && !full.inThink, "full state");
        check("Step 1: 2+2=4".equals(full.thinking), "full thinking: " + full.thinking);
        check("The answer is 4.".equals(full.answer), "full answer: " + full.answer);
        check(full.thinkTokens > 0, "thinkTokens > 0");

        // 3. Streaming with <think> and </think> split across arbitrary 1-2 char chunks
        String raw = "<think>\nChecking dates carefully.\n</think>\nParis is the capital.";
        ThinkParser.Stream stream = new ThinkParser.Stream();
        ThinkParser.State last = null;
        for (int i = 0; i < raw.length(); i += 2) {
            String chunk = raw.substring(i, Math.min(raw.length(), i + 2));
            last = stream.push(chunk);
            // Partial opening or closing tags must NEVER leak into answer or thinking
            check(!last.answer.contains("<think"), "partial <think leaked into answer: " + last.answer);
            check(!last.answer.contains("</think"), "partial </think leaked into answer: " + last.answer);
            check(!last.thinking.contains("</think"), "partial </think leaked into thinking: " + last.thinking);
        }
        check(last != null && last.hasThink && !last.inThink, "stream final state");
        check("Checking dates carefully.".equals(last.thinking), "stream thinking: " + last.thinking);
        check("Paris is the capital.".equals(last.answer), "stream answer: " + last.answer);

        // 4. Stopped or budget-exhausted mid-think (no closing </think>)
        ThinkParser.Stream mid = new ThinkParser.Stream();
        mid.push("<think>\nWorking through step 1, step 2, step 3");
        ThinkParser.State partial = mid.push("</thi");
        check(partial.hasThink && partial.inThink, "mid-think state");
        check("Working through step 1, step 2, step 3".equals(partial.thinking),
                "mid-think hides partial </thi: " + partial.thinking);
        check("".equals(partial.answer), "mid-think answer empty");

        // 5. History stripping removes reasoning_content & <think> from earlier assistant turns
        //    while preserving the latest user turn and any non-thinking content.
        JSONArray hist = new JSONArray();
        hist.put(new JSONObject().put("role", "user").put("content", "First question"));
        hist.put(new JSONObject().put("role", "assistant")
                .put("reasoning_content", "long secret chain of thought")
                .put("content", "<think>\ninline thought\n</think>\nFirst answer."));
        hist.put(new JSONObject().put("role", "user").put("content", "Second question"));

        JSONArray stripped = ThinkParser.stripThinkingFromHistory(hist);
        check(stripped.length() == 3, "stripped length");
        JSONObject oldAsst = stripped.getJSONObject(1);
        check(!oldAsst.has("reasoning_content"), "reasoning_content not stripped");
        check("First answer.".equals(oldAsst.getString("content")),
                "inline <think> not stripped: " + oldAsst.getString("content"));
        // Original array not mutated
        check(hist.getJSONObject(1).has("reasoning_content"), "original mutated");

        System.out.println("ThinkParserTest ok");
    }
}
