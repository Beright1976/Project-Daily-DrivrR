package org.lokmat.dailydrivrr.ai;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;
import org.lokmat.dailydrivrr.coproc.CoprocClient;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Dual-mode AI Agent Bridge:
 *  - Mode 1 (Full Research / Black Boxx): Routes through dd_agentd (127.0.0.1:7171)
 *    for Kali chroot CLI agents (Claude Code, Codex, Gemini CLI), OpenClaw WS, & KSU root tools.
 *  - Mode 2 (Standalone Clean Daily Driver): Direct HTTPS to NVIDIA NIM / OpenAI / Gemini /
 *    Anthropic / Local LLM + native Android/Coprocessor/KSU tool execution with zero chroot dependency.
 */
public class AgentBridge {

    public static class ChatReply {
        public String provider;
        public String text;
        public String error;
        public boolean viaDaemon;
        public List<String> toolLogs = new ArrayList<>();
    }

    public interface Callback {
        void onResult(ChatReply reply);
    }

    public interface StatusCallback {
        void onStatus(boolean daemonOnline, boolean hasKsu, boolean hasKali);
    }

    public static final String[] PROVIDERS = {
        "nvidia_nim", "openai", "gemini", "anthropic",
        "local_llm", "claude_code_cli", "codex_cli", "gemini_cli"
    };

    public static final String[] PROVIDER_LABELS = {
        "NVIDIA NIM", "ChatGPT", "Gemini", "Claude API",
        "Local LLM", "Claude CLI", "Codex CLI", "Gemini CLI"
    };

    public static final String[] POLICY_TIERS = {
        "read_only", "daily_driver", "confirm_root", "ksu_unrestricted"
    };

    private static final String PREFS = "daily_drivrr_ai";
    private static final String DAEMON_URL = "http://127.0.0.1:7171";

    private final Context context;
    private final SharedPreferences prefs;
    private final CoprocClient coproc;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newCachedThreadPool();
    private final List<JSONObject> history = new ArrayList<>();

