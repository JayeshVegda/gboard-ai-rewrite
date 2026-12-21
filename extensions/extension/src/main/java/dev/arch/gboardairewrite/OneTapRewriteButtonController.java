package dev.arch.gboardairewrite;

import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.List;

/**
 * Mounts a permanent one-tap ✨ AI Rewrite button directly beside Gboard's microphone icon
 * inside {@code keyboard_header_view_holder} without overlapping suggestions or toolbar chips.
 */
public final class OneTapRewriteButtonController {
    private static final String TAG = "GboardAiRewrite";
    private static final String BUTTON_TAG = "gboard_one_tap_ai_rewrite_btn";
    private static final int RETRY_MAX_ATTEMPTS = 4;
    private static final long RETRY_DELAY_MS = 110L;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Object ATTACH_TOKEN = new Object();

    private static WeakReference<InputMethodService> activeService = new WeakReference<>(null);
    private static WeakReference<ViewGroup> observedHeaderHolder = new WeakReference<>(null);
    private static WeakReference<FrameLayout> activeButton = new WeakReference<>(null);
    private static ViewGroup.OnHierarchyChangeListener headerHierarchyListener;
    private static View.OnLayoutChangeListener headerLayoutListener;
    private static volatile int cachedHeaderHolderId;
    private static volatile int cachedPowerKeyId;
    private static volatile int cachedEndExtraKeyId;
    private static volatile int generatedButtonId;

    private OneTapRewriteButtonController() {
    }

    public static void onInputViewStarted(InputMethodService service, EditorInfo editorInfo) {
        activeService = new WeakReference<>(service);
        MAIN_HANDLER.removeCallbacksAndMessages(ATTACH_TOKEN);
        scheduleAttach(service, 0);
    }

    public static void refreshAvailability() {
        FrameLayout btn = activeButton.get();
        if (btn != null) {
            updateButtonVisualState(btn);
        }
    }

    public static void onInputEnded() {
        MAIN_HANDLER.removeCallbacksAndMessages(ATTACH_TOKEN);
        FrameLayout btn = activeButton.get();
        if (btn != null) {
            setLoadingState(btn, false);
        }
    }

    public static void onServiceDestroyed() {
        MAIN_HANDLER.removeCallbacksAndMessages(ATTACH_TOKEN);
        detachHeaderListeners();
        activeButton.clear();
        activeService.clear();
    }

    private static void scheduleAttach(InputMethodService service, int attempt) {
        if (service == null) {
            return;
        }
        long delay = attempt == 0 ? 0L : RETRY_DELAY_MS * attempt;
        MAIN_HANDLER.postAtTime(() -> {
            if (activeService.get() != service) {
                return;
            }
            if (!attachNow(service) && attempt < RETRY_MAX_ATTEMPTS) {
                scheduleAttach(service, attempt + 1);
            }
        }, ATTACH_TOKEN, android.os.SystemClock.uptimeMillis() + delay);
    }

    private static boolean attachNow(InputMethodService service) {
        try {
            Dialog dialog = service.getWindow();
            if (dialog == null) {
                return false;
            }
            Window window = dialog.getWindow();
            if (window == null) {
                return false;
            }
            View decor = window.getDecorView();
            if (decor == null) {
                return false;
            }
            View root = decor.findViewById(android.R.id.inputArea);
            if (root == null) {
                root = decor;
            }
            ViewGroup headerHolder = findHeaderHolder(root, service);
            if (headerHolder == null) {
                return false;
            }
            ensureHeaderObservers(service, headerHolder);
            return mountIntoHeader(service, headerHolder);
        } catch (Throwable err) {
            Log.w(TAG, "attachNow failed", err);
            return false;
        }
    }

