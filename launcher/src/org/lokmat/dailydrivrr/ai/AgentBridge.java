package org.lokmat.dailydrivrr.ai;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;
import org.lokmat.dailydrivrr.coproc.CoprocClient;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Standalone Full-Access In-Launcher AI Agent Engine (Zero Chroot / Zero Python Daemon).
 *
 * Capabilities:
 *  - Direct HTTPS from the Launcher to:
 *      * Google Gemini (Free API Key AIza... OR Google OAuth 2.0 Bearer ya29... auto-detected)
 *      * NVIDIA NIM Free Tier (OpenAI-compatible)
 *      * OpenAI / ChatGPT
 *      * Anthropic Claude
 *      * Local LLM (llama.cpp / Ollama)
 *  - Multi-turn conversation history + Camera Vision (JPEG multimodal)
 *  - Full agentic tool-calling loop (up to 4 tool steps per prompt):
 *      * coproc_status, coproc_sensor (PixArt PAR2802QN HR/SpO2/Steps/Tilt)
 *      * android_system_info, launch_app, device_control
 *      * ksu_shell (Full KernelSU uid=0 root shell directly from Launcher!)
 *  - Owner-controlled 4-tier policy (read_only, daily_driver, confirm_root, ksu_unrestricted)
 *    with synchronous in-Launcher APPROVE / DENY modal under confirm_root.
 */
public class AgentBridge {

    public static class ChatReply {
        public String provider;
        public String text;
        public String error;
        public List<String> toolLogs = new ArrayList<>();
    }

    public interface Callback {
        void onResult(ChatReply reply);
    }

    public interface StatusCallback {
        void onStatus(boolean hasKey, boolean hasKsu, boolean mcuReady);
    }

    public interface ApprovalDecision {
        void decide(boolean approved);
    }

    public interface ApprovalHandler {
        void requestApproval(String tool, String argsSummary, ApprovalDecision decision);
    }

    public static final String[] PROVIDERS = {
        "gemini", "nvidia_nim", "openai", "anthropic", "local_llm"
    };

    public static final String[] PROVIDER_LABELS = {
        "Gemini", "NVIDIA NIM", "ChatGPT", "Claude", "Local LLM"
    };

    public static final String[] POLICY_TIERS = {
        "read_only", "daily_driver", "confirm_root", "ksu_unrestricted"
    };

    private static final String PREFS = "daily_drivrr_ai";
    private static final int MAX_TOOL_STEPS = 4;

    private final Context context;
    private final SharedPreferences prefs;
    private final CoprocClient coproc;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newCachedThreadPool();
    private final List<JSONObject> history = new ArrayList<>();
    private volatile ApprovalHandler approvalHandler;

