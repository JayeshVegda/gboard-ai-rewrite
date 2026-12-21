package dev.arch.gboardairewrite;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Direct-Boot-safe prompt configuration store.
 *
 * <p>Reads saved prompts from Rambler Enhancements ({@code rambler_enhancements_prefs}) when
 * present, auto-matching a British English prompt by default, and supports user-selected or
 * standalone custom prompts configured via long-pressing the rewrite button.</p>
 */
public final class PromptConfigStore {
    private static final String TAG = "GboardAiRewrite";

    public static final String PREF_FILE = "gboard_ai_rewrite_prefs";
    public static final String PREF_KEY_MODE = "pref_rewrite_prompt_mode";
    public static final String PREF_KEY_RAMBLER_PROMPT_ID = "pref_rewrite_rambler_prompt_id";
    public static final String PREF_KEY_CUSTOM_PROMPT = "pref_rewrite_custom_prompt";
    public static final String PREF_KEY_AUTO_SEND_MODE = "pref_rewrite_auto_send_mode";

    public static final String RAMBLER_PREF_FILE = "rambler_enhancements_prefs";
    public static final String RAMBLER_KEY_SAVED_PROMPTS = "pref_rambler_ai_write_saved_prompts_v1";

    public static final String MODE_AUTO_BRITISH = "auto_british";
    public static final String MODE_RAMBLER_ID = "rambler_id";
    public static final String MODE_CUSTOM = "custom";

    public static final String AUTO_SEND_OFF = "off";
    public static final String AUTO_SEND_SMART = "smart";
    public static final String AUTO_SEND_IME_ACTION = "ime_send";
    public static final String AUTO_SEND_ENTER = "enter";

    public static final String DEFAULT_BRITISH_PROMPT =
            "Rewrite this in natural British English, fixing spelling, grammar, and punctuation while preserving the original meaning and tone.";

    public static final class RamblerPrompt {
        public final String id;
        public final String label;
        public final String instruction;

        public RamblerPrompt(String id, String label, String instruction) {
            this.id = id == null ? "" : id.trim();
            this.label = label == null ? "" : label.trim();
            this.instruction = instruction == null ? "" : instruction.trim();
        }
    }

    public static final class ActivePrompt {
        public final String mode;
        public final String label;
        public final String instruction;
        public final String source;

        public ActivePrompt(String mode, String label, String instruction, String source) {
            this.mode = mode;
            this.label = label;
            this.instruction = instruction;
            this.source = source;
        }
    }

    private PromptConfigStore() {
    }

