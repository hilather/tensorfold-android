package com.thinkoff.tensorfold;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

/**
 * Web lookup tools ({@code web_search} and {@code fetch_page}) with:
 *  - Four search backends: DuckDuckGo HTML (default, with Wikipedia fallback), Wikipedia API, SearXNG, Brave Search API
 *  - Configurable page character limit (default 4000, range 500..16000)
 *  - Strict HTTPS-only fetch, pinned-IP DNS-rebinding defense, private-IP/port refusal on every redirect hop,
 *    2 MB cap on both wire and decompressed bytes, no cookies, no JS, non-text refusal, and Stop cancellation
 *  - Untrusted content sanitization & nonce wrapping via {@link WebSecurity}
 */
final class WebTools {
    private WebTools() {}

    static final String PREF_ENABLED = "web_tools";
    static final String PREF_NOTICE_SHOWN = "web_tools_notice_shown";
    static final String PREF_PROVIDER = "web_provider";
    static final String PREF_SEARXNG_URL = "web_searxng_url";
    static final String PREF_WIKI_LANG = "web_wiki_lang";
    static final String PREF_MAX_CHARS = "web_max_chars";

    static final String PROVIDER_DDG = "duckduckgo";
    static final String PROVIDER_WIKI = "wikipedia";
    static final String PROVIDER_SEARXNG = "searxng";
    static final String PROVIDER_BRAVE = "brave";

    static final int DEFAULT_MAX_CHARS = 4000;
    static final int MIN_MAX_CHARS = 500;
    static final int MAX_MAX_CHARS = 16000;

    static final int TIMEOUT_MS = 10_000;
    static final int MAX_DOWNLOAD_BYTES = 2 * 1024 * 1024;
    static final int MAX_REDIRECTS = 5;
    static final int MAX_SEARCH_RESULTS = 5;
    static final int MAX_SNIPPET_CHARS = 200;

    private static volatile HttpURLConnection activeConn;
    private static volatile boolean cancelled;

    static boolean enabled(Context c) {
        SharedPreferences p = EngineSetup.prefs(c);
        return p.getBoolean(AgentTools.PREF, true) && p.getBoolean(PREF_ENABLED, true);
    }

    static boolean enabledPref(Context c) {
        return EngineSetup.prefs(c).getBoolean(PREF_ENABLED, true);
    }

    static String provider(Context c) {
        String p = EngineSetup.prefs(c).getString(PREF_PROVIDER, PROVIDER_DDG);
        if (PROVIDER_WIKI.equals(p) || PROVIDER_SEARXNG.equals(p) || PROVIDER_BRAVE.equals(p)) return p;
        return PROVIDER_DDG;
    }

    static String providerDisplayName(String provider) {
        if (PROVIDER_WIKI.equals(provider)) return "Wikipedia";
        if (PROVIDER_SEARXNG.equals(provider)) return "SearXNG";
        if (PROVIDER_BRAVE.equals(provider)) return "Brave Search";
        return "DuckDuckGo";
    }

    static String searxngUrl(Context c) {
        return EngineSetup.prefs(c).getString(PREF_SEARXNG_URL, "").trim();
    }

    static String wikiLang(Context c) {
        String lang = EngineSetup.prefs(c).getString(PREF_WIKI_LANG, "en").trim().toLowerCase(Locale.ROOT);
        return lang.matches("[a-z]{2,3}(-[a-z0-9]+)?") ? lang : "en";
    }

    static int maxFetchChars(Context c) {
        return clampMaxChars(EngineSetup.prefs(c).getInt(PREF_MAX_CHARS, DEFAULT_MAX_CHARS));
    }

    static int clampMaxChars(int n) {
        return Math.max(MIN_MAX_CHARS, Math.min(MAX_MAX_CHARS, n));
    }

    static void resetCancel() {
        cancelled = false;
    }

    /** Cancels any in-flight HTTP request immediately when the user presses Stop. */
    static void cancelActive() {
        cancelled = true;
        HttpURLConnection conn = activeConn;
        if (conn != null) {
            new Thread(conn::disconnect, "web-cancel").start();
        }
    }

