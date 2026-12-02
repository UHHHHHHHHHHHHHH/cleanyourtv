package com.gathin.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** What the phone remote can ask for. Everything but the page and the login needs the token a login hands out. */
final class PhoneRemote {
    static final String PREFS = "phone_remote";
    private static final String[] SOUND_TYPES = {".mp3", ".wav", ".ogg", ".m4a", ".aac"};

    private final Context context;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, byte[]> icons = new HashMap<>();
    private final Runnable sleep = this::sleepNow;
    private long sleepAt;
    private long lastCodeShown;
    private int wrongCodes;
    private long lockedUntil;

    PhoneRemote(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!prefs.contains("code")) newCode();
    }

    void newCode() {
        SecureRandom random = new SecureRandom();
        byte[] token = new byte[24];
        random.nextBytes(token);
        StringBuilder hex = new StringBuilder();
        for (byte b : token) hex.append(String.format(Locale.ROOT, "%02x", b));
        prefs.edit().putString("code", String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000)))
                .putString("token", hex.toString()).apply();
    }

    String code() {
        return prefs.getString("code", "");
    }

    RemoteServer.Response handle(RemoteServer.Request r) {
        try {
            switch (r.path) {
                case "/api/login": return login(r);
                case "/api/showcode": return showCode();
                default: break;
            }
            String token = r.param("X-Token");
            if (token == null) token = r.query.get("t");
            if (token == null || !token.equals(prefs.getString("token", null))) {
                return RemoteServer.Response.error(401, "log in with the code from the TV");
            }
            switch (r.path) {
                case "/api/state": return RemoteServer.Response.json(state().toString());
                case "/api/schema": return RemoteServer.Response.json(schema().toString());
                case "/api/apps": return RemoteServer.Response.json(apps().toString());
                case "/api/icon": return icon(r.query.get("pkg"));
                case "/api/sound": return upload(r);
                case "/api/app": return uploadApp(r);
                case "/api/cmd": return command(new JSONObject(r.text()));
                default: return RemoteServer.Response.error(404, "no such call");
            }
        } catch (JSONException | IOException | IllegalArgumentException e) {
            return RemoteServer.Response.error(400, String.valueOf(e.getMessage()));
        }
    }

    private synchronized RemoteServer.Response login(RemoteServer.Request r) throws JSONException {
        long now = SystemClock.elapsedRealtime();
        if (now < lockedUntil) return RemoteServer.Response.error(429, "too many wrong codes, wait a minute");
        String code = new JSONObject(r.text()).optString("code").trim();
        if (!code.equals(code())) {
            if (++wrongCodes >= 5) {
                wrongCodes = 0;
                lockedUntil = now + 60_000;
            }
            return RemoteServer.Response.error(403, "wrong code");
        }
        wrongCodes = 0;
        return RemoteServer.Response.json(new JSONObject().put("token", prefs.getString("token", "")).toString());
    }

    private synchronized RemoteServer.Response showCode() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastCodeShown > 10_000) {
            lastCodeShown = now;
            say(context.getString(R.string.phone_remote_code_toast, code()));
        }
        return RemoteServer.Response.json("{}");
    }

    private JSONObject state() throws JSONException {
        JSONObject s = new JSONObject();
        s.put("theme", ThemeLibrary.current(context));
        s.put("themes", new JSONArray(ThemeLibrary.names(context)));
        AudioManager audio = context.getSystemService(AudioManager.class);
        s.put("volume", new JSONObject()
                .put("level", audio.getStreamVolume(AudioManager.STREAM_MUSIC))
                .put("max", audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
                .put("muted", audio.isStreamMute(AudioManager.STREAM_MUSIC)));
        s.put("app", phoneApp().isFile());
        VisualizerOptions options = Config.visualizerOptions(context);
        JSONArray values = new JSONArray();
        for (int i = 0; i < VisualizerOptions.COUNT; i++) values.put(options.get(i));
        JSONArray shapes = new JSONArray();
        for (int k = 0; k < VisualizerOptions.SHAPE_COUNT; k++) shapes.put(options.shape(k));
        s.put("vis", new JSONObject().put("offered", Config.visualizerOffered(context)).put("values", values)
                .put("shapes", shapes));
        s.put("sounds", new JSONArray(sounds().keySet()));
        s.put("sleepIn", sleepAt == 0 ? 0 : Math.max(0, (sleepAt - SystemClock.elapsedRealtime()) / 1000));
        return s;
    }

    private JSONObject schema() throws JSONException {
        Resources res = context.getResources();
        JSONArray settings = new JSONArray();
        TypedArray lists = res.obtainTypedArray(R.array.visualizer_lists);
        for (int i = 0; i < VisualizerOptions.COUNT; i++) {
            String[] labels = res.getStringArray(lists.getResourceId(i, 0));
            JSONObject s = new JSONObject().put("id", i).put("key", VisualizerOptions.KEYS[i]).put("name", labels[0])
                    .put("labels", new JSONArray(Arrays.asList(labels).subList(1, labels.length)));
            int[] order = VisualizerOptions.order(i);
            if (order != null) {
                JSONArray o = new JSONArray();
                for (int v : order) o.put(v);
                s.put("order", o);
            }
            int notes = VisualizerPanel.notes(i);
            if (notes != 0) s.put("notes", new JSONArray(Arrays.asList(res.getStringArray(notes))));
            settings.put(s);
        }
        lists.recycle();
        JSONArray sections = new JSONArray();
        String[] names = res.getStringArray(R.array.visualizer_sections);
        for (int s = 0; s < VisualizerPanel.SECTIONS.length; s++) {
            JSONArray ids = new JSONArray();
            for (int id : VisualizerPanel.SECTIONS[s]) ids.put(id);
            sections.put(new JSONObject().put("name", names[s]).put("settings", ids));
        }
        JSONArray effects = new JSONArray();
        for (int id : VisualizerPanel.EFFECTS) effects.put(id);
        JSONArray resolutions = new JSONArray();
        for (int v : VisualizerPanel.RESOLUTIONS) resolutions.put(v);
        return new JSONObject().put("settings", settings).put("sections", sections).put("effects", effects)
                .put("shapes", new JSONArray(Arrays.asList(res.getStringArray(R.array.visualizer_shape_names))))
                .put("often", new JSONArray(Arrays.asList(res.getStringArray(R.array.visualizer_often))))
                .put("resolutions", resolutions)
                .put("ids", new JSONObject().put("enabled", VisualizerOptions.ENABLED)
                        .put("resolution", VisualizerOptions.RESOLUTION).put("shapes", VisualizerOptions.SHAPES));
    }

    private JSONArray apps() throws JSONException {
        PackageManager pm = context.getPackageManager();
        TreeMap<String, String> byLabel = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String category : new String[] {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            Intent query = new Intent(Intent.ACTION_MAIN).addCategory(category);
            for (ResolveInfo info : pm.queryIntentActivities(query, 0)) {
                String pkg = info.activityInfo.packageName;
                if (byLabel.containsValue(pkg)) continue;
                byLabel.put(info.loadLabel(pm).toString() + "\u0000" + pkg, pkg);
            }
        }
        JSONArray apps = new JSONArray();
        for (Map.Entry<String, String> e : byLabel.entrySet()) {
            String label = e.getKey().substring(0, e.getKey().indexOf('\u0000'));
            apps.put(new JSONObject().put("pkg", e.getValue()).put("label", label));
        }
        return apps;
    }

    private RemoteServer.Response icon(String pkg) {
        if (pkg == null) return RemoteServer.Response.error(400, "pkg");
        byte[] png;
        synchronized (icons) {
            png = icons.get(pkg);
        }
        if (png == null) {
            try {
                ApplicationInfo info = context.getPackageManager().getApplicationInfo(pkg, 0);
                PackageManager pm = context.getPackageManager();
                Drawable banner = info.loadBanner(pm);
                Drawable d = banner != null ? banner : info.loadIcon(pm);
                int w = banner != null ? 320 : 180;
                int h = 180;
                Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bitmap);
                if (banner != null) {
                    d.setBounds(0, 0, w, h);
                } else {
                    d.setBounds(30, 10, 150, 130);
                }
                d.draw(canvas);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
                bitmap.recycle();
                png = out.toByteArray();
            } catch (PackageManager.NameNotFoundException e) {
                return RemoteServer.Response.error(404, "no such app");
            }
            synchronized (icons) {
                icons.put(pkg, png);
            }
        }
        return new RemoteServer.Response(200, "image/png", png);
    }

    private RemoteServer.Response command(JSONObject c) throws JSONException, IOException {
        switch (c.getString("do")) {
            case "launch":
                launch(c.getString("pkg"));
                break;
            case "volume":
                volume(c);
                break;
            case "theme":
                main.post(() -> theme(c.optString("name")));
                break;
            case "vis":
                setVisualizer(c.getInt("setting"), c.getInt("value"));
                break;
            case "shape": {
                int k = c.getInt("k");
                if (k < 0 || k >= VisualizerOptions.SHAPE_COUNT) throw new IllegalArgumentException("shape");
                int value = Config.visualizerOptions(context).withShape(k, c.getInt("often"));
                setVisualizer(VisualizerOptions.settingOf(k), value);
                break;
            }
            case "visreset":
                main.post(() -> {
                    // Not clear(): before Android 11 it tells no listener, and the visualizers follow theirs.
                    SharedPreferences.Editor edit = context.getSharedPreferences(Config.VISUALIZER_NAME, Context.MODE_PRIVATE).edit();
                    for (String key : VisualizerOptions.KEYS) edit.remove(key);
                    edit.apply();
                });
                break;
            case "visnext":
                VisualizerFollow.skipAll();
                break;
            case "visualizer":
                start(new Intent().setComponent(new ComponentName(context, context.getPackageName() + ".VisualizerTile")));
                break;
            case "screensaver":
                start(RemoteKeys.screensaver(context));
                break;
            case "say":
                say(c.getString("text"));
                break;
            case "sound":
                play(c.getString("name"));
                break;
            case "unsound":
                deleteSound(c.getString("name"));
                break;
            case "sleep":
                setSleep(c.getInt("minutes"));
                break;
            default:
                throw new IllegalArgumentException("unknown command");
        }
        return RemoteServer.Response.json(state().toString());
    }

    private void launch(String pkg) {
        PackageManager pm = context.getPackageManager();
        Intent open = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (open == null) open = pm.getLaunchIntentForPackage(pkg);
        if (open == null) throw new IllegalArgumentException("no such app");
        start(open);
    }

    private void start(Intent intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        main.post(() -> {
            try {
                context.startActivity(intent);
            } catch (RuntimeException e) {
                say(e.getMessage());
            }
        });
    }

    private void volume(JSONObject c) {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (c.has("mute")) {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    c.optBoolean("mute") ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI);
        }
        if (c.has("level")) {
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(0, Math.min(max, c.optInt("level"))),
                    AudioManager.FLAG_SHOW_UI);
        }
    }

    private void theme(String name) {
        if (!ThemeLibrary.apply(context, name)) {
            say(context.getString(R.string.theme_failed));
            return;
        }
        SharedPreferences settings = context.getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE);
        settings.edit().putLong(Config.SETTINGS_REVISION_KEY, settings.getLong(Config.SETTINGS_REVISION_KEY, 0) + 1).apply();
    }

    private void setVisualizer(int setting, int value) {
        if (setting < 0 || setting >= VisualizerOptions.COUNT || !VisualizerOptions.valid(setting, value)) {
            throw new IllegalArgumentException("no such choice");
        }
        // On the main thread: the visualizers follow the saved choices from their listeners there.
        main.post(() -> context.getSharedPreferences(Config.VISUALIZER_NAME, Context.MODE_PRIVATE).edit()
                .putInt(VisualizerOptions.KEYS[setting], value).apply());
    }

    @SuppressWarnings("deprecation")
    private void say(String text) {
        main.post(() -> {
            TextView view = new TextView(context);
            view.setText(text);
            view.setTextColor(Color.WHITE);
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
            view.setGravity(Gravity.CENTER);
            int pad = Math.round(24 * context.getResources().getDisplayMetrics().density);
            view.setPadding(pad * 2, pad, pad * 2, pad);
            GradientDrawable background = new GradientDrawable();
            background.setColor(0xE60B0E13);
            background.setCornerRadius(pad);
            view.setBackground(background);
            Toast toast = new Toast(context);
            toast.setView(view);
            toast.setDuration(Toast.LENGTH_LONG);
            toast.setGravity(Gravity.CENTER, 0, 0);
            toast.show();
        });
    }

    private File soundDir() {
        return new File(context.getFilesDir(), "soundboard");
    }

    private Map<String, File> sounds() {
        Map<String, File> found = new TreeMap<>();
        File base = Config.dir(context);
        File[] fx = base == null ? null : new File(base, ThemeFiles.FX).listFiles();
        if (fx != null) for (File f : fx) if (isSound(f.getName())) found.put("theme/" + f.getName(), f);
        File[] own = soundDir().listFiles();
        if (own != null) for (File f : own) if (isSound(f.getName())) found.put(f.getName(), f);
        return found;
    }

    private static boolean isSound(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String type : SOUND_TYPES) if (lower.endsWith(type)) return true;
        return false;
    }

    private RemoteServer.Response upload(RemoteServer.Request r) throws IOException, JSONException {
        String name = r.query.get("name");
        if (name == null || !isSound(name) || !name.matches("[\\w .()-]{1,80}")) {
            throw new IllegalArgumentException("a sound file name ending in .mp3, .wav, .ogg, .m4a or .aac");
        }
        File dir = soundDir();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("no room for sounds");
        try (FileOutputStream out = new FileOutputStream(new File(dir, name))) {
            out.write(r.body);
        }
        return RemoteServer.Response.json(state().toString());
    }

    File phoneApp() {
        return new File(context.getFilesDir(), "phone-remote.apk");
    }

    private RemoteServer.Response uploadApp(RemoteServer.Request r) throws IOException {
        if (r.body.length < 4 || r.body[0] != 'P' || r.body[1] != 'K') throw new IllegalArgumentException("not an APK");
        File tmp = new File(context.getFilesDir(), "phone-remote.apk.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(r.body);
        }
        if (!tmp.renameTo(phoneApp())) throw new IOException("could not keep the APK");
        return RemoteServer.Response.json("{}");
    }

    private void deleteSound(String name) {
        File f = new File(soundDir(), name);
        if (!f.getParentFile().equals(soundDir()) || !f.delete()) throw new IllegalArgumentException("no such sound");
    }

    private void play(String name) {
        File f = sounds().get(name);
        if (f == null) throw new IllegalArgumentException("no such sound");
        main.post(() -> {
            MediaPlayer player = new MediaPlayer();
            try {
                player.setDataSource(f.getPath());
                player.setOnCompletionListener(MediaPlayer::release);
                player.setOnErrorListener((p, what, extra) -> {
                    p.release();
                    return true;
                });
                player.setOnPreparedListener(MediaPlayer::start);
                player.prepareAsync();
            } catch (IOException | RuntimeException e) {
                player.release();
            }
        });
    }

    private void setSleep(int minutes) {
        main.removeCallbacks(sleep);
        sleepAt = 0;
        if (minutes <= 0) return;
        sleepAt = SystemClock.elapsedRealtime() + minutes * 60_000L;
        main.postDelayed(sleep, minutes * 60_000L);
        say(context.getResources().getQuantityString(R.plurals.phone_remote_sleep, minutes, minutes));
    }

    private void sleepNow() {
        sleepAt = 0;
        RemoteKeys.runAction(context, "sleep");
    }

    static List<String> addresses() {
        List<String> found = new ArrayList<>();
        try {
            for (java.net.NetworkInterface n : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (java.net.InetAddress a : java.util.Collections.list(n.getInetAddresses())) {
                    if (a instanceof java.net.Inet4Address && a.isSiteLocalAddress()) found.add(a.getHostAddress());
                }
            }
        } catch (java.net.SocketException ignored) {
        }
        return found;
    }
}