    public static Context directBootContext(Context context) {
        if (context == null) {
            return null;
        }
        Context app = context.getApplicationContext();
        Context base = app != null ? app : context;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                Context dps = base.createDeviceProtectedStorageContext();
                if (dps != null) {
                    return dps;
                }
            } catch (Throwable ignored) {
                // Unit test environments may return null or throw on DPS context.
            }
        }
        return base;
    }

    private static SharedPreferences ownPrefs(Context context) {
        Context safe = directBootContext(context);
        return safe == null ? null : safe.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
    }

    private static SharedPreferences ramblerPrefs(Context context) {
        Context safe = directBootContext(context);
        return safe == null ? null : safe.getSharedPreferences(RAMBLER_PREF_FILE, Context.MODE_PRIVATE);
    }

    public static ActivePrompt resolveActivePrompt(Context context) {
        SharedPreferences prefs = ownPrefs(context);
        String mode = prefs != null ? prefs.getString(PREF_KEY_MODE, MODE_AUTO_BRITISH) : MODE_AUTO_BRITISH;
        String customText = prefs != null ? safeTrim(prefs.getString(PREF_KEY_CUSTOM_PROMPT, "")) : "";
        String selectedRamblerId = prefs != null ? safeTrim(prefs.getString(PREF_KEY_RAMBLER_PROMPT_ID, "")) : "";

        List<RamblerPrompt> ramblerPrompts = readRamblerSavedPrompts(context);

        if (MODE_CUSTOM.equals(mode) && !customText.isEmpty()) {
            return new ActivePrompt(MODE_CUSTOM, "Custom prompt", customText, "custom");
        }

        if (MODE_RAMBLER_ID.equals(mode) && !selectedRamblerId.isEmpty()) {
            for (RamblerPrompt p : ramblerPrompts) {
                if (p.id.equals(selectedRamblerId) && !p.instruction.isEmpty()) {
                    return new ActivePrompt(
                            MODE_RAMBLER_ID,
                            p.label.isEmpty() ? "Rambler prompt" : p.label,
                            p.instruction,
                            "rambler_selected");
                }
            }
        }

        RamblerPrompt britishMatch = findBritishPrompt(ramblerPrompts);
        if (britishMatch != null) {
            return new ActivePrompt(
                    MODE_AUTO_BRITISH,
                    britishMatch.label.isEmpty() ? "British English (Rambler)" : britishMatch.label,
                    britishMatch.instruction,
                    "rambler_auto_british");
        }

        if (!customText.isEmpty()) {
            return new ActivePrompt(MODE_CUSTOM, "Custom prompt", customText, "custom_fallback");
        }

        return new ActivePrompt(
                MODE_AUTO_BRITISH,
                "British English (Default)",
                DEFAULT_BRITISH_PROMPT,
                "builtin_default");
    }

    public static boolean setAutoBritishMode(Context context) {
        SharedPreferences prefs = ownPrefs(context);
        return prefs != null && prefs.edit()
                .putString(PREF_KEY_MODE, MODE_AUTO_BRITISH)
                .commit();
    }

    public static boolean setRamblerPromptMode(Context context, String promptId) {
        SharedPreferences prefs = ownPrefs(context);
        if (prefs == null || promptId == null || promptId.trim().isEmpty()) {
            return false;
        }
        return prefs.edit()
                .putString(PREF_KEY_MODE, MODE_RAMBLER_ID)
                .putString(PREF_KEY_RAMBLER_PROMPT_ID, promptId.trim())
                .commit();
    }

    public static boolean setCustomPromptMode(Context context, String instruction) {
        SharedPreferences prefs = ownPrefs(context);
        String clean = safeTrim(instruction);
        if (prefs == null || clean.isEmpty()) {
            return false;
        }
        return prefs.edit()
                .putString(PREF_KEY_MODE, MODE_CUSTOM)
                .putString(PREF_KEY_CUSTOM_PROMPT, clean)
                .commit();
    }

    public static String readCustomPromptDraft(Context context) {
        SharedPreferences prefs = ownPrefs(context);
        if (prefs == null) {
            return DEFAULT_BRITISH_PROMPT;
        }
        String custom = safeTrim(prefs.getString(PREF_KEY_CUSTOM_PROMPT, ""));
        if (!custom.isEmpty()) {
            return custom;
        }
        ActivePrompt active = resolveActivePrompt(context);
        return active.instruction;
    }

    public static String readAutoSendMode(Context context) {
        SharedPreferences prefs = ownPrefs(context);
        if (prefs == null) {
            return AUTO_SEND_OFF;
        }
        return normalizeAutoSendMode(prefs.getString(PREF_KEY_AUTO_SEND_MODE, AUTO_SEND_OFF));
    }

    public static boolean writeAutoSendMode(Context context, String mode) {
        SharedPreferences prefs = ownPrefs(context);
        if (prefs == null) {
            return false;
        }
        return prefs.edit()
                .putString(PREF_KEY_AUTO_SEND_MODE, normalizeAutoSendMode(mode))
                .commit();
    }

    public static String normalizeAutoSendMode(String mode) {
        if (AUTO_SEND_SMART.equals(mode)
                || AUTO_SEND_IME_ACTION.equals(mode)
                || AUTO_SEND_ENTER.equals(mode)) {
            return mode;
        }
        return AUTO_SEND_OFF;
    }

    public static List<RamblerPrompt> readRamblerSavedPrompts(Context context) {
        SharedPreferences prefs = ramblerPrefs(context);
        if (prefs == null) {
            return Collections.emptyList();
        }
        try {
            return parseRamblerPromptsJson(prefs.getString(RAMBLER_KEY_SAVED_PROMPTS, "[]"));
        } catch (Throwable err) {
            Log.w(TAG, "Failed reading Rambler saved prompts", err);
            return Collections.emptyList();
        }
    }

    static List<RamblerPrompt> parseRamblerPromptsJson(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<RamblerPrompt> list = new ArrayList<RamblerPrompt>();
        try {
            JSONArray array = new JSONArray(rawJson);
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null) {
                    continue;
                }
                String instruction = safeTrim(obj.optString("instruction", ""));
                if (instruction.isEmpty()) {
                    continue;
                }
                String id = safeTrim(obj.optString("id", ""));
                if (id.isEmpty()) {
                    id = "idx_" + i;
                }
                String label = safeTrim(obj.optString("label", ""));
                list.add(new RamblerPrompt(id, label, instruction));
            }
        } catch (Throwable err) {
            Log.w(TAG, "Failed parsing Rambler prompts JSON", err);
        }
        return list;
    }

    static RamblerPrompt findBritishPrompt(List<RamblerPrompt> prompts) {
        if (prompts == null || prompts.isEmpty()) {
            return null;
        }
        for (RamblerPrompt p : prompts) {
            String lbl = p.label.toLowerCase(Locale.ROOT);
            if (lbl.contains("british") || lbl.contains("en-gb") || lbl.contains("uk english")) {
                return p;
            }
        }
        for (RamblerPrompt p : prompts) {
            String instr = p.instruction.toLowerCase(Locale.ROOT);
            if (instr.contains("british") || instr.contains("en-gb") || instr.contains("uk english")) {
                return p;
            }
        }
        return null;
    }

    private static String safeTrim(String value) {
        return value == null ? "" : value.trim();
    }
}