    static boolean hasInternet(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        Network n = cm.getActiveNetwork();
        NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    /** Returns an optional status note when on a metered network or Battery Saver, else null. */
    static String networkConditionNote(Context c) {
        List<String> notes = new ArrayList<>();
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm != null && cm.isActiveNetworkMetered()) notes.add("metered network");
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        if (pm != null && pm.isPowerSaveMode()) notes.add("Battery Saver on");
        return notes.isEmpty() ? null : String.join(", ", notes);
    }

    static final class SearchHit {
        final String title;
        final String url;
        final String snippet;

        SearchHit(String title, String url, String snippet) {
            this.title = title;
            this.url = url;
            this.snippet = snippet;
        }
    }

    interface StatusSink {
        void update(String status);
    }

    // ---------- Tool entry points (MUST be called off the UI thread) ----------

    static AgentTools.Result runSearch(Context c, String query, WebSecurity.TurnGuard guard, StatusSink status) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return AgentTools.Result.refused("the search query is empty");
        if (q.length() > 300) q = q.substring(0, 300).trim();
        if (!hasInternet(c)) return AgentTools.Result.refused("no internet connection");

        String cond = networkConditionNote(c);
        String prov = provider(c);
        if (status != null) {
            status.update("🔎 Searching " + providerDisplayName(prov) + (cond != null ? " (" + cond + ")" : "") + "…");
        }

        List<SearchHit> hits = null;
        String usedProvider = providerDisplayName(prov);
        String failureNote = null;
        try {
            if (PROVIDER_WIKI.equals(prov)) {
                hits = searchWikipedia(q, wikiLang(c));
            } else if (PROVIDER_SEARXNG.equals(prov)) {
                hits = searchSearxng(q, searxngUrl(c));
            } else if (PROVIDER_BRAVE.equals(prov)) {
                String key = SecurePrefs.getSecret(c, SecurePrefs.KEY_BRAVE_API);
                if (key.isEmpty()) return AgentTools.Result.refused("Brave Search API key is not set in Settings");
                hits = searchBrave(q, key);
            } else {
                try {
                    hits = searchDuckDuckGo(q);
                } catch (Exception ddgErr) {
                    if (cancelled) return AgentTools.Result.refused("search stopped");
                    // Automatic fallback to Wikipedia API when DuckDuckGo rate-limits or changes layout
                    if (status != null) status.update("🔎 DuckDuckGo unavailable; falling back to Wikipedia…");
                    hits = searchWikipedia(q, wikiLang(c));
                    usedProvider = "Wikipedia (fallback)";
                }
            }
        } catch (Exception e) {
            if (cancelled) return AgentTools.Result.refused("search stopped");
            failureNote = e.getMessage();
        }

        guard.markTainted();
        if (hits == null) {
            String msg = "Search is unavailable right now" + (failureNote != null && !failureNote.isEmpty() ? " (" + failureNote + ")" : "");
            return new AgentTools.Result(msg, "🔎 Search unavailable: " + q, true);
        }
        if (hits.isEmpty()) {
            return new AgentTools.Result("No search results found for: " + q, "🔎 Searched: " + q + " (0 results)", true);
        }

        StringBuilder modelBody = new StringBuilder();
        modelBody.append("Search results for \"").append(WebSecurity.sanitizeUntrustedText(q))
                .append("\" via ").append(usedProvider).append(":\n");
        StringBuilder shown = new StringBuilder();
        shown.append("🔎 Searched: ").append(q).append(" (").append(hits.size()).append(hits.size() == 1 ? " result)" : " results)");

        int kept = 0;
        for (SearchHit hit : hits) {
            if (kept >= MAX_SEARCH_RESULTS) break;
            WebSecurity.Source src = guard.registerSearchResult(hit.url, hit.title);
            if (src == null) continue; // skip any non-HTTPS or private/local URL
            String snip = WebSecurity.sanitizeUntrustedText(hit.snippet).replace('\n', ' ').trim();
            if (snip.length() > MAX_SNIPPET_CHARS) snip = snip.substring(0, MAX_SNIPPET_CHARS).trim() + "…";
            modelBody.append("\n[").append(src.number).append("] ").append(src.title).append(" — ").append(src.host)
                    .append("\nURL: ").append(src.url);
            if (!snip.isEmpty()) modelBody.append("\nSnippet: ").append(snip);
            modelBody.append('\n');
            kept++;
        }

