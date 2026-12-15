package com.thinkoff.tensorfold;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Pure-Java parser for Qwen4 <think>...</think> output (streaming and final) and history stripping.
 */
final class ThinkParser {
    private ThinkParser() {}

    static final String OPEN = "<think>";
    static final String CLOSE = "</think>";
    static final String STOPPED_WHILE_THINKING = "Stopped while thinking";
    static final String BUDGET_EXHAUSTED_WHILE_THINKING = "Ran out of room while thinking; try a lower effort";

    static final class State {
        final String thinking;
        final String answer;
        final boolean hasThink;
        final boolean inThink;
        final int thinkTokens;

        State(String thinking, String answer, boolean hasThink, boolean inThink, int thinkTokens) {
            this.thinking = thinking;
            this.answer = answer;
            this.hasThink = hasThink;
            this.inThink = inThink;
            this.thinkTokens = thinkTokens;
        }
    }

    /**
     * Parses a cumulative generated string (potentially mid-stream, with <think> or </think> split across chunks)
     * into thinking content and visible answer text.
     */
    static State parse(String cumulative) {
        if (cumulative == null || cumulative.isEmpty()) {
            return new State("", "", false, false, 0);
        }

        // Check for a partial opening "<think>" tag at the very start of the stream (after optional leading whitespace).
        int leadEnd = 0;
        while (leadEnd < cumulative.length() && Character.isWhitespace(cumulative.charAt(leadEnd))) {
            leadEnd++;
        }
        String afterLead = cumulative.substring(leadEnd);
        if (!afterLead.isEmpty() && afterLead.length() < OPEN.length() && OPEN.startsWith(afterLead)) {
            return new State("", "", false, false, 0);
        }

        int openIdx = cumulative.indexOf(OPEN);
        if (openIdx < 0) {
            // Also guard against a partial "<think>" starting near the tail when no open tag has appeared yet.
            int partialOpen = partialTagSuffix(cumulative, OPEN);
            if (partialOpen > 0) {
                return new State("", cumulative.substring(0, cumulative.length() - partialOpen), false, false, 0);
            }
            return new State("", cumulative, false, false, 0);
        }

        String prefix = cumulative.substring(0, openIdx);
        int contentStart = openIdx + OPEN.length();
        int closeIdx = cumulative.indexOf(CLOSE, contentStart);
        if (closeIdx < 0) {
            // Still inside <think>: hide any half-written "</think>" suffix so it does not flicker in the UI.
            int partialClose = partialTagSuffix(cumulative, CLOSE);
            int thinkEnd = cumulative.length() - partialClose;
            if (thinkEnd < contentStart) thinkEnd = contentStart;
            String thinking = trimLeadingNewline(cumulative.substring(contentStart, thinkEnd));
            int tokens = thinking.isEmpty() ? 0 : ChatContext.tokens(thinking);
            return new State(thinking, prefix.trim(), true, true, tokens);
        }

        String thinking = trimLeadingNewline(cumulative.substring(contentStart, closeIdx)).trim();
        String after = cumulative.substring(closeIdx + CLOSE.length());
        String answer = (prefix + trimLeadingNewline(after)).trim();
        int tokens = thinking.isEmpty() ? 0 : ChatContext.tokens(thinking);
        return new State(thinking, answer, true, false, tokens);
    }

    /**
     * Convenience wrapper for incremental chunk streaming (feeds chunks into a StringBuilder and parses).
     */
    static final class Stream {
        private final StringBuilder buf = new StringBuilder();

        State push(String chunk) {
            if (chunk != null) buf.append(chunk);
            return parse(buf.toString());
        }

        State current() {
            return parse(buf.toString());
        }
    }

    /**
     * Returns a copy of history with reasoning_content and any inline <think>...</think> blocks stripped
     * from earlier assistant turns (everything before the last user turn) so old thinking never crowds
     * out the 4096-token context window.
     */
    static JSONArray stripThinkingFromHistory(JSONArray history) {
        if (history == null) return new JSONArray();
        int lastUser = -1;
        for (int i = 0; i < history.length(); i++) {
            JSONObject m = history.optJSONObject(i);
            if (m != null && "user".equals(m.optString("role"))) lastUser = i;
        }
        JSONArray out = new JSONArray();
        for (int i = 0; i < history.length(); i++) {
            JSONObject m = history.optJSONObject(i);
            if (m == null) continue;
            if ("assistant".equals(m.optString("role")) && i < lastUser) {
                try {
                    JSONObject copy = new JSONObject(m.toString());
                    copy.remove("reasoning_content");
                    copy.remove("reasoning");
                    String content = copy.optString("content", "");
                    if (content.contains(OPEN)) {
                        copy.put("content", parse(content).answer);
                    }
                    out.put(copy);
                } catch (JSONException e) {
                    out.put(m);
                }
            } else {
                out.put(m);
            }
        }
        return out;
    }

    private static String trimLeadingNewline(String s) {
        int i = 0;
        while (i < s.length() && (s.charAt(i) == '\n' || s.charAt(i) == '\r')) i++;
        return i == 0 ? s : s.substring(i);
    }

    private static int partialTagSuffix(String s, String tag) {
        int max = Math.min(tag.length() - 1, s.length());
        for (int len = max; len > 0; len--) {
            if (s.regionMatches(s.length() - len, tag, 0, len)) {
                return len;
            }
        }
        return 0;
    }
}
