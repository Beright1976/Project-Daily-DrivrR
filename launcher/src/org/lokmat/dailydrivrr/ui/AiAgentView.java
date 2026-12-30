package org.lokmat.dailydrivrr.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.lokmat.dailydrivrr.ai.AgentBridge;

import java.util.Locale;

/**
 * Swipe-Left Rabbit R1-Inspired Full-Access AI Agent Interface (480x640 optimized).
 * Runs 100% natively inside DailyDrivrR-Launcher (zero chroot or Python daemon required).
 */
public class AiAgentView extends LinearLayout {

    public interface AiCallback {
        void onCloseRequested();
        void onVoiceCaptureRequested();
        void onCameraVisionRequested();
        void onProviderOrPolicyChanged();
    }

    private final Context ctx;
    private final AgentBridge agent;
    private final AiCallback callback;

    private final Button providerBtn;
    private final TextView statusPill;
    private final LinearLayout transcriptBox;
    private final ScrollView transcriptScroll;
    private final EditText inputField;
    private final Button pttBtn;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean ttsEnabled = true;
    private String pendingImageB64 = null;

    public AiAgentView(Context context, AgentBridge agent, AiCallback cb) {
        super(context);
        this.ctx = context;
        this.agent = agent;
        this.callback = cb;

        setOrientation(VERTICAL);
        setBackgroundColor(0xFF07080B);
        setPadding(14, 12, 14, 12);

        agent.setApprovalHandler((tool, summary, decision) -> showApprovalDialog(tool, summary, decision));

        tts = new TextToSpeech(ctx, status -> {
            if (status == TextToSpeech.SUCCESS) {
                tts.setLanguage(Locale.US);
                ttsReady = true;
            }
        });

        // Header Bar: KEYS | PROVIDER SWITCHER | HOME →
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        Button cfgBtn = makeChip("⚙ KEYS", 0xFF1E293B, 0xFFCBD5E1);
        cfgBtn.setOnClickListener(v -> showConfigDialog());
        top.addView(cfgBtn);

        providerBtn = makeChip(agent.getActiveProviderLabel() + " ▾", 0xFF2B140C, 0xFFFF6B2B);
        LayoutParams plp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        plp.setMargins(6, 0, 6, 0);
        providerBtn.setLayoutParams(plp);
        providerBtn.setOnClickListener(v -> showProviderPicker());
        top.addView(providerBtn);

        Button homeBtn = makeChip("HOME →", 0xFF1E293B, 0xFFE2E8F0);
        homeBtn.setOnClickListener(v -> { if (callback != null) callback.onCloseRequested(); });
        top.addView(homeBtn);
        addView(top);

        // Status LED Bar (KEY / KSU / MCU / Policy Tier — tap to cycle KSU tier)
        statusPill = new TextView(ctx);
        statusPill.setTypeface(Typeface.MONOSPACE);
        statusPill.setTextSize(10.5f);
        statusPill.setTextColor(0xFF94A3B8);
        statusPill.setPadding(6, 6, 6, 6);
        statusPill.setOnClickListener(v -> {
            agent.cyclePolicyTier();
            refreshStatus();
            if (callback != null) callback.onProviderOrPolicyChanged();
        });
        addView(statusPill);

        // Transcript Scroll Area
        transcriptScroll = new ScrollView(ctx);
        transcriptScroll.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        transcriptBox = new LinearLayout(ctx);
        transcriptBox.setOrientation(VERTICAL);
        transcriptBox.setPadding(2, 4, 2, 10);
        transcriptScroll.addView(transcriptBox);
        addView(transcriptScroll);

        appendBubble("SYSTEM",
                "Daily DrivrR AI built right into Launcher (zero chroot).\n"
                + "• Tap ⚙ KEYS for Gemini (API Key AIza... or OAuth ya29...) or NVIDIA NIM.\n"
                + "• Tap status bar above to switch access tier (CONFIRM_ROOT / KSU_UNRESTRICTED).\n"
                + "• Ask naturally to control sensors, apps, settings, or run '/su <cmd>'.",
                0xFF111827, 0xFF94A3B8);

        // Text Input + Vision + Send Row
        LinearLayout inputRow = new LinearLayout(ctx);
        inputRow.setOrientation(HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setPadding(0, 6, 0, 6);

        Button camBtn = makeChip("📷", 0xFF161F2C, 0xFFF8FAFC);
        camBtn.setOnClickListener(v -> { if (callback != null) callback.onCameraVisionRequested(); });
        inputRow.addView(camBtn);

        inputField = new EditText(ctx);
        inputField.setHint("Ask or command...");
        inputField.setHintTextColor(0xFF64748B);
        inputField.setTextColor(0xFFF8FAFC);
        inputField.setTextSize(13f);
        inputField.setSingleLine(true);
        inputField.setPadding(12, 8, 12, 8);
        inputField.setBackground(roundBox(0xFF141B26, 12));
        LayoutParams ilp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        ilp.setMargins(6, 0, 6, 0);
        inputField.setLayoutParams(ilp);
        inputRow.addView(inputField);

        Button sendBtn = makeChip("SEND", 0xFFFF4D00, 0xFFFFFFFF);
        sendBtn.setOnClickListener(v -> {
            String txt = inputField.getText().toString().trim();
            if (!txt.isEmpty()) {
                inputField.setText("");
                submitPrompt(txt);
            }
        });
        inputRow.addView(sendBtn);
        addView(inputRow);

        // Large Tactile R1 Push-to-Talk Bar + TTS Toggle
        LinearLayout pttRow = new LinearLayout(ctx);
        pttRow.setOrientation(HORIZONTAL);
        pttRow.setGravity(Gravity.CENTER_VERTICAL);

        pttBtn = new Button(ctx);
        pttBtn.setText("●  PUSH TO TALK");
        pttBtn.setTextColor(0xFFFFFFFF);
        pttBtn.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pttBtn.setTextSize(14f);
        pttBtn.setBackground(roundBox(0xFFFF4D00, 22));
        pttBtn.setLayoutParams(new LayoutParams(0, 74, 1f));
        pttBtn.setOnClickListener(v -> { if (callback != null) callback.onVoiceCaptureRequested(); });
        pttRow.addView(pttBtn);

        Button ttsBtn = makeChip("🔊", 0xFF161F2C, 0xFF34D399);
        LayoutParams tlp = new LayoutParams(LayoutParams.WRAP_CONTENT, 74);
        tlp.leftMargin = 8;
        ttsBtn.setLayoutParams(tlp);
        ttsBtn.setOnClickListener(v -> {
            ttsEnabled = !ttsEnabled;
            ttsBtn.setText(ttsEnabled ? "🔊" : "🔇");
            ttsBtn.setTextColor(ttsEnabled ? 0xFF34D399 : 0xFF64748B);
            if (!ttsEnabled && tts != null) tts.stop();
        });
        pttRow.addView(ttsBtn);
        addView(pttRow);

        refreshStatus();
    }

    public void attachVisionImage(String base64Jpeg) {
        this.pendingImageB64 = base64Jpeg;
        appendBubble("VISION", "📷 Frame captured (" + (base64Jpeg.length() / 1024) + " KB). Tap SEND to analyze.", 0xFF172554, 0xFF93C5FD);
        if (inputField.getText().toString().trim().isEmpty()) {
            inputField.setText("Describe what you see in this photo.");
        }
    }

    public void submitPrompt(String prompt) {
        String img = pendingImageB64;
        pendingImageB64 = null;
        appendBubble("YOU", prompt + (img != null ? " [📷]" : ""), 0xFF1E293B, 0xFFF8FAFC);
        pttBtn.setText("⋯  THINKING");
        pttBtn.setEnabled(false);

        agent.sendPrompt(prompt, img, reply -> {
            pttBtn.setText("●  PUSH TO TALK");
            pttBtn.setEnabled(true);
            if (reply.error != null) {
                appendBubble("ERROR", reply.error, 0xFF450A0A, 0xFFFCA5A5);
                return;
            }
            for (String toolLog : reply.toolLogs) {
                appendBubble("TOOL", toolLog, 0xFF1A1F2B, 0xFFFDE68A);
            }
            String tag = reply.provider.toUpperCase(Locale.US) + " · BUILT-IN";
            appendBubble(tag, reply.text, 0xFF14110F, 0xFFF8FAFC);
            if (ttsEnabled && ttsReady && reply.text != null && !reply.text.isEmpty()) {
                String spoken = reply.text.length() > 300 ? reply.text.substring(0, 300) : reply.text;
                tts.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, "dd_reply");
            }
        });
    }

