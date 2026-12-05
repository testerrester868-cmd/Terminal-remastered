package com.terminal.terminal;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Terminal main screen: a scrolling console plus a prompt line. Commands are
 * handled by Builtins when possible and by the system shell otherwise; the
 * whole session stays inside the app sandbox (no root).
 */
public class MainActivity extends Activity {

    private static final int COLOR_BG = Color.parseColor("#0b0e14");
    private static final int COLOR_TEXT = Color.parseColor("#4ade80");
    private static final int COLOR_PROMPT = Color.parseColor("#7dd3fc");

    private ScrollView scroll;
    private TextView console;
    private TextView promptView;
    private EditText input;

    private Builtins.Session session;
    private final List<String> historyNav = new ArrayList<>();
    private int historyNavIndex = -1;
    private ExecutorService executor;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        executor = Executors.newSingleThreadExecutor();
        session = new Builtins.Session(this, this, getFilesDir());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);
        root.setPadding(dp(8), dp(8), dp(8), dp(8));

        console = new TextView(this);
        console.setTextColor(COLOR_TEXT);
        console.setTypeface(Typeface.MONOSPACE);
        console.setTextSize(13f);
        console.setTextIsSelectable(true);

        scroll = new ScrollView(this);
        scroll.addView(console);
        scroll.setFillViewport(true);

        LinearLayout promptRow = new LinearLayout(this);
        promptRow.setOrientation(LinearLayout.HORIZONTAL);
        promptRow.setGravity(Gravity.CENTER_VERTICAL);

        promptView = new TextView(this);
        promptView.setTextColor(COLOR_PROMPT);
        promptView.setTypeface(Typeface.MONOSPACE);
        promptView.setTextSize(13f);

        input = new EditText(this);
        input.setTextColor(COLOR_TEXT);
        input.setTypeface(Typeface.MONOSPACE);
        input.setTextSize(13f);
        input.setBackground(null);
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_GO);
        input.setHint("type 'help'");

        promptRow.addView(promptView);
        promptRow.addView(input, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(promptRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        updatePrompt();

        println("Terminal 1.0 - every command runs without root.");
        println("Type 'help' for the built-in command list.");

        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                submit();
                return true;
            }
        });
        input.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (historyNav.isEmpty()) return true;
                    if (historyNavIndex < 0) historyNavIndex = historyNav.size();
                    if (historyNavIndex > 0) {
                        historyNavIndex--;
                        input.setText(historyNav.get(historyNavIndex));
                        input.setSelection(input.getText().length());
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (historyNavIndex < 0) return true;
                    historyNavIndex++;
                    if (historyNavIndex >= historyNav.size()) {
                        historyNavIndex = -1;
                        input.setText("");
                    } else {
                        input.setText(historyNav.get(historyNavIndex));
                        input.setSelection(input.getText().length());
                    }
                    return true;
                }
                return false;
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (executor != null) {
            executor.shutdown();
        }
        super.onDestroy();
    }

    private void submit() {
        Editable e = input.getText();
        final String line = e == null ? "" : e.toString().trim();
        input.setText("");
        println(promptText() + line);
        if (line.isEmpty()) return;

        if (!historyNav.isEmpty() && historyNav.get(historyNav.size() - 1).equals(line)) {
            historyNavIndex = -1;
        } else {
            historyNav.add(line);
            historyNavIndex = -1;
        }
        session.history.add(line);

        final String expanded = expandBang(line);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                runLine(expanded);
            }
        });
    }

    private String expandBang(String line) {
        if (line.equals("!!") && !session.history.isEmpty()) {
            String prev = session.history.size() >= 2
                    ? session.history.get(session.history.size() - 2)
                    : session.history.get(session.history.size() - 1);
            println(prev);
            return prev;
        }
        return line;
    }

    private void runLine(String line) {
        String first = line.trim().split("\\s+")[0];
        String aliasTarget = Builtins.expandAlias(first, session);
        if (aliasTarget != null) {
            line = aliasTarget + line.substring(line.indexOf(first) + first.length());
            first = line.trim().split("\\s+")[0];
        }

        if (first.equals("clear")) {
            clearConsole();
            return;
        }

        List<String> tokens = tokenize(line);
        if (tokens.isEmpty()) return;

        if (needsShell(line, tokens)) {
            Shell.Result r = Shell.run(line, session.cwd);
            append(r.stdout);
            append(r.stderr);
            if (r.exitCode != 0 && r.stderr.isEmpty()) {
                append("(exit code " + r.exitCode + ")\n");
            }
        } else {
            String name = tokens.get(0);
            List<String> args = tokens.subList(1, tokens.size());
            int rc = Builtins.exec(name, args, session);
            if (rc == 127) {
                Shell.Result r = Shell.run(line, session.cwd);
                append(r.stdout);
                append(r.stderr);
            } else {
                append(session.out.toString());
                append(session.err.toString());
            }
        }
        session.out.setLength(0);
        session.err.setLength(0);

        if (session.exitRequested) {
            finish();
            return;
        }

        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                updatePrompt();
            }
        });
    }

    private boolean needsShell(String line, List<String> tokens) {
        if (Builtins.isBuiltin(tokens.get(0))) {
            for (int i = 1; i < tokens.size(); i++) {
                String t = tokens.get(i);
                if (t.indexOf('*') >= 0 || t.indexOf('?') >= 0) return true;
            }
            return false;
        }
        return true;
    }

    static List<String> tokenize(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean have = false;
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else if (c == '\\' && quote == '"' && i + 1 < line.length()) {
                    cur.append(line.charAt(++i));
                } else {
                    cur.append(c);
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
                have = true;
            } else if (c == '\\' && i + 1 < line.length()) {
                cur.append(line.charAt(++i));
                have = true;
            } else if (c == ' ' || c == '\t') {
                if (have || cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    have = false;
                }
            } else {
                cur.append(c);
                have = true;
            }
        }
        if (have || cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private void append(final String text) {
        if (text == null || text.isEmpty()) return;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                console.append(text);
                scroll.post(new Runnable() {
                    @Override
                    public void run() {
                        scroll.fullScroll(View.FOCUS_DOWN);
                    }
                });
            }
        });
    }

    private void println(String text) {
        console.append(text + "\n");
        scroll.post(new Runnable() {
            @Override
            public void run() {
                scroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    private void clearConsole() {
        console.setText("");
    }

    private String promptText() {
        String path = session.cwd.getAbsolutePath();
        String home = session.env.get("HOME");
        if (home != null && path.startsWith(home)) {
            path = "~" + path.substring(home.length());
        }
        return session.env.get("USER") + ":" + path + "$ ";
    }

    private void updatePrompt() {
        promptView.setText(promptText());
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
