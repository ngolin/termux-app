package io.termax.debian;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.ToggleButton;

import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.view.TerminalView;
import com.termux.view.TerminalViewClient;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DebianActivity extends Activity {
    private static final String TAG = "DebianShell";
    private static final ExecutorService INSTALLER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private TerminalView terminal;
    private LinearLayout status;
    private ProgressBar progress;
    private TextView statusText;
    private Button retry;
    private ToggleButton control;
    private Shell shell;

    @Override
    protected void onStart() {
        super.onStart();
        DebianRunitService.resumeIfEnabled(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        AndroidCli.foreground(this, true);
    }

    @Override
    protected void onPause() {
        AndroidCli.foreground(this, false);
        super.onPause();
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        shell = (Shell) getLastNonConfigurationInstance();
        if (shell == null) shell = new Shell(getApplicationContext());
        createContent();
        shell.activity = this;
        render();
        if (shell.session == null && shell.error == null) shell.start();
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        return shell;
    }

    @Override
    protected void onDestroy() {
        if (shell != null && shell.activity == this) {
            shell.activity = null;
            if (!isChangingConfigurations()) shell.close();
        }
        super.onDestroy();
    }

    private void createContent() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(Color.BLACK);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            content.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets safeArea = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safeArea.left, safeArea.top, safeArea.right, safeArea.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        FrameLayout screen = new FrameLayout(this);
        content.addView(screen, new LinearLayout.LayoutParams(-1, 0, 1));

        terminal = new TerminalView(this, null);
        terminal.setTerminalViewClient(shell);
        terminal.setTextSize(sp(shell.textSize));
        terminal.setFocusableInTouchMode(true);
        screen.addView(terminal, new FrameLayout.LayoutParams(-1, -1));

        status = new LinearLayout(this);
        status.setOrientation(LinearLayout.VERTICAL);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(24), dp(16), dp(24), dp(16));
        progress = new ProgressBar(this);
        status.addView(progress, new LinearLayout.LayoutParams(dp(28), dp(28)));
        statusText = new TextView(this);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, dp(12), 0, dp(8));
        status.addView(statusText);
        retry = new Button(this);
        retry.setOnClickListener(v -> shell.start());
        status.addView(retry);
        screen.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        HorizontalScrollView scrollingKeys = new HorizontalScrollView(this);
        scrollingKeys.setHorizontalScrollBarEnabled(false);
        scrollingKeys.setFillViewport(true);
        LinearLayout keys = new LinearLayout(this);
        keys.setBackgroundColor(Color.rgb(24, 24, 24));
        keys.setGravity(Gravity.CENTER_VERTICAL);
        scrollingKeys.addView(keys);
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setBackgroundColor(Color.rgb(24, 24, 24));
        toolbar.addView(scrollingKeys, new LinearLayout.LayoutParams(0, -1, 1));
        Button services = new Button(this, null, android.R.attr.borderlessButtonStyle);
        styleKey(services);
        services.setText(R.string.services_title);
        services.setOnClickListener(view -> startActivity(new Intent(this, DebianServicesActivity.class)));
        toolbar.addView(services, new LinearLayout.LayoutParams(dp(72), -1));
        content.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(48)));
        key(keys, "Esc", "Escape", () -> terminal.inputCodePoint(0, 27, false, false));
        control = new ToggleButton(this, null, android.R.attr.borderlessButtonStyle);
        control.setTextOn("Ctrl");
        control.setTextOff("Ctrl");
        control.setText("Ctrl");
        styleKey(control);
        control.setOnCheckedChangeListener((view, checked) -> {
            if (checked) terminal.commitInputMethodText();
            shell.control = checked;
            view.setTextColor(checked ? 0xffff7198 : Color.WHITE);
            terminal.requestFocus();
        });
        keys.addView(control, new LinearLayout.LayoutParams(dp(54), -1, 1));
        key(keys, "Tab", "Tab", () -> terminal.handleKeyCode(KeyEvent.KEYCODE_TAB, 0));
        key(keys, "←", getString(R.string.arrow_left), () -> terminal.handleKeyCode(KeyEvent.KEYCODE_DPAD_LEFT, 0));
        key(keys, "↑", getString(R.string.arrow_up), () -> terminal.handleKeyCode(KeyEvent.KEYCODE_DPAD_UP, 0));
        key(keys, "↓", getString(R.string.arrow_down), () -> terminal.handleKeyCode(KeyEvent.KEYCODE_DPAD_DOWN, 0));
        key(keys, "→", getString(R.string.arrow_right), () -> terminal.handleKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT, 0));
        key(keys, getString(R.string.paste), getString(R.string.paste), () -> paste(shell.session));
        setContentView(content);
    }

    private void key(LinearLayout keys, String label, String description, Runnable action) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        styleKey(button);
        button.setText(label);
        button.setContentDescription(description);
        button.setOnClickListener(v -> {
            if (shell.session == null || shell.session.getEmulator() == null) return;
            terminal.requestFocus();
            terminal.commitInputMethodText();
            action.run();
        });
        keys.addView(button, new LinearLayout.LayoutParams(dp(40), -1, 1));
    }

    private void styleKey(Button button) {
        button.setAllCaps(false);
        button.setTextColor(Color.WHITE);
        button.setTextSize(13);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(3), 0, dp(3), 0);
    }

    private void render() {
        TerminalSession session = shell.session;
        if (session != null && terminal.getCurrentSession() != session) {
            terminal.attachSession(session);
            terminal.requestFocus();
        }
        boolean ended = session != null && session.getEmulator() != null && !session.isRunning();
        boolean waiting = session == null && shell.error == null;
        status.setVisibility(waiting || shell.error != null || ended ? View.VISIBLE : View.GONE);
        progress.setVisibility(waiting ? View.VISIBLE : View.GONE);
        retry.setVisibility(shell.error != null || ended ? View.VISIBLE : View.GONE);
        if (shell.error != null) {
            statusText.setText(getString(R.string.startup_error) + "\n" + shell.error);
            retry.setText(R.string.retry);
        } else if (ended) {
            statusText.setText(getString(R.string.session_ended, session.getExitStatus()));
            retry.setText(R.string.restart_shell);
        } else {
            statusText.setText(R.string.preparing_debian);
        }
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int sp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().scaledDensity);
    }

    private void showKeyboard() {
        terminal.requestFocus();
        getSystemService(InputMethodManager.class).showSoftInput(terminal, InputMethodManager.SHOW_IMPLICIT);
    }

    private void paste(TerminalSession session) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        ClipData clip = clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0 || session == null || session.getEmulator() == null) return;
        CharSequence text = clip.getItemAt(0).getText();
        if (text != null) session.getEmulator().paste(text.toString());
    }

    private static final class Shell implements TerminalSessionClient, TerminalViewClient {
        private final Context context;
        private DebianActivity activity;
        private TerminalSession session;
        private String error;
        private boolean preparing;
        private boolean closed;
        private boolean control;
        private int textSize = 14;

        Shell(Context context) {
            this.context = context;
        }

        void start() {
            if (preparing) return;
            preparing = true;
            session = null;
            error = null;
            refresh();
            INSTALLER.execute(() -> {
                try {
                    DebianRootfs rootfs = DebianRootfs.prepare(context);
                    MAIN.post(() -> {
                        if (closed) return;
                        preparing = false;
                        session = rootfs.openShell(this);
                        refresh();
                    });
                } catch (Exception failure) {
                    Log.e(TAG, "Preparing Debian", failure);
                    MAIN.post(() -> {
                        preparing = false;
                        error = failure.getMessage() == null ? failure.toString() : failure.getMessage();
                        refresh();
                    });
                }
            });
        }

        void close() {
            closed = true;
            if (session != null && session.getEmulator() != null) session.finishIfRunning();
        }

        private void refresh() {
            if (activity != null) activity.render();
        }

        @Override
        public void onTextChanged(TerminalSession changedSession) {
            if (activity != null && session == changedSession) activity.terminal.onScreenUpdated();
        }

        @Override
        public void onSessionFinished(TerminalSession finishedSession) {
            if (session == finishedSession) refresh();
        }

        @Override
        public void onCopyTextToClipboard(TerminalSession source, String text) {
            context.getSystemService(ClipboardManager.class).setPrimaryClip(
                ClipData.newPlainText(context.getString(R.string.terminal_clip), text));
        }

        @Override
        public void onPasteTextFromClipboard(TerminalSession source) {
            if (activity != null) activity.paste(source);
        }

        @Override
        public void onBell(TerminalSession source) {
            context.getSystemService(AudioManager.class).playSoundEffect(AudioManager.FX_KEYPRESS_INVALID);
        }

        @Override
        public void onColorsChanged(TerminalSession source) {
            if (activity != null) activity.terminal.invalidate();
        }

        @Override
        public float onScale(float scale) {
            if (activity != null && (scale > 1.1f || scale < 0.9f)) {
                textSize = Math.max(8, Math.min(36, textSize + (scale > 1 ? 1 : -1)));
                activity.terminal.setTextSize(activity.sp(textSize));
                return 1f;
            }
            return scale;
        }

        @Override
        public void onSingleTapUp(MotionEvent event) {
            if (activity != null) activity.showKeyboard();
        }

        @Override
        public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession source) {
            if (control && activity != null) activity.control.setChecked(false);
            return false;
        }

        @Override public boolean readControlKey() { return control; }
        @Override public boolean readAltKey() { return false; }
        @Override public boolean readShiftKey() { return false; }
        @Override public boolean readFnKey() { return false; }
        @Override public boolean shouldBackButtonBeMappedToEscape() { return false; }
        @Override public boolean shouldEnforceCharBasedInput() { return false; }
        @Override public Integer getTerminalInputType() {
            // A password input type can force the system's secure keyboard.
            return InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        }
        @Override public boolean shouldDeferComposingText() { return true; }
        @Override public boolean shouldUseCtrlSpaceWorkaround() { return false; }
        @Override public boolean isTerminalViewSelected() { return true; }
        @Override public boolean onKeyDown(int keyCode, KeyEvent event, TerminalSession source) { return false; }
        @Override public boolean onKeyUp(int keyCode, KeyEvent event) { return false; }
        @Override public boolean onLongPress(MotionEvent event) { return false; }
        @Override public Integer getTerminalCursorStyle() { return null; }
        @Override public void onTitleChanged(TerminalSession source) {}
        @Override public void onTerminalCursorStateChange(boolean state) {}
        @Override public void setTerminalShellPid(TerminalSession source, int pid) {}
        @Override public void copyModeChanged(boolean copyMode) {}
        @Override public void onEmulatorSet() {}

        @Override public void logError(String tag, String message) { Log.e(tag, message); }
        @Override public void logWarn(String tag, String message) { Log.w(tag, message); }
        @Override public void logInfo(String tag, String message) { Log.i(tag, message); }
        @Override public void logDebug(String tag, String message) { Log.d(tag, message); }
        @Override public void logVerbose(String tag, String message) { Log.v(tag, message); }
        @Override public void logStackTraceWithMessage(String tag, String message, Exception error) { Log.e(tag, message, error); }
        @Override public void logStackTrace(String tag, Exception error) { Log.e(tag, "Terminal", error); }
        @Override public boolean hasLogLevelDebug() { return Log.isLoggable(TAG, Log.DEBUG); }
        @Override public boolean hasLogLevelVerbose() { return Log.isLoggable(TAG, Log.VERBOSE); }
    }
}