    public void refreshStatus() {
        providerBtn.setText(agent.getActiveProviderLabel() + " ▾");
        agent.checkStatus((hasKey, hasKsu, mcuReady) -> {
            String s = (hasKey ? "● KEY:OK" : "○ NO-KEY")
                    + " | " + (hasKsu ? "KSU:ROOT" : "NO-ROOT")
                    + " | " + (mcuReady ? "MCU:OK" : "MCU:STD")
                    + " | " + agent.getPolicyTier().toUpperCase(Locale.US);
            statusPill.setText(s);
            statusPill.setTextColor(hasKey && hasKsu ? 0xFF34D399 : (hasKey ? 0xFF38BDF8 : 0xFFF59E0B));
        });
    }

    private void showApprovalDialog(String tool, String argsSummary, AgentBridge.ApprovalDecision decision) {
        new AlertDialog.Builder(ctx)
                .setTitle("Approve KSU Root Action?")
                .setMessage("Tool: " + tool + "\n\nCommand:\n" + argsSummary)
                .setCancelable(false)
                .setPositiveButton("APPROVE", (d, w) -> {
                    appendBubble("APPROVED", tool + ": " + argsSummary, 0xFF064E3B, 0xFF6EE7B7);
                    decision.decide(true);
                })
                .setNegativeButton("DENY", (d, w) -> {
                    appendBubble("DENIED", tool + ": " + argsSummary, 0xFF450A0A, 0xFFFCA5A5);
                    decision.decide(false);
                })
                .show();
    }