    private static void ensureHeaderObservers(InputMethodService service, ViewGroup headerHolder) {
        if (observedHeaderHolder.get() == headerHolder) {
            return;
        }
        detachHeaderListeners();
        headerHierarchyListener = new ViewGroup.OnHierarchyChangeListener() {
            @Override
            public void onChildViewAdded(View parent, View child) {
                MAIN_HANDLER.post(() -> {
                    if (activeService.get() == service) {
                        mountIntoHeader(service, headerHolder);
                    }
                });
            }

            @Override
            public void onChildViewRemoved(View parent, View child) {
                MAIN_HANDLER.post(() -> {
                    if (activeService.get() == service) {
                        mountIntoHeader(service, headerHolder);
                    }
                });
            }
        };
        headerLayoutListener = (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (activeService.get() == service) {
                FrameLayout btn = activeButton.get();
                if (btn == null || !btn.isAttachedToWindow()) {
                    mountIntoHeader(service, headerHolder);
                } else {
                    syncButtonTint(btn, headerHolder);
                }
            }
        };
        headerHolder.setOnHierarchyChangeListener(headerHierarchyListener);
        headerHolder.addOnLayoutChangeListener(headerLayoutListener);
        observedHeaderHolder = new WeakReference<>(headerHolder);
    }

    private static void detachHeaderListeners() {
        ViewGroup holder = observedHeaderHolder.get();
        if (holder != null) {
            if (headerHierarchyListener != null) {
                holder.setOnHierarchyChangeListener(null);
            }
            if (headerLayoutListener != null) {
                holder.removeOnLayoutChangeListener(headerLayoutListener);
            }
        }
        observedHeaderHolder.clear();
        headerHierarchyListener = null;
        headerLayoutListener = null;
    }

    private static boolean mountIntoHeader(InputMethodService service, ViewGroup headerHolder) {
        int powerKeyId = resolveResourceId(service, "key_pos_header_power_key", cachedPowerKeyId);
        if (powerKeyId == 0) {
            return false;
        }
        cachedPowerKeyId = powerKeyId;
        int endExtraKeyId = resolveResourceId(
                service, "key_pos_header_end_extra_key", cachedEndExtraKeyId);
        cachedEndExtraKeyId = endExtraKeyId;

        View powerKey = headerHolder.findViewById(powerKeyId);
        if (powerKey == null) {
            return false;
        }
        ViewParent powerParent = powerKey.getParent();
        if (!(powerParent instanceof ViewGroup container)) {
            return false;
        }

        // Check if our button is already mounted in this header subtree.
        View existing = container.findViewWithTag(BUTTON_TAG);
        if (existing instanceof FrameLayout existingBtn) {
            activeButton = new WeakReference<>(existingBtn);
            syncButtonTint(existingBtn, headerHolder);
            updateButtonVisualState(existingBtn);
            return true;
        }

        FrameLayout button = buildButton(service);
        if (mountIntoConstraintHeader(container, powerKey, endExtraKeyId, button)) {
            activeButton = new WeakReference<>(button);
            syncButtonTint(button, headerHolder);
            updateButtonVisualState(button);
            return true;
        }

        if (mountIntoLinearStripHeader(container, powerKey, button)) {
            activeButton = new WeakReference<>(button);
            syncButtonTint(button, headerHolder);
            updateButtonVisualState(button);
            return true;
        }
        return false;
    }