    public AgentBridge(Context context, CoprocClient coproc) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.coproc = coproc;
    }

    public String getActiveProvider() {
        return prefs.getString("active_provider", "nvidia_nim");
    }

    public String getActiveProviderLabel() {
        String p = getActiveProvider();
        for (int i = 0; i < PROVIDERS.length; i++) {
            if (PROVIDERS[i].equals(p)) return PROVIDER_LABELS[i];
        }
        return p;
    }

    public void setActiveProvider(String provider) {
        prefs.edit().putString("active_provider", provider).apply();
        syncConfigToDaemon();
    }

    public String getPolicyTier() {
        return prefs.getString("policy_tier", "confirm_root");
    }

    public void setPolicyTier(String tier) {
        prefs.edit().putString("policy_tier", tier).apply();
        syncConfigToDaemon();
    }

    public String cyclePolicyTier() {
        String cur = getPolicyTier();
        int idx = 0;
        for (int i = 0; i < POLICY_TIERS.length; i++) {
            if (POLICY_TIERS[i].equals(cur)) { idx = i; break; }
        }
        String next = POLICY_TIERS[(idx + 1) % POLICY_TIERS.length];
        setPolicyTier(next);
        return next;
    }

    public String getApiKey(String provider) {
        return prefs.getString("key_" + provider, "");
    }

    public void setApiKey(String provider, String key) {
        prefs.edit().putString("key_" + provider, key == null ? "" : key.trim()).apply();
        syncConfigToDaemon();
    }

    public String getModel(String provider) {
        String def;
        switch (provider) {
            case "nvidia_nim": def = "meta/llama-3.3-70b-instruct"; break;
            case "openai":     def = "gpt-4o-mini"; break;
            case "gemini":     def = "gemini-2.5-flash"; break;
            case "anthropic":  def = "claude-sonnet-4-20250514"; break;
            case "local_llm":  def = "qwen2.5-1.5b-instruct"; break;
            default:           def = ""; break;
        }
        return prefs.getString("model_" + provider, def);
    }

    public void setModel(String provider, String model) {
        prefs.edit().putString("model_" + provider, model == null ? "" : model.trim()).apply();
        syncConfigToDaemon();
    }

    public String getLocalBaseUrl() {
        return prefs.getString("local_base_url", "http://127.0.0.1:8080/v1/chat/completions");
    }

    public void setLocalBaseUrl(String url) {
        prefs.edit().putString("local_base_url", url == null ? "" : url.trim()).apply();
        syncConfigToDaemon();
    }

    public void clearHistory() {
        synchronized (history) {
            history.clear();
        }
    }

    public void checkStatus(StatusCallback cb) {
        exec.execute(() -> {
            boolean online = false, ksu = false, kali = false;
            try {
                JSONObject h = httpGetJson(DAEMON_URL + "/health", 800);
                online = h.optBoolean("ok", false);
                JSONObject caps = h.optJSONObject("capabilities");
                if (caps != null) {
                    ksu = caps.optBoolean("ksu_detected", false);
                    kali = caps.optBoolean("kali_chroot_detected", false);
                }
            } catch (Exception ignored) {
                ksu = new java.io.File("/data/adb/ksu").exists();
                kali = new java.io.File("/data/local/nhsystem/kalifs/usr").isDirectory();
            }
            boolean fOn = online, fKsu = ksu, fKali = kali;
            mainHandler.post(() -> cb.onStatus(fOn, fKsu, fKali));
        });
    }

    public void syncConfigToDaemon() {
        exec.execute(() -> {
            try {
                JSONObject patch = new JSONObject();
                patch.put("active_provider", getActiveProvider());
                patch.put("policy_tier", getPolicyTier());
                JSONObject provs = new JSONObject();
                for (String p : new String[]{"nvidia_nim", "openai", "gemini", "anthropic", "local_llm"}) {
                    JSONObject po = new JSONObject();
                    String k = getApiKey(p);
                    if (!k.isEmpty()) po.put("api_key", k);
                    String m = getModel(p);
                    if (!m.isEmpty()) po.put("model", m);
                    if ("local_llm".equals(p)) po.put("base_url", getLocalBaseUrl());
                    provs.put(p, po);
                }
                patch.put("providers", provs);
                httpPostJson(DAEMON_URL + "/v1/config", null, patch, 1500);
            } catch (Exception ignored) {}
        });
    }

    public void sendPrompt(String prompt, String imageB64, Callback cb) {
        exec.execute(() -> {
            ChatReply out = new ChatReply();
            String prov = getActiveProvider();
            out.provider = prov;

            try {
                // 1. Try dd_agentd first if online (full Kali chroot CLI & OpenClaw support)
                boolean daemonUp = false;
                try {
                    JSONObject h = httpGetJson(DAEMON_URL + "/health", 600);
                    daemonUp = h.optBoolean("ok", false);
                } catch (Exception ignored) {}

                if (daemonUp) {
                    out.viaDaemon = true;
                    JSONObject body = new JSONObject();
                    body.put("prompt", prompt);
                    body.put("provider", prov);
                    if (imageB64 != null) body.put("image_b64", imageB64);
                    JSONArray hist = new JSONArray();
                    synchronized (history) {
                        for (JSONObject m : history) hist.put(m);
                    }
                    body.put("history", hist);
                    JSONObject resp = httpPostJson(DAEMON_URL + "/v1/chat", null, body, 90000);
                    if (resp.has("error")) {
                        out.error = resp.optString("error");
                    } else {
                        out.text = resp.optString("reply", "");
                        JSONArray tools = resp.optJSONArray("tools");
                        if (tools != null) {
                            for (int i = 0; i < tools.length(); i++) {
                                JSONObject t = tools.getJSONObject(i);
                                out.toolLogs.add(t.optString("tool") + " → " + t.opt("result"));
                            }
                        }
                        appendHistory(prompt, out.text);
                    }
                } else {
                    // 2. Standalone Clean Daily Driver Mode (direct HTTPS + native Android/KSU tools)
                    out.viaDaemon = false;
                    runDirectTurn(prov, prompt, imageB64, out);
                }
            } catch (Exception e) {
                out.error = e.getMessage();
            }

            mainHandler.post(() -> cb.onResult(out));
        });
    }

    private void runDirectTurn(String prov, String prompt, String imageB64, ChatReply out) throws Exception {
        if (prov.endsWith("_cli")) {
            out.error = "CLI agents (" + prov + ") require dd_agentd running in Kali chroot. Start dd_agentd or pick NVIDIA NIM / ChatGPT / Gemini / Claude / Local LLM.";
            return;
        }
        String key = getApiKey(prov);
        String model = getModel(prov);
        if (key.isEmpty() && !"local_llm".equals(prov)) {
            out.error = "No API key set for " + getActiveProviderLabel() + ". Tap ⚙ KEYS to add your key.";
            return;
        }

        // Local quick-command intercept for direct offline hardware queries or KSU root commands
        if (prompt.startsWith("/su ")) {
            if ("read_only".equals(getPolicyTier()) || "daily_driver".equals(getPolicyTier())) {
                out.error = "Root commands blocked under policy: " + getPolicyTier();
                return;
            }
            String cmd = prompt.substring(4).trim();
            String res = runSuShell(cmd);
            out.toolLogs.add("ksu_shell: " + cmd);
            out.text = res;
            return;
        }

        String sysPrompt = "You are Daily DrivrR, an AI agent on a 480x640 LOKMAT Android watch. "
                + "Live telemetry: HR=" + coproc.getLatest().liveHrBpm
                + " BPM, SpO2=" + coproc.getLatest().liveSpo2Pct
                + "%, Steps=" + coproc.getLatest().steps
                + ", Policy=" + getPolicyTier()
                + ". Keep replies concise and punchy for a wrist display.";

        if ("gemini".equals(prov)) {
            String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent?key=" + key;
            JSONArray parts = new JSONArray();
            parts.put(new JSONObject().put("text", prompt));
            if (imageB64 != null) {
                parts.put(new JSONObject().put("inline_data",
                        new JSONObject().put("mime_type", "image/jpeg").put("data", imageB64)));
            }
            JSONObject body = new JSONObject();
            body.put("system_instruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", sysPrompt))));
            body.put("contents", new JSONArray().put(new JSONObject().put("role", "user").put("parts", parts)));
            JSONObject resp = httpPostJson(url, null, body, 60000);
            JSONArray respParts = resp.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < respParts.length(); i++) {
                sb.append(respParts.getJSONObject(i).optString("text", ""));
            }
            out.text = sb.toString().trim();
            appendHistory(prompt, out.text);
            return;
        }

        if ("anthropic".equals(prov)) {
            JSONObject headers = new JSONObject();
            headers.put("x-api-key", key);
            headers.put("anthropic-version", "2023-06-01");
            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("max_tokens", 1024);
            body.put("system", sysPrompt);
            body.put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", prompt)));
            JSONObject resp = httpPostJson("https://api.anthropic.com/v1/messages", headers, body, 60000);
            JSONArray blocks = resp.getJSONArray("content");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < blocks.length(); i++) {
                sb.append(blocks.getJSONObject(i).optString("text", ""));
            }
            out.text = sb.toString().trim();
            appendHistory(prompt, out.text);
            return;
        }

        // OpenAI-compatible (NVIDIA NIM Free Tier, ChatGPT/OpenAI, Local llama.cpp/Ollama)
        String url = "nvidia_nim".equals(prov)
                ? "https://integrate.api.nvidia.com/v1/chat/completions"
                : ("openai".equals(prov) ? "https://api.openai.com/v1/chat/completions" : getLocalBaseUrl());

        JSONObject headers = new JSONObject();
        if (!key.isEmpty()) headers.put("Authorization", "Bearer " + key);

        JSONArray msgs = new JSONArray();
        msgs.put(new JSONObject().put("role", "system").put("content", sysPrompt));
        synchronized (history) {
            for (JSONObject m : history) msgs.put(m);
        }
        if (imageB64 != null) {
            JSONArray content = new JSONArray();
            content.put(new JSONObject().put("type", "text").put("text", prompt));
            content.put(new JSONObject().put("type", "image_url")
                    .put("image_url", new JSONObject().put("url", "data:image/jpeg;base64," + imageB64)));
            msgs.put(new JSONObject().put("role", "user").put("content", content));
        } else {
            msgs.put(new JSONObject().put("role", "user").put("content", prompt));
        }

        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("messages", msgs);
        body.put("temperature", 0.3);

        JSONObject resp = httpPostJson(url, headers, body, 60000);
        out.text = resp.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content", "").trim();
        appendHistory(prompt, out.text);
    }

    private void appendHistory(String user, String assistant) {
        synchronized (history) {
            try {
                history.add(new JSONObject().put("role", "user").put("content", user));
                history.add(new JSONObject().put("role", "assistant").put("content", assistant));
                while (history.size() > 12) history.remove(0);
            } catch (Exception ignored) {}
        }
    }

    public String runSuShell(String cmd) {
        try {
            Process p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null && sb.length() < 3000) {
                sb.append(line).append('\n');
            }
            p.waitFor();
            return sb.length() > 0 ? sb.toString().trim() : "(exit " + p.exitValue() + ")";
        } catch (Exception e) {
            return "su error: " + e.getMessage();
        }
    }

    private static JSONObject httpGetJson(String urlStr, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestMethod("GET");
        return readJsonResponse(conn);
    }

    private static JSONObject httpPostJson(String urlStr, JSONObject extraHeaders, JSONObject body, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(Math.min(timeoutMs, 10000));
        conn.setReadTimeout(timeoutMs);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        if (extraHeaders != null) {
            JSONArray names = extraHeaders.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String k = names.getString(i);
                    conn.setRequestProperty(k, extraHeaders.getString(k));
                }
            }
        }
        byte[] raw = body.toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(raw);
        }
        return readJsonResponse(conn);
    }

    private static JSONObject readJsonResponse(HttpURLConnection conn) throws Exception {
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
        }
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new RuntimeException("HTTP " + code + ": " + sb.toString().substring(0, Math.min(sb.length(), 240)));
        }
        return new JSONObject(sb.toString());
    }
}
