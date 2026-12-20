package com.thinkoff.tensorfold;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Fits a chat into the engine's prompt: the system message, then the newest whole turns (a turn starts at a user
 * message) whose estimated size fits the budget. Tokens are estimated from characters, on the safe side: a third
 * of the characters plus a few for each message's chat-template marks.
 */
final class ChatContext {
    private ChatContext() {}

    static int estimate(JSONObject m) {
        if (m == null) return 0;
        int total = 8;
        Object content = m.opt("content");
        if (content instanceof String) {
            total += tokens((String) content);
        } else if (content instanceof JSONArray) {
            JSONArray parts = (JSONArray) content;
            for (int i = 0; i < parts.length(); i++) {
                JSONObject p = parts.optJSONObject(i);
                if (p == null) continue;
                String type = p.optString("type", "");
                if ("image".equals(type)) {
                    total += ImageAttachment.imageTokenCount(
                            p.optInt("width", 0), p.optInt("height", 0), ImageAttachment.DEFAULT_MULTIPLE) + 2;
                } else if ("text".equals(type)) {
                    total += tokens(p.optString("text", ""));
                }
            }
        }
        JSONArray calls = m.optJSONArray("tool_calls");
        if (calls != null) total += tokens(calls.toString());
        return total;
    }

    /**
     * Estimated tokens: a third of a token per Latin character, but a whole one per CJK, kana, hangul or other wide
     * script character and per emoji, which the tokenizer rarely merges. An estimate, not a count: the engine's own
     * limit still stands, and two failures in a row start the chat fresh (ChatActivity).
     */
    static int tokens(String s) {
        int narrow = 0, wide = 0;
        for (int i = 0; i < s.length(); ) {
            int c = s.codePointAt(i);
            i += Character.charCount(c);
            if (c < 0x0250 || (c >= 0x2000 && c < 0x2E80)) narrow++;
            else wide++;
        }
        return (narrow + 2) / 3 + wide;
    }

    /**
     * Before a tool follow-up turn, trims older tool results (all role="tool" messages except the very newest one)
     * to at most {@code maxOlderToolChars} characters so multiple fetched pages do not overflow the prompt cap.
     * Preserves any untrusted-content closing marker.
     */
    static JSONArray trimOlderToolResults(JSONArray history, int maxOlderToolChars) {
        if (history == null || maxOlderToolChars <= 0) return history;
        int lastToolIdx = -1;
        for (int i = history.length() - 1; i >= 0; i--) {
            JSONObject m = history.optJSONObject(i);
            if (m != null && "tool".equals(m.optString("role"))) {
                lastToolIdx = i;
                break;
            }
        }
        if (lastToolIdx <= 0) return history;
        boolean changed = false;
        JSONArray out = new JSONArray();
        for (int i = 0; i < history.length(); i++) {
            JSONObject m = history.optJSONObject(i);
            if (m != null && i < lastToolIdx && "tool".equals(m.optString("role"))) {
                String content = m.optString("content", "");
                if (content.length() > maxOlderToolChars) {
                    try {
                        String trimmed = trimKeepingFooter(content, maxOlderToolChars);
                        JSONObject copy = new JSONObject(m.toString());
                        copy.put("content", trimmed);
                        out.put(copy);
                        changed = true;
                        continue;
                    } catch (org.json.JSONException ignored) {}
                }
            }
            out.put(m);
        }
        return changed ? out : history;
    }

    private static String trimKeepingFooter(String content, int limit) {
        int footerIdx = content.lastIndexOf("\n[End of web content");
        String footer = footerIdx >= 0 ? content.substring(footerIdx) : "";
        String suffix = "\n[trimmed]" + footer;
        int keep = Math.max(0, limit - suffix.length());
        if (keep >= content.length()) return content;
        return content.substring(0, keep) + suffix;
    }

    /** The chat itself when it fits; otherwise a copy with the oldest turns left out (never the last one). */
    static JSONArray fit(JSONArray history, int budget) {
        int total = 0;
        for (int i = 0; i < history.length(); i++) total += estimate(history.optJSONObject(i));
        if (total <= budget) return history;

        int first = 0;
        JSONObject sys = history.optJSONObject(0);
        boolean hasSystem = sys != null && "system".equals(sys.optString("role"));
        int used = hasSystem ? estimate(sys) : 0;
        if (hasSystem) first = 1;
        int start = history.length();
        int run = 0;
        for (int i = history.length() - 1; i >= first; i--) {
            JSONObject m = history.optJSONObject(i);
            run += estimate(m);
            if ("user".equals(m.optString("role"))) {
                if (used + run > budget && start < history.length()) break;
                used += run;
                run = 0;
                start = i;
            }
        }
        JSONArray out = new JSONArray();
        if (hasSystem) out.put(sys);
        for (int i = start; i < history.length(); i++) out.put(history.optJSONObject(i));
        return out;
    }
}