    private void showProviderPicker() {
        new AlertDialog.Builder(ctx)
                .setTitle("Select Built-In AI Provider")
                .setItems(AgentBridge.PROVIDER_LABELS, (d, which) -> {
                    agent.setActiveProvider(AgentBridge.PROVIDERS[which]);
                    refreshStatus();
                    if (callback != null) callback.onProviderOrPolicyChanged();
                })
                .show();
    }

    private void showConfigDialog() {
        String prov = agent.getActiveProvider();
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(VERTICAL);
        box.setPadding(24, 16, 24, 8);

        TextView lblKey = new TextView(ctx);
        if ("gemini".equals(prov)) {
            lblKey.setText("Gemini API Key (AIza...) OR Google OAuth Token (ya29...):");
        } else {
            lblKey.setText("API Key (" + agent.getActiveProviderLabel() + "):");
        }
        box.addView(lblKey);

        EditText etKey = new EditText(ctx);
        etKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        etKey.setText(agent.getApiKey(prov));
        box.addView(etKey);

        if ("gemini".equals(prov) || "nvidia_nim".equals(prov)) {
            Button getBtn = new Button(ctx);
            getBtn.setText("gemini".equals(prov) ? "🌐 OPEN GOOGLE AI STUDIO (FREE KEY)" : "🌐 OPEN NVIDIA BUILD (FREE KEY)");
            getBtn.setOnClickListener(v -> {
                String u = "gemini".equals(prov)
                        ? "https://aistudio.google.com/apikey"
                        : "https://build.nvidia.com/";
                try {
                    ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Exception ignored) {}
            });
            box.addView(getBtn);
        }

        TextView lblModel = new TextView(ctx);
        lblModel.setText("Model ID:");
        box.addView(lblModel);

        EditText etModel = new EditText(ctx);
        etModel.setText(agent.getModel(prov));
        box.addView(etModel);

        EditText etUrl = new EditText(ctx);
        if ("local_llm".equals(prov)) {
            TextView lblUrl = new TextView(ctx);
            lblUrl.setText("Local OpenAI-Compat Endpoint URL:");
            box.addView(lblUrl);
            etUrl.setText(agent.getLocalBaseUrl());
            box.addView(etUrl);
        }

        new AlertDialog.Builder(ctx)
                .setTitle("Configure " + agent.getActiveProviderLabel())
                .setView(box)
                .setPositiveButton("SAVE", (d, w) -> {
                    agent.setApiKey(prov, etKey.getText().toString());
                    agent.setModel(prov, etModel.getText().toString());
                    if ("local_llm".equals(prov)) agent.setLocalBaseUrl(etUrl.getText().toString());
                    Toast.makeText(ctx, "Saved " + agent.getActiveProviderLabel(), Toast.LENGTH_SHORT).show();
                    refreshStatus();
                    if (callback != null) callback.onProviderOrPolicyChanged();
                })
                .setNeutralButton("CLEAR CHAT", (d, w) -> {
                    agent.clearHistory();
                    transcriptBox.removeAllViews();
                })
                .setNegativeButton("CANCEL", null)
                .show();
    }

    private void appendBubble(String sender, String text, int bg, int fg) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(VERTICAL);
        card.setBackground(roundBox(bg, 14));
        card.setPadding(12, 8, 12, 8);
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = 8;
        card.setLayoutParams(lp);

        TextView head = new TextView(ctx);
        head.setText(sender);
        head.setTextColor(0xFFFF6B2B);
        head.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        head.setTextSize(10f);
        card.addView(head);

        TextView body = new TextView(ctx);
        body.setText(text);
        body.setTextColor(fg);
        body.setTextSize(12.5f);
        card.addView(body);

        transcriptBox.addView(card);
        transcriptScroll.post(() -> transcriptScroll.fullScroll(View.FOCUS_DOWN));
    }

    public void shutdown() {
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
    }

    private Button makeChip(String text, int bg, int fg) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextColor(fg);
        b.setTextSize(11f);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setBackground(roundBox(bg, 12));
        b.setPadding(12, 8, 12, 8);
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        return b;
    }

    private GradientDrawable roundBox(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }
}
