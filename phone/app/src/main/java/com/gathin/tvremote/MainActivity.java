package com.gathin.tvremote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MainActivity extends Activity {
    private static final String SERVICE = "_androidtvremote2._tcp";
    private static final int PICK_SOUNDS = 1;
    private static final String[] TABS = {"Remote", "Apps", "Visualizer", "Fun", "TV"};
    private static final long POLL_MS = 4000;
    private static final long REPEAT_DELAY_MS = 380;
    private static final long REPEAT_MS = 110;

    private Ui ui;
    private AtvRemote atv;
    private Launcher tv;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable poll = this::poll;

    private final ScrollView[] tabs = new ScrollView[TABS.length];
    private final TextView[] nav = new TextView[TABS.length];
    private TextView title;
    private TextView status;
    private LinearLayout pairCard;
    private TextView pairMsg;
    private LinearLayout apps;
    private LinearLayout vis;
    private LinearLayout fun;
    private LinearLayout tvTab;
    private LinearLayout found;

    private JSONObject schema;
    private JSONObject state;
    private boolean appsLoaded;
    private boolean updating;
    private final List<Spinner> spinners = new ArrayList<>();
    private String soundsKey;

    private NsdManager nsd;
    private NsdManager.DiscoveryListener discovery;
    private final ArrayDeque<NsdServiceInfo> toResolve = new ArrayDeque<>();
    private boolean resolving;
    private final Map<String, String> tvs = new LinkedHashMap<>();

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = new Ui(this);
        atv = AtvRemote.get(this);
        tv = new Launcher(this);
        tv.setHost(atv.host());
        nsd = getSystemService(NsdManager.class);
        setContentView(build());
        atv.setListener(this::renderKeys);
        renderKeys();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 0);
        }
        showTab(atv.host() == null ? 4 : 0);
    }

    @Override
    protected void onStart() {
        super.onStart();
        KeysReceiver.hide(this);
        startDiscovery();
        loadLauncher();
        main.postDelayed(poll, POLL_MS);
    }

    @Override
    protected void onStop() {
        main.removeCallbacks(poll);
        stopDiscovery();
        if (atv.paired()) KeysReceiver.show(this);
        super.onStop();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (atv.paired() && (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) atv.tap(code);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private View build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.setFitsSystemWindows(true);

        LinearLayout header = ui.row(8);
        header.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12));
        title = ui.text(getString(R.string.app_name), 18, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        status = ui.text("", 12, Ui.MUTED);
        status.setBackground(ui.shape(Ui.CARD, 0, 99));
        status.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        header.addView(status);
        root.addView(header);

        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        View[] bodies = {remoteTab(), apps = ui.column(10), vis = ui.column(8), fun = ui.column(10), tvTab = ui.column(10)};
        for (int i = 0; i < TABS.length; i++) {
            ScrollView s = new ScrollView(this);
            s.setFillViewport(true);
            bodies[i].setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(24));
            s.addView(bodies[i]);
            tabs[i] = s;
            content.addView(s);
        }
        buildTvTab();

        LinearLayout bar = new LinearLayout(this);
        bar.setBackgroundColor(0xFF0F131A);
        for (int i = 0; i < TABS.length; i++) {
            int tab = i;
            TextView b = ui.text(TABS[i], 13, Ui.MUTED);
            b.setGravity(Gravity.CENTER);
            b.setMinHeight(ui.dp(58));
            b.setOnClickListener(v -> showTab(tab));
            nav[i] = b;
            bar.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        root.addView(bar);
        return root;
    }

    private void showTab(int index) {
        for (int i = 0; i < TABS.length; i++) {
            tabs[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
            nav[i].setTextColor(i == index ? Ui.ACCENT : Ui.MUTED);
            nav[i].setTypeface(i == index ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        if (index == 1) loadApps();
    }

    private View remoteTab() {
        LinearLayout c = ui.column(10);

        pairCard = ui.card();
        TextView pairTitle = ui.text("Pair with the TV", 16, Ui.TEXT);
        pairTitle.setTypeface(Typeface.DEFAULT_BOLD);
        pairCard.addView(pairTitle);
        pairCard.addView(ui.text("Once per TV: the TV shows a code, you type it here.", 14, Ui.MUTED));
        pairCard.addView(ui.primary("Show the code on the TV", v -> atv.startPairing()));
        EditText code = ui.input("A1B2C3", true);
        TextView ok = ui.button("Pair", v -> atv.finishPairing(code.getText().toString()));
        LinearLayout codeRow = ui.row(8);
        codeRow.addView(code, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        codeRow.addView(ok);
        pairCard.addView(codeRow);
        pairMsg = ui.text("", 14, Ui.MUTED);
        pairCard.addView(pairMsg);
        c.addView(pairCard);

        TouchPad pad = new TouchPad(this, atv::tap);
        c.addView(pad, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(220)));

        c.addView(ui.even(space(), key("▲", KeyEvent.KEYCODE_DPAD_UP, true), space()));
        TextView center = key("OK", KeyEvent.KEYCODE_DPAD_CENTER, false);
        center.setTypeface(Typeface.DEFAULT_BOLD);
        c.addView(ui.even(key("◀", KeyEvent.KEYCODE_DPAD_LEFT, true), center, key("▶", KeyEvent.KEYCODE_DPAD_RIGHT, true)));
        c.addView(ui.even(space(), key("▼", KeyEvent.KEYCODE_DPAD_DOWN, true), space()));

        TextView power = key("Power", KeyEvent.KEYCODE_POWER, false);
        power.setTextColor(Ui.DANGER);
        c.addView(ui.even(key("Back", KeyEvent.KEYCODE_BACK, false), key("Home", KeyEvent.KEYCODE_HOME, false),
                key("Menu", KeyEvent.KEYCODE_MENU, false), power));
        c.addView(ui.even(key("⏮", KeyEvent.KEYCODE_MEDIA_PREVIOUS, false), key("⏯", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, false),
                key("⏭", KeyEvent.KEYCODE_MEDIA_NEXT, false), key("Input", KeyEvent.KEYCODE_TV_INPUT, false)));
        c.addView(ui.even(key("Vol −", KeyEvent.KEYCODE_VOLUME_DOWN, true), key("Mute", KeyEvent.KEYCODE_VOLUME_MUTE, false),
                key("Vol +", KeyEvent.KEYCODE_VOLUME_UP, true)));

        EditText text = ui.input("Type on the TV", false);
        text.setImeOptions(EditorInfo.IME_ACTION_SEND);
        text.setOnEditorActionListener((v, action, e) -> {
            String s = text.getText().toString();
            if (s.isEmpty()) atv.tap(KeyEvent.KEYCODE_ENTER);
            else atv.type(s);
            text.setText("");
            return true;
        });
        LinearLayout typeRow = ui.row(8);
        typeRow.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        typeRow.addView(key("⌫", KeyEvent.KEYCODE_DEL, true));
        c.addView(typeRow);
        c.addView(ui.text("The phone's volume buttons work while this app is open.", 13, Ui.MUTED));
        return c;
    }

    private View space() {
        return new View(this);
    }

    private TextView key(String label, int code, boolean repeats) {
        TextView b = ui.button(label, null);
        b.setTextSize(17);
        b.setMinHeight(ui.dp(56));
        Runnable[] repeat = new Runnable[1];
        repeat[0] = () -> {
            atv.tap(code);
            main.postDelayed(repeat[0], REPEAT_MS);
        };
        b.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true);
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    atv.tap(code);
                    if (repeats) main.postDelayed(repeat[0], REPEAT_DELAY_MS);
                    return true;
                case MotionEvent.ACTION_UP:
                    v.performClick();
                    // fall through
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    main.removeCallbacks(repeat[0]);
                    return true;
                default:
                    return true;
            }
        });
        return b;
    }

    private void renderKeys() {
        String s = atv.state();
        String label;
        switch (s) {
            case "connected": label = "keys ready"; break;
            case "disconnected": label = "reconnecting"; break;
            case "code": label = "type the TV's code"; break;
            default: label = atv.host() == null ? "no TV" : "not paired"; break;
        }
        if (Boolean.FALSE.equals(atv.on())) label += " · TV off";
        status.setText(label);
        status.setTextColor("connected".equals(s) ? Ui.ACCENT2 : "unpaired".equals(s) ? Ui.DANGER : Ui.MUTED);
        pairCard.setVisibility(atv.host() != null && !atv.paired() ? View.VISIBLE : View.GONE);
        String error = atv.error();
        pairMsg.setText(error != null ? error : "code".equals(s) ? "Type the code the TV shows." : "");
    }

    private void choose(String host) {
        atv.setHost(host);
        tv.setHost(host);
        schema = null;
        state = null;
        appsLoaded = false;
        soundsKey = null;
        buildTvTab();
        loadLauncher();
        showTab(0);
    }

    private void startDiscovery() {
        if (discovery != null) return;
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String type, int code) { discovery = null; }
            @Override public void onStopDiscoveryFailed(String type, int code) {}
            @Override public void onDiscoveryStarted(String type) {}
            @Override public void onDiscoveryStopped(String type) {}
            @Override public void onServiceLost(NsdServiceInfo info) {}
            @Override public void onServiceFound(NsdServiceInfo info) {
                main.post(() -> {
                    toResolve.add(info);
                    resolveNext();
                });
            }
        };
        nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, discovery);
    }

    private void stopDiscovery() {
        if (discovery == null) return;
        try {
            nsd.stopServiceDiscovery(discovery);
        } catch (IllegalArgumentException ignored) {
        }
        discovery = null;
    }

    // One resolve at a time: before Android 14 a second one fails while the first runs.
    @SuppressWarnings("deprecation")
    private void resolveNext() {
        if (resolving || toResolve.isEmpty()) return;
        resolving = true;
        nsd.resolveService(toResolve.poll(), new NsdManager.ResolveListener() {
            @Override public void onResolveFailed(NsdServiceInfo info, int code) {
                main.post(() -> {
                    resolving = false;
                    resolveNext();
                });
            }

            @Override public void onServiceResolved(NsdServiceInfo info) {
                String host = info.getHost().getHostAddress();
                main.post(() -> {
                    resolving = false;
                    tvs.put(host, info.getServiceName());
                    renderFound();
                    resolveNext();
                });
            }
        });
    }

    private void buildTvTab() {
        tvTab.removeAllViews();
        tvTab.addView(ui.heading("TV"));
        tvTab.addView(ui.text(atv.host() == null ? "Pick your TV. It has to be on the same Wi-Fi."
                : "Connected to " + name(atv.host()), 14, Ui.MUTED));
        found = ui.column(6);
        tvTab.addView(found);
        renderFound();
        EditText manual = ui.input("Or type its address, 192.168.1.50", false);
        manual.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout manualRow = ui.row(8);
        manualRow.addView(manual, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        manualRow.addView(ui.button("Use", v -> {
            String host = manual.getText().toString().trim();
            if (!host.isEmpty()) choose(host);
        }));
        tvTab.addView(manualRow);
        if (atv.host() == null) return;
        tvTab.addView(ui.button("Pair again", v -> {
            showTab(0);
            atv.startPairing();
        }));
        tvTab.addView(ui.heading("Theme"));
        LinearLayout themes = ui.column(6);
        themes.setTag("themes");
        tvTab.addView(themes);
        tvTab.addView(ui.heading("Launcher"));
        tvTab.addView(ui.button("Log out of the launcher", v -> {
            tv.logOut();
            state = null;
            schema = null;
            appsLoaded = false;
            loadLauncher();
        }));
    }

    private String name(String host) {
        String n = tvs.get(host);
        return n != null ? n + " (" + host + ")" : host;
    }

    private void renderFound() {
        if (found == null) return;
        found.removeAllViews();
        for (Map.Entry<String, String> e : tvs.entrySet()) {
            boolean current = e.getKey().equals(atv.host());
            TextView b = current ? ui.primary(e.getValue(), null) : ui.button(e.getValue(), v -> choose(e.getKey()));
            found.addView(b);
        }
        if (tvs.isEmpty()) found.addView(ui.text("Looking for TVs…", 14, Ui.MUTED));
    }

    private void loadLauncher() {
        if (atv.host() == null) {
            renderLauncherTabs();
            return;
        }
        if (!tv.loggedIn()) {
            renderLauncherTabs();
            return;
        }
        if (schema == null) {
            tv.get("schema", body -> {
                try {
                    schema = new JSONObject(body);
                    buildVisualizer();
                } catch (JSONException e) {
                    toast(e.getMessage());
                }
                poll();
            }, this::launcherFailed);
        } else {
            poll();
        }
    }

    private void launcherFailed(String message) {
        renderLauncherTabs();
        toast(message);
    }

    private void poll() {
        main.removeCallbacks(poll);
        main.postDelayed(poll, POLL_MS);
        if (atv.host() == null || !tv.loggedIn()) return;
        tv.get("state", this::render, m -> {});
    }

    private void cmd(JSONObject c) {
        tv.post("cmd", c, this::render, this::launcherFailed);
    }

    private void cmd(String what, Object... pairs) {
        try {
            JSONObject c = new JSONObject().put("do", what);
            for (int i = 0; i < pairs.length; i += 2) c.put((String) pairs[i], pairs[i + 1]);
            cmd(c);
        } catch (JSONException e) {
            toast(e.getMessage());
        }
    }

    private void render(String body) {
        try {
            state = new JSONObject(body);
        } catch (JSONException e) {
            return;
        }
        renderLauncherTabs();
    }

    private void renderLauncherTabs() {
        boolean ready = atv.host() != null && tv.loggedIn() && state != null;
        if (!ready) {
            for (LinearLayout tab : new LinearLayout[] {apps, vis, fun}) {
                tab.removeAllViews();
                tab.addView(atv.host() == null ? ui.text("Pick a TV under TV first.", 14, Ui.MUTED) : loginCard());
            }
            spinners.clear();
            soundsKey = null;
            appsLoaded = false;
            return;
        }
        if (schema != null && vis.getChildCount() <= 1) buildVisualizer();
        renderVisualizer();
        renderFun();
        renderThemes();
    }

    private View loginCard() {
        LinearLayout card = ui.card();
        card.addView(ui.text("These need the cleanyourtv launcher on the TV. Enter the code from Launcher settings, "
                + "Phone remote.", 14, Ui.MUTED));
        EditText code = ui.input("000000", false);
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        card.addView(code);
        card.addView(ui.primary("Connect", v -> tv.login(code.getText().toString().trim(), this::loadLauncher, this::toast)));
        card.addView(ui.button("Show the code on the TV", v ->
                tv.post("showcode", new JSONObject(), b -> toast("Look at the TV"), this::toast)));
        return card;
    }

    private void loadApps() {
        if (appsLoaded || !tv.loggedIn() || atv.host() == null) return;
        tv.get("apps", body -> {
            try {
                JSONArray list = new JSONArray(body);
                apps.removeAllViews();
                LinearLayout row = null;
                for (int i = 0; i < list.length(); i++) {
                    JSONObject a = list.getJSONObject(i);
                    if (i % 2 == 0) {
                        row = ui.row(10);
                        apps.addView(row);
                    }
                    row.addView(appTile(a.getString("pkg"), a.getString("label")),
                            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                }
                if (list.length() % 2 == 1) row.addView(space(), new LinearLayout.LayoutParams(0, 1, 1));
                appsLoaded = true;
            } catch (JSONException e) {
                toast(e.getMessage());
            }
        }, this::launcherFailed);
    }

    private View appTile(String pkg, String label) {
        LinearLayout tile = ui.column(0);
        tile.setBackground(ui.shape(Ui.CARD, Ui.LINE, 14));
        tile.setClipToOutline(true);
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setBackgroundColor(0xFF0F131A);
        tile.addView(image, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(90)));
        TextView name = ui.text(label, 13, Ui.TEXT);
        name.setSingleLine(true);
        name.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        tile.addView(name);
        tile.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            cmd("launch", "pkg", pkg);
            toast(label);
        });
        tv.icon(pkg, image::setImageBitmap);
        return tile;
    }

    private void buildVisualizer() {
        vis.removeAllViews();
        spinners.clear();
        if (schema == null) return;
        vis.addView(ui.even(ui.primary("Open", v -> cmd("visualizer")), ui.button("Something else", v -> cmd("visnext")),
                ui.button("Screensaver", v -> cmd("screensaver"))));
        TextView off = ui.text("The theme on the TV has no visualizer. Pick one that has it under TV.", 14, Ui.MUTED);
        off.setTag("off");
        vis.addView(off);
        try {
            JSONArray sections = schema.getJSONArray("sections");
            JSONArray settings = schema.getJSONArray("settings");
            JSONObject ids = schema.getJSONObject("ids");
            for (int s = 0; s < sections.length(); s++) {
                JSONObject section = sections.getJSONObject(s);
                vis.addView(ui.heading(section.getString("name")));
                JSONArray list = section.getJSONArray("settings");
                for (int i = 0; i < list.length(); i++) {
                    int id = list.getInt(i);
                    if (id == ids.getInt("shapes")) {
                        vis.addView(ui.text("Shapes", 15, Ui.TEXT));
                        JSONArray shapes = schema.getJSONArray("shapes");
                        for (int k = 0; k < shapes.length(); k++) {
                            vis.addView(oftenRow(shapes.getString(k), "shape", k));
                        }
                    } else {
                        vis.addView(settingRow(settings.getJSONObject(id), id == ids.getInt("resolution")));
                    }
                }
            }
            vis.addView(ui.heading("Effects"));
            JSONArray effects = schema.getJSONArray("effects");
            for (int i = 0; i < effects.length(); i++) {
                int id = effects.getInt(i);
                vis.addView(oftenRow(settings.getJSONObject(id).getString("name"), "vis", id));
            }
        } catch (JSONException e) {
            toast(e.getMessage());
        }
        TextView reset = ui.button("Reset to the theme", v -> cmd("visreset"));
        vis.addView(reset);
    }

    private View settingRow(JSONObject setting, boolean resolution) throws JSONException {
        LinearLayout row = ui.card();
        row.addView(ui.text(setting.getString("name"), 15, Ui.TEXT));
        List<String> labels = new ArrayList<>();
        List<Integer> values = new ArrayList<>();
        if (resolution) {
            JSONArray r = schema.getJSONArray("resolutions");
            for (int i = 0; i < r.length(); i++) {
                values.add(r.getInt(i));
                labels.add(r.getInt(i) == 0 ? "Auto" : r.getInt(i) + "%");
            }
        } else {
            JSONArray l = setting.getJSONArray("labels");
            JSONArray order = setting.optJSONArray("order");
            for (int i = 0; i < (order != null ? order.length() : l.length()); i++) {
                int v = order != null ? order.getInt(i) : i;
                values.add(v);
                labels.add(l.getString(v));
            }
        }
        Spinner spinner = spinner(labels, values, "vis", setting.getInt("id"));
        row.addView(spinner);
        JSONArray notes = setting.optJSONArray("notes");
        if (notes != null) {
            TextView note = ui.text("", 13, Ui.MUTED);
            spinner.setTag(R.id.note, new Object[] {note, notes});
            row.addView(note);
        }
        return row;
    }

    private View oftenRow(String name, String kind, int id) throws JSONException {
        LinearLayout row = ui.row(8);
        row.setPadding(ui.dp(4), 0, 0, 0);
        TextView label = ui.text(name, 14, Ui.TEXT);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        JSONArray often = schema.getJSONArray("often");
        List<String> labels = new ArrayList<>();
        List<Integer> values = new ArrayList<>();
        for (int i = 0; i < often.length(); i++) {
            labels.add(often.getString(i));
            values.add(i);
        }
        row.addView(spinner(labels, values, kind, id), new LinearLayout.LayoutParams(ui.dp(150),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private Spinner spinner(List<String> labels, List<Integer> values, String kind, int id) {
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setBackground(ui.shape(0xFF1C2533, Ui.LINE, 12));
        spinner.setTag(new Object[] {kind, id, values});
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long rowId) {
                if (updating || state == null) return;
                int value = values.get(position);
                if (value == current(kind, id)) return;
                if ("shape".equals(kind)) cmd("shape", "k", id, "often", value);
                else cmd("vis", "setting", id, "value", value);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        spinners.add(spinner);
        return spinner;
    }

    private int current(String kind, int id) {
        JSONObject v = state.optJSONObject("vis");
        if (v == null) return -1;
        JSONArray list = v.optJSONArray("shape".equals(kind) ? "shapes" : "values");
        return list == null ? -1 : list.optInt(id, -1);
    }

    @SuppressWarnings("unchecked")
    private void renderVisualizer() {
        View off = vis.findViewWithTag("off");
        JSONObject v = state.optJSONObject("vis");
        if (off != null && v != null) off.setVisibility(v.optBoolean("offered") ? View.GONE : View.VISIBLE);
        updating = true;
        for (Spinner s : spinners) {
            Object[] tag = (Object[]) s.getTag();
            int value = current((String) tag[0], (Integer) tag[1]);
            int at = ((List<Integer>) tag[2]).indexOf(value);
            if (at >= 0 && s.getSelectedItemPosition() != at) s.setSelection(at, false);
            Object[] note = (Object[]) s.getTag(R.id.note);
            if (note != null) ((TextView) note[0]).setText(((JSONArray) note[1]).optString(value, ""));
        }
        main.post(() -> updating = false);
    }

    private void renderFun() {
        JSONArray sounds = state.optJSONArray("sounds");
        String key = String.valueOf(sounds) + state.optLong("sleepIn") / 60;
        if (key.equals(soundsKey)) return;
        soundsKey = key;
        fun.removeAllViews();
        fun.addView(ui.heading("Soundboard"));
        if (sounds == null || sounds.length() == 0) fun.addView(ui.text("No sounds yet.", 14, Ui.MUTED));
        LinearLayout row = null;
        for (int i = 0; sounds != null && i < sounds.length(); i++) {
            String name = sounds.optString(i);
            if (i % 2 == 0) {
                row = ui.row(8);
                fun.addView(row);
            }
            TextView b = ui.button(name.replaceFirst("^theme/", "🎨 ").replaceFirst("\\.[A-Za-z0-9]+$", ""),
                    v -> cmd("sound", "name", name));
            if (!name.startsWith("theme/")) {
                b.setOnLongClickListener(v -> {
                    new AlertDialog.Builder(this).setMessage("Delete " + name + "?")
                            .setPositiveButton("Delete", (d, w) -> cmd("unsound", "name", name))
                            .setNegativeButton(android.R.string.cancel, null).show();
                    return true;
                });
            }
            row.addView(b, new LinearLayout.LayoutParams(0, ui.dp(64), 1));
        }
        if (sounds != null && sounds.length() % 2 == 1) row.addView(space(), new LinearLayout.LayoutParams(0, 1, 1));
        fun.addView(ui.button("Add sounds from the phone", v -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("audio/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(pick, PICK_SOUNDS);
        }));
        fun.addView(ui.text("Hold a sound to delete it.", 13, Ui.MUTED));

        fun.addView(ui.heading("Say on the TV"));
        EditText say = ui.input("Message on the TV", false);
        say.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        LinearLayout sayRow = ui.row(8);
        sayRow.addView(say, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        sayRow.addView(ui.button("Send", v -> {
            String text = say.getText().toString().trim();
            if (text.isEmpty()) return;
            cmd("say", "text", text);
            say.setText("");
        }));
        fun.addView(sayRow);

        fun.addView(ui.heading("Sleep timer"));
        fun.addView(ui.even(sleepButton("15m", 15), sleepButton("30m", 30), sleepButton("1h", 60),
                sleepButton("1h30", 90), sleepButton("Off", 0)));
        long sleepIn = state.optLong("sleepIn");
        if (sleepIn > 0) fun.addView(ui.text("Off in " + (sleepIn + 59) / 60 + " min", 14, Ui.MUTED));
    }

    private TextView sleepButton(String label, int minutes) {
        TextView b = ui.button(label, v -> cmd("sleep", "minutes", minutes));
        b.setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(8));
        return b;
    }

    private void renderThemes() {
        LinearLayout box = tvTab.findViewWithTag("themes");
        if (box == null) return;
        JSONArray themes = state.optJSONArray("themes");
        String current = state.optString("theme");
        box.removeAllViews();
        for (int i = 0; themes != null && i < themes.length(); i++) {
            String name = themes.optString(i);
            box.addView(name.equals(current) ? ui.primary(name, null) : ui.button(name, v -> {
                cmd("theme", "name", name);
                toast("Theme " + name);
            }));
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_SOUNDS || result != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        for (Uri uri : uris) uploadSound(uri);
    }

    private void uploadSound(Uri uri) {
        String name = "sound.mp3";
        try (Cursor c = getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        }
        name = name.replaceAll("[^\\w .()-]", "_");
        if (name.length() > 80) name = name.substring(name.length() - 80);
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) return;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                if (out.size() > 8 << 20) throw new IOException("too large, 8 MB at most");
            }
            String shown = name;
            tv.upload("sound?name=" + Uri.encode(name), out.toByteArray(), body -> {
                render(body);
                toast("Added " + shown);
            }, this::toast);
        } catch (IOException e) {
            toast(e.getMessage());
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