    public AgentBridge(Context context, CoprocClient coproc) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.coproc = coproc;
        importStagedKeysIfPresent();
    }

    public void setApprovalHandler(ApprovalHandler handler) {
        this.approvalHandler = handler;
    }

    /**
     * Imports optional adb-pushed credentials from private app storage
     * (/data/data/org.lokmat.dailydrivrr/files/ai_keys.json, 0600) and deletes
     * the staging file immediately after storing into SharedPreferences.
     */
    public void importStagedKeysIfPresent() {
        try {
            File f = new File(context.getFilesDir(), "ai_keys.json");
            if (!f.isFile()) return;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            JSONObject obj = new JSONObject(sb.toString());
            SharedPreferences.Editor ed = prefs.edit();
            if (obj.has("active_provider")) {
                ed.putString("active_provider", obj.optString("active_provider", "gemini"));
            }
            if (obj.has("policy_tier")) {
                ed.putString("policy_tier", obj.optString("policy_tier", "confirm_root"));
            }
            JSONObject provs = obj.optJSONObject("providers");
            if (provs != null) {
                JSONArray names = provs.names();
                if (names != null) {
                    for (int i = 0; i < names.length(); i++) {
                        String p = names.getString(i);
                        JSONObject po = provs.optJSONObject(p);
                        if (po == null) continue;
                        if (po.has("api_key")) ed.putString("key_" + p, po.optString("api_key", "").trim());
                        if (po.has("model") && !po.optString("model", "").isEmpty()) {
                            ed.putString("model_" + p, po.optString("model", "").trim());
                        }
                        if (po.has("base_url") && !po.optString("base_url", "").isEmpty()) {
                            ed.putString("local_base_url", po.optString("base_url", "").trim());
                        }
                    }
                }
            }
            ed.apply();
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        } catch (Exception ignored) {}
    }

    public String getActiveProvider() {
        String p = prefs.getString("active_provider", "gemini");
        for (String valid : PROVIDERS) {
            if (valid.equals(p)) return p;
        }
        return "gemini";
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
    }

    public String getPolicyTier() { return prefs.getString("policy_tier", "confirm_root"); }

    public void setPolicyTier(String tier) {
        prefs.edit().putString("policy_tier", tier).apply();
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

    public String getApiKey(String provider) { return prefs.getString("key_" + provider, ""); }

    public void setApiKey(String provider, String key) {
        prefs.edit().putString("key_" + provider, key == null ? "" : key.trim()).apply();
    }

    public String getModel(String provider) {
        String def;
        switch (provider) {
            case "gemini":     def = "gemini-2.5-flash"; break;
            case "nvidia_nim": def = "qwen/qwen4-35b-a3b"; break;
            case "openai":     def = "gpt-4o-mini"; break;
            case "anthropic":  def = "claude-sonnet-4-20250514"; break;
            case "local_llm":  def = "qwen2.5-1.5b-instruct"; break;
            default:           def = "gemini-2.5-flash"; break;
        }
        return prefs.getString("model_" + provider, def);
    }

    public void setModel(String provider, String model) {
        prefs.edit().putString("model_" + provider, model == null ? "" : model.trim()).apply();
    }

    public String getLocalBaseUrl() {
        return prefs.getString("local_base_url", "http://127.0.0.1:8080/v1/chat/completions");
    }

    public void setLocalBaseUrl(String url) {
        prefs.edit().putString("local_base_url", url == null ? "" : url.trim()).apply();
    }

    public void clearHistory() {
        synchronized (history) { history.clear(); }
    }

    public void checkStatus(StatusCallback cb) {
        exec.execute(() -> {
            importStagedKeysIfPresent();
            String prov = getActiveProvider();
            boolean hasKey = "local_llm".equals(prov) || !getApiKey(prov).isEmpty();
            boolean hasKsu = hasKsuRootAccess();
            boolean mcuReady = coproc != null && coproc.getLatest().hardwareReady;
            mainHandler.post(() -> cb.onStatus(hasKey, hasKsu, mcuReady));
        });
    }

    public void sendPrompt(String prompt, String imageB64, Callback cb) {
        exec.execute(() -> {
            importStagedKeysIfPresent();
            ChatReply out = new ChatReply();
            String prov = getActiveProvider();
            out.provider = prov;

            try {
                // Direct /su <cmd> root shortcut right in the AI pane
                if (prompt.startsWith("/su ")) {
                    String cmd = prompt.substring(4).trim();
                    String res = executeTool("ksu_shell", new JSONObject().put("command", cmd));
                    out.toolLogs.add("ksu_shell: " + cmd);
                    out.text = res;
                    mainHandler.post(() -> cb.onResult(out));
                    return;
                }

                String key = getApiKey(prov);
                if (key.isEmpty() && !"local_llm".equals(prov)) {
                    out.error = "No credential set for " + getActiveProviderLabel()
                            + ". Tap ⚙ KEYS to paste your Gemini key/OAuth token or NVIDIA NIM key.";
                    mainHandler.post(() -> cb.onResult(out));
                    return;
                }

                runAgenticLoop(prov, key, prompt, imageB64, out);
            } catch (Exception e) {
                out.error = e.getMessage();
            }

            mainHandler.post(() -> cb.onResult(out));
        });
    }

    private void runAgenticLoop(String prov, String key, String userPrompt,
                                String imageB64, ChatReply out) throws Exception {
        List<JSONObject> scratch = new ArrayList<>();
        synchronized (history) {
            scratch.addAll(history);
        }

        String curPrompt = userPrompt;
        String curImage = imageB64;
        String finalText = "";

        for (int step = 0; step < MAX_TOOL_STEPS; step++) {
            String rawReply = callProviderOnce(prov, key, buildSystemPrompt(), scratch, curPrompt, curImage);
            curImage = null; // Attach camera frame only on the first turn

            JSONObject toolCall = extractToolCall(rawReply);
            if (toolCall == null) {
                finalText = rawReply;
                break;
            }

            String toolName = toolCall.optString("tool", "");
            JSONObject toolArgs = toolCall.optJSONObject("args");
            if (toolArgs == null) toolArgs = new JSONObject();

            String toolOutput = executeTool(toolName, toolArgs);
            out.toolLogs.add(toolName + " → " + truncate(toolOutput, 180));

            scratch.add(new JSONObject().put("role", "user").put("content", curPrompt));
            scratch.add(new JSONObject().put("role", "assistant").put("content", rawReply));
            curPrompt = "TOOL_RESULT (" + toolName + "):\n" + truncate(toolOutput, 2400)
                    + "\nRespond concisely to the user (or emit another TOOL_CALL if needed).";

            if (step == MAX_TOOL_STEPS - 1) {
                finalText = callProviderOnce(prov, key, buildSystemPrompt(), scratch, curPrompt, null);
            }
        }

        out.text = finalText.trim();
        appendHistory(userPrompt, out.text);
    }

    private String buildSystemPrompt() {
        CoprocClient.Telemetry t = coproc != null ? coproc.getLatest() : new CoprocClient.Telemetry();
        int hr = t.liveHrBpm > 0 ? t.liveHrBpm : t.lastHrBpm;
        int spo2 = t.liveSpo2Pct > 0 ? t.liveSpo2Pct : t.lastSpo2Pct;
        return "You are Daily DrivrR, the built-in full-access AI assistant on a 480x640 LOKMAT APPLLP 5 MAX Android watch (Clean AOSP + KernelSU).\n"
                + "Live watch state: MCU=" + (t.hardwareReady ? "ONLINE" : "STANDBY")
                + ", HR=" + hr + " BPM, SpO2=" + spo2 + "%, OnWrist=" + t.onWrist
                + ", Steps=" + t.steps + ", BLE=" + (t.bleConnected ? "CONNECTED" : "IDLE")
                + ", PolicyTier=" + getPolicyTier() + ".\n"
                + "To take action on the watch, reply with ONE single line starting with TOOL_CALL: followed by compact JSON (no markdown fences):\n"
                + "  TOOL_CALL:{\"tool\":\"coproc_status\",\"args\":{}}\n"
                + "  TOOL_CALL:{\"tool\":\"coproc_sensor\",\"args\":{\"sensor\":\"hr|spo2|steps|tilt|accel\",\"enable\":true}}\n"
                + "  TOOL_CALL:{\"tool\":\"android_system_info\",\"args\":{}}\n"
                + "  TOOL_CALL:{\"tool\":\"launch_app\",\"args\":{\"query\":\"camera|settings|chrome|<package>\"}}\n"
                + "  TOOL_CALL:{\"tool\":\"device_control\",\"args\":{\"action\":\"volume|brightness|keyevent|wifi|bt|tap\",\"value\":\"...\"}}\n"
                + "  TOOL_CALL:{\"tool\":\"ksu_shell\",\"args\":{\"command\":\"<root shell command on Android host>\"}}\n"
                + "When no tool is needed, answer directly and concisely for a small wrist screen.";
    }

    private JSONObject extractToolCall(String reply) {
        if (reply == null) return null;
        int idx = reply.indexOf("TOOL_CALL:");
        if (idx < 0) return null;
        int start = reply.indexOf('{', idx);
        if (start < 0) return null;
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        for (int i = start; i < reply.length(); i++) {
            char ch = reply.charAt(i);
            if (inStr) {
                if (esc) esc = false;
                else if (ch == '\\') esc = true;
                else if (ch == '"') inStr = false;
            } else {
                if (ch == '"') inStr = true;
                else if (ch == '{') depth++;
                else if (ch == '}') {
                    depth--;
                    if (depth == 0) {
                        try {
                            return new JSONObject(reply.substring(start, i + 1));
                        } catch (Exception ignored) {
                            return null;
                        }
                    }
                }
            }
        }
        return null;
    }

    private String executeTool(String tool, JSONObject args) {
        String tier = getPolicyTier();
        try {
            switch (tool) {
                case "coproc_status": {
                    CoprocClient.Telemetry t = coproc.getLatest();
                    return new JSONObject()
                            .put("hardware_ready", t.hardwareReady)
                            .put("fw_version", t.fwVersion)
                            .put("ble_mac", t.bleMac)
                            .put("ble_connected", t.bleConnected)
                            .put("hr_enabled", t.hrEnabled)
                            .put("spo2_enabled", t.spo2Enabled)
                            .put("live_hr_bpm", t.liveHrBpm)
                            .put("last_hr_bpm", t.lastHrBpm)
                            .put("on_wrist", t.onWrist)
                            .put("live_spo2_pct", t.liveSpo2Pct)
                            .put("last_spo2_pct", t.lastSpo2Pct)
                            .put("steps", t.steps)
                            .put("distance", t.distance)
                            .put("calories", t.calories)
                            .toString();
                }
                case "coproc_sensor": {
                    if ("read_only".equals(tier)) return "DENIED: policy is read_only";
                    String sensor = args.optString("sensor", "hr");
                    boolean enable = args.optBoolean("enable", true);
                    coproc.setSensor(sensor, enable);
                    return "OK: set " + sensor + "=" + enable;
                }
                case "android_system_info": {
                    String cmd = "echo \"=== BATTERY ===\"; dumpsys battery | head -n 12; "
                            + "echo \"=== UPTIME ===\"; uptime; "
                            + "echo \"=== IP ===\"; ip -4 -o addr show wlan0 2>/dev/null || true; "
                            + "echo \"=== MEM ===\"; head -n 3 /proc/meminfo";
                    return hasKsuRootAccess() ? runSuShellRaw(cmd) : runLocalShell(cmd);
                }
                case "launch_app": {
                    if ("read_only".equals(tier)) return "DENIED: policy is read_only";
                    String q = args.optString("query", args.optString("package", "")).trim().toLowerCase(Locale.US);
                    if (q.isEmpty()) return "ERROR: missing app query";
                    PackageManager pm = context.getPackageManager();
                    Intent direct = pm.getLaunchIntentForPackage(q);
                    if (direct != null) {
                        direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        context.startActivity(direct);
                        return "LAUNCHED: " + q;
                    }
                    for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
                        String pkg = ai.packageName.toLowerCase(Locale.US);
                        String lbl = String.valueOf(pm.getApplicationLabel(ai)).toLowerCase(Locale.US);
                        if (pkg.contains(q) || lbl.contains(q)) {
                            Intent launch = pm.getLaunchIntentForPackage(ai.packageName);
                            if (launch != null) {
                                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                context.startActivity(launch);
                                return "LAUNCHED: " + lbl + " (" + ai.packageName + ")";
                            }
                        }
                    }
                    return "NOT_FOUND: no launchable app matching '" + q + "'";
                }
                case "device_control": {
                    if ("read_only".equals(tier)) return "DENIED: policy is read_only";
                    String action = args.optString("action", "").toLowerCase(Locale.US);
                    String val = args.optString("value", "");
                    if ("brightness".equals(action)) {
                        return runSuShellRaw("settings put system screen_brightness_mode 0 && settings put system screen_brightness " + val.replaceAll("[^0-9]", ""));
                    } else if ("keyevent".equals(action)) {
                        return runSuShellRaw("input keyevent " + val.replaceAll("[^A-Za-z0-9_]", ""));
                    } else if ("wifi".equals(action)) {
                        return runSuShellRaw("svc wifi " + ("on".equalsIgnoreCase(val) || "enable".equalsIgnoreCase(val) ? "enable" : "disable"));
                    } else if ("bt".equals(action) || "bluetooth".equals(action)) {
                        return runSuShellRaw("svc bluetooth " + ("on".equalsIgnoreCase(val) || "enable".equalsIgnoreCase(val) ? "enable" : "disable"));
                    } else if ("tap".equals(action)) {
                        return runSuShellRaw("input tap " + val.replaceAll("[^0-9 ]", ""));
                    } else if ("volume".equals(action)) {
                        return runSuShellRaw("media volume --stream 3 --set " + val.replaceAll("[^0-9]", ""));
                    }
                    return "UNKNOWN device_control action: " + action;
                }
                case "ksu_shell": {
                    if ("read_only".equals(tier) || "daily_driver".equals(tier)) {
                        return "DENIED: ksu_shell requires confirm_root or ksu_unrestricted (current: " + tier + ")";
                    }
                    String cmd = args.optString("command", "").trim();
                    if (cmd.isEmpty()) return "ERROR: empty command";
                    if ("confirm_root".equals(tier)) {
                        if (!awaitOwnerApproval("ksu_shell", cmd)) {
                            return "DENIED_BY_OWNER: user rejected root command";
                        }
                    }
                    return runSuShellRaw(cmd);
                }
                default:
                    return "UNKNOWN_TOOL: " + tool;
            }
        } catch (Exception e) {
            return "TOOL_ERROR: " + e.getMessage();
        }
    }

    private boolean awaitOwnerApproval(String tool, String summary) {
        ApprovalHandler h = approvalHandler;
        if (h == null) return false;
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean approved = new AtomicBoolean(false);
        mainHandler.post(() -> h.requestApproval(tool, summary, ok -> {
            approved.set(ok);
            latch.countDown();
        }));
        try {
            latch.await(60, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {}
        return approved.get();
    }

    private String callProviderOnce(String prov, String key, String sysPrompt,
                                    List<JSONObject> hist, String prompt, String imageB64) throws Exception {
        String model = getModel(prov);

        if ("gemini".equals(prov)) {
            boolean isOAuth = key.startsWith("ya29.");
            String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent";
            JSONObject headers = new JSONObject();
            if (isOAuth) {
                headers.put("Authorization", "Bearer " + key);
            } else {
                headers.put("x-goog-api-key", key);
            }

            JSONArray contents = new JSONArray();
            for (JSONObject m : hist) {
                String role = "assistant".equals(m.optString("role")) ? "model" : "user";
                contents.put(new JSONObject().put("role", role)
                        .put("parts", new JSONArray().put(new JSONObject().put("text", m.optString("content")))));
            }
            JSONArray parts = new JSONArray();
            parts.put(new JSONObject().put("text", prompt));
            if (imageB64 != null) {
                parts.put(new JSONObject().put("inline_data",
                        new JSONObject().put("mime_type", "image/jpeg").put("data", imageB64)));
            }
            contents.put(new JSONObject().put("role", "user").put("parts", parts));

            JSONObject body = new JSONObject();
            body.put("system_instruction", new JSONObject().put("parts",
                    new JSONArray().put(new JSONObject().put("text", sysPrompt))));
            body.put("contents", contents);

            JSONObject resp = httpPostJson(url, headers, body, 60000);
            JSONArray respParts = resp.getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < respParts.length(); i++) {
                sb.append(respParts.getJSONObject(i).optString("text", ""));
            }
            return sb.toString().trim();
        }

        if ("anthropic".equals(prov)) {
            JSONObject headers = new JSONObject();
            headers.put("x-api-key", key);
            headers.put("anthropic-version", "2023-06-01");
            JSONArray msgs = new JSONArray();
            for (JSONObject m : hist) {
                String role = "assistant".equals(m.optString("role")) ? "assistant" : "user";
                msgs.put(new JSONObject().put("role", role).put("content", m.optString("content")));
            }
            if (imageB64 != null) {
                JSONArray blocks = new JSONArray();
                blocks.put(new JSONObject().put("type", "image").put("source",
                        new JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", imageB64)));
                blocks.put(new JSONObject().put("type", "text").put("text", prompt));
                msgs.put(new JSONObject().put("role", "user").put("content", blocks));
            } else {
                msgs.put(new JSONObject().put("role", "user").put("content", prompt));
            }
            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("max_tokens", 1024);
            body.put("system", sysPrompt);
            body.put("messages", msgs);
            JSONObject resp = httpPostJson("https://api.anthropic.com/v1/messages", headers, body, 60000);
            JSONArray blocks = resp.getJSONArray("content");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < blocks.length(); i++) {
                sb.append(blocks.getJSONObject(i).optString("text", ""));
            }
            return sb.toString().trim();
        }

        // OpenAI-compatible: NVIDIA NIM Free Tier, ChatGPT/OpenAI, Local LLM
        String url = "nvidia_nim".equals(prov)
                ? "https://integrate.api.nvidia.com/v1/chat/completions"
                : ("openai".equals(prov) ? "https://api.openai.com/v1/chat/completions" : getLocalBaseUrl());

        JSONObject headers = new JSONObject();
        if (!key.isEmpty()) headers.put("Authorization", "Bearer " + key);

        JSONArray msgs = new JSONArray();
        msgs.put(new JSONObject().put("role", "system").put("content", sysPrompt));
        for (JSONObject m : hist) msgs.put(m);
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
        JSONObject msgObj = resp.getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        String content = msgObj.isNull("content") ? "" : msgObj.optString("content", "");
        if (content.isEmpty() && !msgObj.isNull("reasoning_content")) {
            content = msgObj.optString("reasoning_content", "");
        }
        return content.trim();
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

    public boolean hasKsuRootAccess() {
        String out = runSuShellRaw("id");
        return out != null && out.contains("uid=0");
    }

    public String runSuShell(String cmd) {
        return runSuShellRaw(cmd);
    }

    private String runSuShellRaw(String cmd) {
        // KernelSU-Next supports `su -c <cmd>` or `su 0 sh -c <cmd>` for allowlisted UIDs
        String[][] attempts = {
            { "su", "0", "sh", "-c", cmd },
            { "su", "-c", cmd }
        };
        String lastErr = "";
        for (String[] argv : attempts) {
            try {
                Process p = new ProcessBuilder(argv).redirectErrorStream(true).start();
                BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null && sb.length() < 3500) {
                    sb.append(line).append('\n');
                }
                p.waitFor();
                if (p.exitValue() == 0) {
                    return sb.length() > 0 ? sb.toString().trim() : "(ok)";
                }
                lastErr = sb.length() > 0 ? sb.toString().trim() : ("exit " + p.exitValue());
            } catch (Exception e) {
                lastErr = e.getMessage();
            }
        }
        return "su error: " + lastErr;
    }

    private String runLocalShell(String cmd) {
        try {
            Process p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null && sb.length() < 3500) {
                sb.append(line).append('\n');
            }
            p.waitFor();
            return sb.length() > 0 ? sb.toString().trim() : "(ok)";
        } catch (Exception e) {
            return "sh error: " + e.getMessage();
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    private static JSONObject httpPostJson(String urlStr, JSONObject extraHeaders, JSONObject body, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(Math.min(timeoutMs, 12000));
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
        try (OutputStream os = conn.getOutputStream()) { os.write(raw); }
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
            throw new RuntimeException("HTTP " + code + ": " + truncate(sb.toString(), 240));
        }
        return new JSONObject(sb.toString());
    }
}