        if (kept == 0) {
            return new AgentTools.Result("No safe public search results found for: " + q,
                    "🔎 Searched: " + q + " (0 safe results)", true);
        }
        String wrapped = WebSecurity.wrapUntrusted(usedProvider, "", modelBody.toString());
        return new AgentTools.Result(wrapped, shown.toString(), true);
    }

    static AgentTools.Result runFetch(Context c, String rawUrl, WebSecurity.TurnGuard guard, StatusSink status) {
        String urlErr = WebSecurity.validatePublicHttpsUrl(rawUrl);
        if (urlErr != null) return AgentTools.Result.refused(urlErr);
        if (!guard.isUrlAllowedForFetch(rawUrl)) {
            return AgentTools.Result.refused("URL was not in this turn's search results or your message");
        }
        if (!hasInternet(c)) return AgentTools.Result.refused("no internet connection");

        String normUrl = WebSecurity.normalizeUrl(rawUrl);
        String host = WebSecurity.hostOf(normUrl);
        int maxChars = maxFetchChars(c);
        String cond = networkConditionNote(c);
        if (status != null) {
            status.update("🌐 Reading " + host + (cond != null ? " (" + cond + ")" : "") + "…");
        }

        guard.markTainted();
        try {
            // Special clean path for Wikipedia article URLs via prop=extracts
            WebSecurity.StrippedPage page = tryFetchWikipediaExtract(normUrl, maxChars);
            if (page == null) {
                FetchResponse resp = fetchPublicHttps(normUrl, true);
                String ct = resp.contentType.toLowerCase(Locale.ROOT);
                if (!isAllowedTextContentType(ct)) {
                    return AgentTools.Result.refused("unsupported content type: " + (ct.isEmpty() ? "unknown" : ct));
                }
                String bodyStr = new String(resp.bytes, StandardCharsets.UTF_8);
                if (ct.contains("html") || ct.contains("xhtml")) {
                    page = WebSecurity.stripHtml(bodyStr, maxChars);
                    if (WebSecurity.isCaptiveOrLoginPage(bodyStr, page.text)) {
                        return new AgentTools.Result("Page unavailable (login wall, captive portal, or empty page).",
                                "🌐 Unavailable: " + host, true);
                    }
                } else {
                    boolean cut = bodyStr.length() > maxChars;
                    String text = cut ? bodyStr.substring(0, maxChars).trim() + "\n[cut]" : bodyStr.trim();
                    page = new WebSecurity.StrippedPage(host, text, cut);
                }
            }

            WebSecurity.Source src = guard.registerFetchedPage(normUrl, page.title);
            String label = src != null
                    ? "[" + src.number + "] " + src.title + " — " + src.host
                    : (page.title.isEmpty() ? host : page.title + " — " + host);
            String wrapped = WebSecurity.wrapUntrusted(host, label, page.text);
            return new AgentTools.Result(wrapped,
                    "🌐 Read: " + host + " (" + page.text.length() + " chars)", true);
        } catch (SecurityException se) {
            return AgentTools.Result.refused(se.getMessage());
        } catch (Exception e) {
            if (cancelled) return AgentTools.Result.refused("fetch stopped");
            return new AgentTools.Result("Could not read page from " + host + ": " + e.getMessage(),
                    "🌐 Read failed: " + host, true);
        }
    }

    static boolean isAllowedTextContentType(String contentType) {
        if (contentType == null) return false;
        String ct = contentType.toLowerCase(Locale.ROOT);
        int semi = ct.indexOf(';');
        if (semi >= 0) ct = ct.substring(0, semi).trim();
        return ct.equals("text/html")
                || ct.equals("text/plain")
                || ct.equals("application/xhtml+xml")
                || ct.equals("text/markdown")
                || ct.equals("application/json")
                || ct.equals("text/xml")
                || ct.equals("application/xml");
    }

    // ---------- Search backends (network + pure-Java fixture-testable parsers) ----------

    private static List<SearchHit> searchDuckDuckGo(String query) throws IOException {
        String url = "https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(query, "UTF-8");
        FetchResponse resp = fetchPublicHttps(url, true);
        String html = new String(resp.bytes, StandardCharsets.UTF_8);
        if (html.contains("anomaly-modal") || html.contains("Unfortunately, bots use DuckDuckGo")) {
            throw new IOException("DuckDuckGo rate-limited");
        }
        List<SearchHit> hits = parseDuckDuckGoHtml(html);
        if (hits.isEmpty()) throw new IOException("DuckDuckGo returned no parseable results");
        return hits;
    }

    private static final Pattern DDG_ANCHOR_RE = Pattern.compile(
            "(?is)<a\\b([^>]*class\\s*=\\s*['\"][^'\"]*result__a[^'\"]*['\"][^>]*)>(.*?)</a>");
    private static final Pattern HREF_ATTR_RE = Pattern.compile(
            "(?is)\\bhref\\s*=\\s*['\"]([^'\"]+)['\"]");
    private static final Pattern DDG_SNIP_RE = Pattern.compile(
            "(?is)<(?:a|div|span)\\b[^>]*class\\s*=\\s*['\"][^'\"]*result__snippet[^'\"]*['\"][^>]*>(.*?)</(?:a|div|span)>");
    private static final Pattern TAG_STRIP_RE = Pattern.compile("(?s)<[^>]+>");

    static List<SearchHit> parseDuckDuckGoHtml(String html) {
        List<SearchHit> out = new ArrayList<>();
        if (html == null || html.isEmpty()) return out;
        List<String> titles = new ArrayList<>();
        List<String> urls = new ArrayList<>();
        Matcher lm = DDG_ANCHOR_RE.matcher(html);
        while (lm.find() && urls.size() < MAX_SEARCH_RESULTS * 2) {
            Matcher hm = HREF_ATTR_RE.matcher(lm.group(1));
            if (!hm.find()) continue;
            String rawHref = WebSecurity.decodeEntities(hm.group(1)).trim();
            String unwrapped = unwrapDdgRedirect(rawHref);
            if (WebSecurity.validatePublicHttpsUrl(unwrapped) != null) continue;
            String title = WebSecurity.decodeEntities(TAG_STRIP_RE.matcher(lm.group(2)).replaceAll("")).replaceAll("\\s+", " ").trim();
            urls.add(unwrapped);
            titles.add(title);
        }
        List<String> snippets = new ArrayList<>();
        Matcher sm = DDG_SNIP_RE.matcher(html);
        while (sm.find() && snippets.size() < urls.size()) {
            snippets.add(WebSecurity.decodeEntities(TAG_STRIP_RE.matcher(sm.group(1)).replaceAll("")).replaceAll("\\s+", " ").trim());
        }
        for (int i = 0; i < Math.min(urls.size(), MAX_SEARCH_RESULTS); i++) {
            String snip = i < snippets.size() ? snippets.get(i) : "";
            out.add(new SearchHit(titles.get(i), urls.get(i), snip));
        }
        return out;
    }

    static String unwrapDdgRedirect(String href) {
        if (href == null) return "";
        if (href.startsWith("//")) href = "https:" + href;
        if (href.startsWith("/l/?") || href.contains("duckduckgo.com/l/?")) {
            int idx = href.indexOf("uddg=");
            if (idx >= 0) {
                String tail = href.substring(idx + 5);
                int amp = tail.indexOf('&');
                if (amp >= 0) tail = tail.substring(0, amp);
                try {
                    return URLDecoder.decode(tail, "UTF-8");
                } catch (Exception ignored) {}
            }
        }
        return href;
    }

    private static List<SearchHit> searchWikipedia(String query, String lang) throws IOException {
        String safeLang = (lang != null && lang.matches("[a-z]{2,3}(-[a-z0-9]+)?")) ? lang : "en";
        String url = "https://" + safeLang + ".wikipedia.org/w/api.php?action=query&list=search&srsearch="
                + URLEncoder.encode(query, "UTF-8") + "&srlimit=" + MAX_SEARCH_RESULTS + "&utf8=1&format=json";
        FetchResponse resp = fetchPublicHttps(url, true);
        return parseWikipediaSearchJson(new String(resp.bytes, StandardCharsets.UTF_8), safeLang);
    }

    static List<SearchHit> parseWikipediaSearchJson(String json, String lang) {
        List<SearchHit> out = new ArrayList<>();
        if (json == null || json.isEmpty()) return out;
        String safeLang = (lang != null && lang.matches("[a-z]{2,3}(-[a-z0-9]+)?")) ? lang : "en";
        try {
            JSONObject root = new JSONObject(json);
            JSONObject q = root.optJSONObject("query");
            JSONArray arr = q == null ? null : q.optJSONArray("search");
            if (arr == null) return out;
            for (int i = 0; i < arr.length() && out.size() < MAX_SEARCH_RESULTS; i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String title = item.optString("title", "").trim();
                if (title.isEmpty()) continue;
                String slug = URLEncoder.encode(title.replace(' ', '_'), "UTF-8").replace("%2F", "/");
                String url = "https://" + safeLang + ".wikipedia.org/wiki/" + slug;
                String rawSnip = item.optString("snippet", "");
                String snip = WebSecurity.decodeEntities(TAG_STRIP_RE.matcher(rawSnip).replaceAll("")).replaceAll("\\s+", " ").trim();
                out.add(new SearchHit(title, url, snip));
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static final Pattern WIKI_ARTICLE_URL = Pattern.compile("^https://([a-z]{2,3}(?:-[a-z0-9]+)?)\\.wikipedia\\.org/wiki/([^?#]+)$");

    private static WebSecurity.StrippedPage tryFetchWikipediaExtract(String normUrl, int maxChars) {
        Matcher m = WIKI_ARTICLE_URL.matcher(normUrl);
        if (!m.matches()) return null;
        try {
            String lang = m.group(1);
            String title = URLDecoder.decode(m.group(2), "UTF-8").replace('_', ' ');
            String api = "https://" + lang + ".wikipedia.org/w/api.php?action=query&prop=extracts&explaintext=1&redirects=1&titles="
                    + URLEncoder.encode(title, "UTF-8") + "&format=json";
            FetchResponse resp = fetchPublicHttps(api, true);
            return parseWikipediaExtractJson(new String(resp.bytes, StandardCharsets.UTF_8), maxChars);
        } catch (Exception ignored) {
            return null;
        }
    }

    static WebSecurity.StrippedPage parseWikipediaExtractJson(String json, int maxChars) {
        if (json == null || json.isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(json);
            JSONObject q = root.optJSONObject("query");
            JSONObject pages = q == null ? null : q.optJSONObject("pages");
            if (pages == null) return null;
            java.util.Iterator<String> it = pages.keys();
            while (it.hasNext()) {
                JSONObject page = pages.optJSONObject(it.next());
                if (page == null) continue;
                String extract = page.optString("extract", "").trim();
                if (extract.isEmpty()) continue;
                String title = page.optString("title", "").trim();
                boolean cut = extract.length() > maxChars;
                String body = cut ? extract.substring(0, maxChars).trim() + "\n[cut]" : extract;
                return new WebSecurity.StrippedPage(title, body, cut);
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static List<SearchHit> searchSearxng(String query, String baseUrl) throws IOException {
        String err = WebSecurity.validateSearxngBaseUrl(baseUrl);
        if (err != null) throw new IOException(err);
        String trimmed = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        String url = trimmed + "/search?q=" + URLEncoder.encode(query, "UTF-8") + "&format=json";
        FetchResponse resp = fetchRaw(url, false, null);
        return parseSearxngJson(new String(resp.bytes, StandardCharsets.UTF_8));
    }

    static List<SearchHit> parseSearxngJson(String json) {
        List<SearchHit> out = new ArrayList<>();
        if (json == null || json.isEmpty()) return out;
        try {
            JSONObject root = new JSONObject(json);
            JSONArray arr = root.optJSONArray("results");
            if (arr == null) return out;
            for (int i = 0; i < arr.length() && out.size() < MAX_SEARCH_RESULTS; i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String url = item.optString("url", "").trim();
                if (WebSecurity.validatePublicHttpsUrl(url) != null) continue;
                String title = item.optString("title", "").trim();
                String content = item.optString("content", "").replaceAll("\\s+", " ").trim();
                out.add(new SearchHit(title, url, content));
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static List<SearchHit> searchBrave(String query, String apiKey) throws IOException {
        String url = "https://api.search.brave.com/res/v1/web/search?q="
                + URLEncoder.encode(query, "UTF-8") + "&count=" + MAX_SEARCH_RESULTS;
        FetchResponse resp = fetchRaw(url, true, apiKey);
        return parseBraveJson(new String(resp.bytes, StandardCharsets.UTF_8));
    }

    static List<SearchHit> parseBraveJson(String json) {
        List<SearchHit> out = new ArrayList<>();
        if (json == null || json.isEmpty()) return out;
        try {
            JSONObject root = new JSONObject(json);
            JSONObject web = root.optJSONObject("web");
            JSONArray arr = web == null ? null : web.optJSONArray("results");
            if (arr == null) return out;
            for (int i = 0; i < arr.length() && out.size() < MAX_SEARCH_RESULTS; i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String url = item.optString("url", "").trim();
                if (WebSecurity.validatePublicHttpsUrl(url) != null) continue;
                String title = item.optString("title", "").trim();
                String desc = item.optString("description", "").replaceAll("\\s+", " ").trim();
                out.add(new SearchHit(title, url, desc));
            }
        } catch (Exception ignored) {}
        return out;
    }

    // ---------- Hardened HTTP client (pinned DNS, strict HTTPS, redirect re-validation, gzip-bomb safe) ----------

    static final class FetchResponse {
        final int code;
        final String contentType;
        final byte[] bytes;

        FetchResponse(int code, String contentType, byte[] bytes) {
            this.code = code;
            this.contentType = contentType == null ? "" : contentType;
            this.bytes = bytes;
        }
    }

    private static FetchResponse fetchPublicHttps(String url, boolean enforcePublic) throws IOException {
        return fetchRaw(url, enforcePublic, null);
    }

    static boolean sameOrigin(URI a, URI b) {
        if (a == null || b == null) return false;
        String sa = a.getScheme() == null ? "" : a.getScheme().toLowerCase(Locale.ROOT);
        String sb = b.getScheme() == null ? "" : b.getScheme().toLowerCase(Locale.ROOT);
        String ha = a.getHost() == null ? "" : a.getHost().toLowerCase(Locale.ROOT);
        String hb = b.getHost() == null ? "" : b.getHost().toLowerCase(Locale.ROOT);
        int pa = a.getPort() != -1 ? a.getPort() : ("https".equals(sa) ? 443 : 80);
        int pb = b.getPort() != -1 ? b.getPort() : ("https".equals(sb) ? 443 : 80);
        return sa.equals(sb) && ha.equals(hb) && pa == pb;
    }

    private static FetchResponse fetchRaw(String initialUrl, boolean enforcePublicHttps, String braveKey) throws IOException {
        String current = initialUrl;
        URI initialOrigin = null;
        if (!enforcePublicHttps) {
            try {
                initialOrigin = new URI(initialUrl);
            } catch (Exception e) {
                throw new SecurityException("malformed SearXNG URL");
            }
        }
        for (int hops = 0; hops <= MAX_REDIRECTS; hops++) {
            if (cancelled) throw new IOException("cancelled");
            InetAddress pinnedAddr = null;
            if (enforcePublicHttps) {
                String err = WebSecurity.validatePublicHttpsUrl(current);
                if (err != null) throw new SecurityException(err);
                String host = WebSecurity.hostOf(current);
                InetAddress[] validated = WebSecurity.resolveAndValidatePublic(host);
                pinnedAddr = validated[0];
            } else {
                String err = WebSecurity.validateSearxngBaseUrl(current);
                if (err != null) throw new SecurityException(err);
                try {
                    if (hops > 0 && !sameOrigin(initialOrigin, new URI(current))) {
                        throw new SecurityException("Cross-origin SearXNG redirect blocked");
                    }
                } catch (SecurityException se) {
                    throw se;
                } catch (Exception e) {
                    throw new SecurityException("malformed redirect URL");
                }
            }

            URL u = new URL(current);
            HttpURLConnection conn = (HttpURLConnection) u.openConnection();
            if (conn instanceof HttpsURLConnection && pinnedAddr != null) {
                HttpsURLConnection https = (HttpsURLConnection) conn;
                https.setSSLSocketFactory(new PinnedIpSslSocketFactory(
                        HttpsURLConnection.getDefaultSSLSocketFactory(), pinnedAddr));
            }
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", AppInfo.USER_AGENT);
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json,text/plain;q=0.9");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            // Explicitly no Cookie header; only pass Brave API key to api.search.brave.com on hop 0
            if (braveKey != null && hops == 0 && "api.search.brave.com".equalsIgnoreCase(u.getHost())) {
                conn.setRequestProperty("X-Subscription-Token", braveKey);
            }

            activeConn = conn;
            try {
                if (cancelled) throw new IOException("cancelled");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.isEmpty()) throw new IOException("Redirect without Location");
                    URI nextUri = u.toURI().resolve(loc);
                    current = nextUri.toString();
                    // Never downgrade HTTPS to HTTP on redirect
                    if (enforcePublicHttps && WebSecurity.validatePublicHttpsUrl(current) != null) {
                        throw new SecurityException("Redirect blocked: " + WebSecurity.validatePublicHttpsUrl(current));
                    }
                    continue;
                }
                if (code < 200 || code >= 300) {
                    throw new IOException("HTTP " + code);
                }
                long contentLen = conn.getContentLengthLong();
                if (contentLen > MAX_DOWNLOAD_BYTES) {
                    throw new IOException("Response exceeds 2 MB cap");
                }
                String ct = conn.getContentType();
                String enc = conn.getContentEncoding();
                InputStream rawIn = conn.getInputStream();
                byte[] wire = readCapped(rawIn, MAX_DOWNLOAD_BYTES);
                byte[] body;
                if (enc != null && enc.toLowerCase(Locale.ROOT).contains("gzip")) {
                    try (GZIPInputStream gz = new GZIPInputStream(new java.io.ByteArrayInputStream(wire))) {
                        body = readCapped(gz, MAX_DOWNLOAD_BYTES);
                    }
                } else {
                    body = wire;
                }
                return new FetchResponse(code, ct, body);
            } catch (java.net.URISyntaxException e) {
                throw new IOException("Bad redirect URL");
            } finally {
                activeConn = null;
                conn.disconnect();
            }
        }
        throw new IOException("Too many redirects");
    }

    static byte[] readCapped(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            if (cancelled) throw new IOException("cancelled");
            int take = Math.min(n, maxBytes - total);
            if (take > 0) {
                bos.write(buf, 0, take);
                total += take;
            }
            if (total >= maxBytes) break;
        }
        return bos.toByteArray();
    }

    /**
     * Connects the underlying TCP socket to the pre-validated public IP address while preserving
     * standard TLS SNI and hostname certificate verification for the requested domain (anti-DNS-rebinding).
     */
    private static final class PinnedIpSslSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        private final InetAddress pinned;

        PinnedIpSslSocketFactory(SSLSocketFactory delegate, InetAddress pinned) {
            this.delegate = delegate;
            this.pinned = pinned;
        }

        @Override public String[] getDefaultCipherSuites() { return delegate.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return delegate.getSupportedCipherSuites(); }

        @Override
        public Socket createSocket() throws IOException {
            // Never return an unconnected default socket that could bypass IP validation on connect().
            throw new SecurityException("Unvalidated unconnected socket blocked");
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            // Android's OkHttp HttpsURLConnection layers TLS over an already-connected plain socket.
            // Re-verify the actual connected peer IP here to block any DNS-rebinding race.
            InetAddress peer = s == null ? null : s.getInetAddress();
            if (peer == null || WebSecurity.isPrivateOrReserved(peer)) {
                if (s != null) {
                    try { s.close(); } catch (IOException ignored) {}
                }
                throw new SecurityException("Blocked private/reserved peer IP on TLS upgrade");
            }
            return delegate.createSocket(s, host, port, autoClose);
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            Socket plain = new Socket();
            plain.connect(new InetSocketAddress(pinned, port), TIMEOUT_MS);
            return delegate.createSocket(plain, host, port, true);
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            Socket plain = new Socket();
            plain.bind(new InetSocketAddress(localHost, localPort));
            plain.connect(new InetSocketAddress(pinned, port), TIMEOUT_MS);
            return delegate.createSocket(plain, host, port, true);
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            Socket plain = new Socket();
            plain.connect(new InetSocketAddress(pinned, port), TIMEOUT_MS);
            return delegate.createSocket(plain, host.getHostName(), port, true);
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            Socket plain = new Socket();
            plain.bind(new InetSocketAddress(localAddress, localPort));
            plain.connect(new InetSocketAddress(pinned, port), TIMEOUT_MS);
            return delegate.createSocket(plain, address.getHostName(), port, true);
        }
    }
}