    private static boolean mountIntoLinearStripHeader(
            ViewGroup container, View powerKey, FrameLayout button) {
        int powerId = powerKey.getId();
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            if (child instanceof LinearLayout strip
                    && strip.getOrientation() == LinearLayout.HORIZONTAL
                    && hasConstraintToTarget(strip.getLayoutParams(), powerId)) {
                int size = resolveTouchSizePx(strip.getContext(), powerKey);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        size, ViewGroup.LayoutParams.MATCH_PARENT);
                lp.gravity = Gravity.CENTER_VERTICAL;
                strip.addView(button, lp);
                return true;
            }
        }
        return false;
    }

    private static boolean mountIntoConstraintHeader(
            ViewGroup container, View powerKey, int endExtraKeyId, FrameLayout button) {
        int powerId = powerKey.getId();
        View endExtraKey = endExtraKeyId != 0 ? container.findViewById(endExtraKeyId) : null;
        int targetEndAnchorId = endExtraKey != null ? endExtraKeyId : powerId;

        View centerStrip = findCenterStripView(container, powerId, endExtraKeyId);
        if (centerStrip == null || centerStrip instanceof LinearLayout) {
            return false;
        }

        ViewGroup.LayoutParams centerLp = centerStrip.getLayoutParams();
        Field endToStartField = findIntFieldMatching(centerLp, targetEndAnchorId);
        if (endToStartField == null && endExtraKey != null) {
            targetEndAnchorId = powerId;
            endToStartField = findIntFieldMatching(centerLp, powerId);
        }
        if (endToStartField == null) {
            return false;
        }

        View template = endExtraKey != null ? endExtraKey : powerKey;
        ViewGroup.LayoutParams buttonLp = cloneLayoutParams(template.getLayoutParams());
        if (buttonLp == null) {
            return false;
        }

        buttonLp.width = resolveTouchSizePx(container.getContext(), powerKey);
        buttonLp.height = ViewGroup.LayoutParams.MATCH_PARENT;

        // Ensure button's endToStart points to endExtraKey (or powerKey), while keeping vertical
        // topToTop=0 / bottomToBottom=0 copied from template and clearing horizontal start/endToEnd.
        if (endExtraKey != null) {
            Field btnEndToStart = findIntFieldMatching(buttonLp, powerId);
            if (btnEndToStart != null) {
                try {
                    btnEndToStart.setInt(buttonLp, targetEndAnchorId);
                } catch (Throwable ignored) {
                    return false;
                }
            }
        } else {
            // Template was powerKey (which has endToEnd=0, no endToStart). Set endToStart = powerId
            // and clear endToEnd=0 -> -1 so button sits immediately left of powerKey.
            try {
                Field centerEndToStart = centerLp.getClass().getField(endToStartField.getName());
                centerEndToStart.setAccessible(true);
                centerEndToStart.setInt(buttonLp, powerId);
                clearMatchingConstraintField(buttonLp, 0, endToStartField.getName());
            } catch (Throwable err) {
                Log.w(TAG, "Unable to configure constraint LP from powerKey", err);
                return false;
            }
        }

        try {
            endToStartField.setInt(centerLp, button.getId());
        } catch (Throwable err) {
            Log.w(TAG, "Failed updating center strip constraint", err);
            return false;
        }

        container.addView(button, buttonLp);
        centerStrip.setLayoutParams(centerLp);
        container.requestLayout();
        return true;
    }

    private static View findCenterStripView(ViewGroup container, int powerId, int endExtraKeyId) {
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            int id = child.getId();
            if (id == powerId || (endExtraKeyId != 0 && id == endExtraKeyId)) {
                continue;
            }
            ViewGroup.LayoutParams lp = child.getLayoutParams();
            if (lp == null) {
                continue;
            }
            if ((endExtraKeyId != 0 && hasConstraintToTarget(lp, endExtraKeyId))
                    || hasConstraintToTarget(lp, powerId)) {
                return child;
            }
        }
        return null;
    }

    private static boolean hasConstraintToTarget(ViewGroup.LayoutParams lp, int targetId) {
        return targetId > 0 && findIntFieldMatching(lp, targetId) != null;
    }

    private static Field findIntFieldMatching(ViewGroup.LayoutParams lp, int value) {
        if (lp == null) {
            return null;
        }
        for (Field f : lp.getClass().getFields()) {
            if (f.getType() != int.class) {
                continue;
            }
            try {
                if (f.getInt(lp) == value) {
                    return f;
                }
            } catch (Throwable ignored) {
                // Skip unreadable field.
            }
        }
        return null;
    }

    private static void clearMatchingConstraintField(
            ViewGroup.LayoutParams lp, int currentVal, String keepName) {
        // When cloning powerKey (endToEnd=0, topToTop=0, bottomToBottom=0), only clear the last
        // non-vertical 0 constraint if needed; powerKey uses endToEnd=0 which in ConstraintLayout
        // LayoutParams follows start/end block (fields s..v after top/bottom fields i..l).
        // Checking by field ordering avoids clearing topToTop/bottomToBottom.
        Field[] fields = lp.getClass().getFields();
        int zeroMatchesSeen = 0;
        for (Field f : fields) {
            if (f.getType() != int.class || f.getName().equals(keepName)) {
                continue;
            }
            try {
                if (f.getInt(lp) == currentVal) {
                    zeroMatchesSeen++;
                    // topToTop (1st) and bottomToBottom (2nd) precede endToEnd (3rd) in
                    // ConstraintLayout.LayoutParams source declaration order.
                    if (zeroMatchesSeen >= 3) {
                        f.setInt(lp, -1);
                    }
                }
            } catch (Throwable ignored) {
                // Skip.
            }
        }
    }

    private static ViewGroup.LayoutParams cloneLayoutParams(ViewGroup.LayoutParams source) {
        if (source == null) {
            return null;
        }
        try {
            Constructor<?> copyCtor = source.getClass().getConstructor(ViewGroup.LayoutParams.class);
            copyCtor.setAccessible(true);
            return (ViewGroup.LayoutParams) copyCtor.newInstance(source);
        } catch (Throwable err) {
            Log.w(TAG, "Failed cloning LayoutParams", err);
            return null;
        }
    }

    private static int resolveTouchSizePx(Context context, View powerKey) {
        int measured = powerKey.getWidth();
        if (measured > dp(context, 28) && measured < dp(context, 64)) {
            return measured;
        }
        if (powerKey.getLayoutParams() != null && powerKey.getLayoutParams().width > dp(context, 28)) {
            return powerKey.getLayoutParams().width;
        }
        return dp(context, 42);
    }

    private static FrameLayout buildButton(Context context) {
        FrameLayout btn = new FrameLayout(context);
        if (generatedButtonId == 0) {
            generatedButtonId = View.generateViewId();
        }
        btn.setId(generatedButtonId);
        btn.setTag(BUTTON_TAG);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setContentDescription("AI Rewrite");

        int rippleColor = isNightMode(context)
                ? Color.argb(48, 255, 255, 255)
                : Color.argb(36, 0, 0, 0);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.WHITE);
        btn.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), null, mask));

        SparklesIconView icon = new SparklesIconView(context);
        int iconSize = dp(context, 22);
        btn.addView(icon, new FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER));

        btn.setOnClickListener(v -> onRewriteClicked(btn));
        btn.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            showPromptCustomizerDialog(btn);
            return true;
        });
        return btn;
    }

    private static void onRewriteClicked(FrameLayout btn) {
        btn.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        if (AiRewriteSessionManager.isRequestActive()) {
            NativeRewriteBridge.cancelInFlight();
            setLoadingState(btn, false);
            return;
        }

        AiRewriteSessionManager.CaptureResult capture = AiRewriteSessionManager.captureFullText();
        if (capture.snapshot == null) {
            showToast(btn.getContext(), capture.errorMessage);
            return;
        }

        Context ctx = btn.getContext();
        PromptConfigStore.ActivePrompt prompt = PromptConfigStore.resolveActivePrompt(ctx);
        setLoadingState(btn, true);

        NativeRewriteBridge.executeRewrite(
                ctx,
                capture.snapshot,
                prompt.instruction,
                new NativeRewriteBridge.RewriteCallback() {
                    @Override
                    public void onSuccess(String rewrittenText) {
                        setLoadingState(btn, false);
                        boolean applied = AiRewriteSessionManager.applyRewriteResult(
                                capture.snapshot, rewrittenText);
                        if (!applied) {
                            showToast(ctx, "Text changed before rewrite completed");
                            return;
                        }
                        String autoSendMode = PromptConfigStore.readAutoSendMode(ctx);
                        if (!PromptConfigStore.AUTO_SEND_OFF.equals(autoSendMode)) {
                            // Give the target app's TextWatcher one frame to process commitText
                            // before triggering IME_ACTION_SEND or KEYCODE_ENTER.
                            MAIN_HANDLER.postDelayed(() -> AiRewriteSessionManager.dispatchAutoSend(
                                    capture.snapshot, autoSendMode), 50L);
                        }
                    }

                    @Override
                    public void onError(String message) {
                        setLoadingState(btn, false);
                        showToast(ctx, message);
                    }

                    @Override
                    public void onCancelled() {
                        setLoadingState(btn, false);
                    }
                });
    }

    private static void showPromptCustomizerDialog(View anchorView) {
        Context ctx = anchorView.getContext();
        IBinder token = anchorView.getWindowToken();
        if (token == null) {
            return;
        }
        PromptConfigStore.ActivePrompt current = PromptConfigStore.resolveActivePrompt(ctx);
        List<PromptConfigStore.RamblerPrompt> ramblerPrompts =
                PromptConfigStore.readRamblerSavedPrompts(ctx);

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(ctx, 16);
        root.setPadding(pad, dp(ctx, 10), pad, dp(ctx, 4));

        TextView currentSummary = new TextView(ctx);
        currentSummary.setText("Active: " + current.label + "\n" + current.instruction);
        currentSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        currentSummary.setPadding(0, 0, 0, dp(ctx, 10));
        root.addView(currentSummary);

        final EditText customInput = new EditText(ctx);
        customInput.setHint("Enter custom rewrite prompt...");
        customInput.setText(PromptConfigStore.readCustomPromptDraft(ctx));
        customInput.setInputType(
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        customInput.setMinLines(2);
        customInput.setMaxLines(5);
        root.addView(customInput);

        AlertDialog.Builder builder = new AlertDialog.Builder(ctx)
                .setTitle("AI Rewrite Prompt");

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout listLayout = new LinearLayout(ctx);
        listLayout.setOrientation(LinearLayout.VERTICAL);
        listLayout.addView(root);

        final AlertDialog[] dialogHolder = new AlertDialog[1];

        addOptionButton(listLayout, ctx, "Auto: British English (Rambler / Default)", () -> {
            PromptConfigStore.setAutoBritishMode(ctx);
            showToast(ctx, "Using Auto British English prompt");
            if (dialogHolder[0] != null) dialogHolder[0].dismiss();
        });

        for (PromptConfigStore.RamblerPrompt rp : ramblerPrompts) {
            String title = rp.label.isEmpty() ? rp.instruction : rp.label;
            addOptionButton(listLayout, ctx, "★ " + title, () -> {
                PromptConfigStore.setRamblerPromptMode(ctx, rp.id);
                showToast(ctx, "Selected: " + title);
                if (dialogHolder[0] != null) dialogHolder[0].dismiss();
            });
        }

        String currentAutoSend = PromptConfigStore.readAutoSendMode(ctx);
        TextView sendHeader = new TextView(ctx);
        sendHeader.setText("After Rewrite (Auto-Send / Enter)");
        sendHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sendHeader.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        sendHeader.setPadding(pad, dp(ctx, 12), pad, dp(ctx, 4));
        listLayout.addView(sendHeader);

        addAutoSendOption(listLayout, ctx, dialogHolder, currentAutoSend,
                PromptConfigStore.AUTO_SEND_OFF, "Off (replace text only)");
        addAutoSendOption(listLayout, ctx, dialogHolder, currentAutoSend,
                PromptConfigStore.AUTO_SEND_SMART, "Smart Send (IME Send, else Enter)");
        addAutoSendOption(listLayout, ctx, dialogHolder, currentAutoSend,
                PromptConfigStore.AUTO_SEND_IME_ACTION, "Send Action only (IME_ACTION_SEND)");
        addAutoSendOption(listLayout, ctx, dialogHolder, currentAutoSend,
                PromptConfigStore.AUTO_SEND_ENTER, "Always hit Enter key");

        scroll.addView(listLayout);
        builder.setView(scroll);
        builder.setPositiveButton("Use Custom Text", (d, which) -> {
            String text = customInput.getText() == null ? "" : customInput.getText().toString().trim();
            if (text.isEmpty()) {
                showToast(ctx, "Prompt cannot be empty");
                return;
            }
            PromptConfigStore.setCustomPromptMode(ctx, text);
            showToast(ctx, "Saved custom AI Rewrite prompt");
        });
        builder.setNegativeButton("Cancel", null);

        AlertDialog dialog = builder.create();
        dialogHolder[0] = dialog;
        Window win = dialog.getWindow();
        if (win != null) {
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.token = token;
            lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG;
            win.setAttributes(lp);
        }
        dialog.show();
    }

    private static void addAutoSendOption(
            LinearLayout parent,
            Context ctx,
            AlertDialog[] dialogHolder,
            String currentMode,
            String optionMode,
            String label) {
        String prefix = optionMode.equals(currentMode) ? "✓ " : "   ";
        addOptionButton(parent, ctx, prefix + label, () -> {
            PromptConfigStore.writeAutoSendMode(ctx, optionMode);
            showToast(ctx, "After rewrite: " + label);
            if (dialogHolder[0] != null) dialogHolder[0].dismiss();
        });
    }

    private static void addOptionButton(
            LinearLayout parent, Context ctx, String label, Runnable onClick) {
        TextView item = new TextView(ctx);
        item.setText(label);
        item.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        item.setPadding(dp(ctx, 16), dp(ctx, 10), dp(ctx, 16), dp(ctx, 10));
        item.setClickable(true);
        item.setFocusable(true);
        TypedValue out = new TypedValue();
        if (ctx.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, out, true)) {
            item.setBackgroundResource(out.resourceId);
        }
        item.setOnClickListener(v -> onClick.run());
        parent.addView(item, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private static void setLoadingState(FrameLayout btn, boolean loading) {
        if (btn == null || btn.getChildCount() == 0) {
            return;
        }
        View child = btn.getChildAt(0);
        if (child instanceof SparklesIconView icon) {
            icon.setLoading(loading);
        }
        btn.setContentDescription(loading ? "Cancel AI Rewrite" : "AI Rewrite");
    }

    private static void updateButtonVisualState(FrameLayout btn) {
        InputMethodService service = activeService.get();
        boolean available = service != null
                && AiRewriteSessionManager.isRewriteAvailableForEditor(
                        service.getCurrentInputEditorInfo());
        btn.setAlpha(available ? 1.0f : 0.38f);
    }

    private static void syncButtonTint(FrameLayout btn, ViewGroup headerHolder) {
        if (btn == null || btn.getChildCount() == 0) {
            return;
        }
        if (!(btn.getChildAt(0) instanceof SparklesIconView icon)) {
            return;
        }
        Integer tint = findHeaderIconColor(headerHolder);
        if (tint == null) {
            tint = isNightMode(btn.getContext())
                    ? Color.parseColor("#E3E3E3")
                    : Color.parseColor("#444746");
        }
        icon.setColor(tint);
    }

    private static Integer findHeaderIconColor(View view) {
        if (view instanceof ImageView iv && iv.getVisibility() == View.VISIBLE) {
            ColorStateList list = iv.getImageTintList();
            if (list != null) {
                return list.getDefaultColor();
            }
            ColorFilter cf = iv.getColorFilter();
            if (cf instanceof PorterDuffColorFilter) {
                try {
                    Field colorField = cf.getClass().getDeclaredField("mColor");
                    colorField.setAccessible(true);
                    return colorField.getInt(cf);
                } catch (Throwable ignored) {
                    // Continue scanning.
                }
            }
            Drawable d = iv.getDrawable();
            if (d != null && d.getColorFilter() != null) {
                // Keep scanning for ColorStateList first.
            }
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                Integer found = findHeaderIconColor(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static ViewGroup findHeaderHolder(View root, Context context) {
        int id = resolveResourceId(context, "keyboard_header_view_holder", cachedHeaderHolderId);
        if (id != 0) {
            cachedHeaderHolderId = id;
            View v = root.findViewById(id);
            if (v instanceof ViewGroup vg) {
                return vg;
            }
        }
        return null;
    }

    private static int resolveResourceId(Context context, String entryName, int cached) {
        if (cached != 0) {
            return cached;
        }
        if (context == null) {
            return 0;
        }
        int id = context.getResources().getIdentifier(entryName, "id", context.getPackageName());
        if (id == 0) {
            id = context.getResources().getIdentifier(
                    entryName, "id", "com.google.android.inputmethod.latin");
        }
        return id;
    }

    private static boolean isNightMode(Context context) {
        int mask = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return mask == Configuration.UI_MODE_NIGHT_YES;
    }

    private static void showToast(Context context, String message) {
        if (context == null || message == null || message.trim().isEmpty()) {
            return;
        }
        Context app = context.getApplicationContext() != null
                ? context.getApplicationContext()
                : context;
        MAIN_HANDLER.post(() -> Toast.makeText(app, message, Toast.LENGTH_SHORT).show());
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /** Crisp 24dp monochrome ✨ sparkles icon matching Gboard's header icon style. */
    private static final class SparklesIconView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private ValueAnimator pulseAnimator;
        private boolean loading;

        SparklesIconView(Context context) {
            super(context);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
        }

        void setColor(int color) {
            if (paint.getColor() != color) {
                paint.setColor(color);
                invalidate();
            }
        }

        void setLoading(boolean loading) {
            if (this.loading == loading) {
                return;
            }
            this.loading = loading;
            if (loading) {
                if (pulseAnimator == null) {
                    pulseAnimator = ValueAnimator.ofFloat(1.0f, 0.25f, 1.0f);
                    pulseAnimator.setDuration(900L);
                    pulseAnimator.setRepeatCount(ValueAnimator.INFINITE);
                    pulseAnimator.setInterpolator(new LinearInterpolator());
                    pulseAnimator.addUpdateListener(anim -> {
                        setAlpha((Float) anim.getAnimatedValue());
                        setRotation(anim.getAnimatedFraction() * 180f);
                    });
                }
                pulseAnimator.start();
            } else {
                if (pulseAnimator != null) {
                    pulseAnimator.cancel();
                }
                setAlpha(1.0f);
                setRotation(0f);
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            if (pulseAnimator != null) {
                pulseAnimator.cancel();
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float s = Math.min(w, h) / 24.0f;
            drawStar(canvas, 10.2f * s, 12.6f * s, 6.8f * s, 2.0f * s);
            drawStar(canvas, 18.2f * s, 6.2f * s, 3.4f * s, 1.0f * s);
            drawStar(canvas, 17.8f * s, 17.8f * s, 2.4f * s, 0.75f * s);
        }

        private void drawStar(Canvas canvas, float cx, float cy, float outerR, float innerR) {
            path.reset();
            path.moveTo(cx, cy - outerR);
            path.lineTo(cx + innerR, cy - innerR);
            path.lineTo(cx + outerR, cy);
            path.lineTo(cx + innerR, cy + innerR);
            path.lineTo(cx, cy + outerR);
            path.lineTo(cx - innerR, cy + innerR);
            path.lineTo(cx - outerR, cy);
            path.lineTo(cx - innerR, cy - innerR);
            path.close();
            canvas.drawPath(path, paint);
        }
    }
}
