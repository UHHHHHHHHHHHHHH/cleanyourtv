package com.gathin.tvremote;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** The cleanyourtv launcher's phone remote API on the TV: apps, themes, the visualizer, sounds and messages. */
final class Launcher {
    static final int PORT = 8642;

    interface Callback {
        void done(String body);
    }

    private final SharedPreferences prefs;
    private final ExecutorService net = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Bitmap> icons = new HashMap<>();
    private String host;

    Launcher(Context context) {
        prefs = context.getSharedPreferences("launcher", Context.MODE_PRIVATE);
    }

    void setHost(String host) {
        this.host = host;
        synchronized (icons) {
            icons.clear();
        }
    }

    boolean loggedIn() {
        return token() != null;
    }

    private String token() {
        return host == null ? null : prefs.getString("token_" + host, null);
    }

    void logOut() {
        if (host != null) prefs.edit().remove("token_" + host).apply();
    }

    void login(String code, Runnable ok, Consumer<String> fail) {
        try {
            post("login", new JSONObject().put("code", code), body -> {
                try {
                    prefs.edit().putString("token_" + host, new JSONObject(body).getString("token")).apply();
                    ok.run();
                } catch (JSONException e) {
                    fail.accept(e.getMessage());
                }
            }, fail);
        } catch (JSONException e) {
            fail.accept(e.getMessage());
        }
    }

    void get(String path, Callback ok, Consumer<String> fail) {
        call("GET", path, null, ok, fail);
    }

    void post(String path, JSONObject body, Callback ok, Consumer<String> fail) {
        call("POST", path, body.toString().getBytes(StandardCharsets.UTF_8), ok, fail);
    }

    void upload(String path, byte[] body, Callback ok, Consumer<String> fail) {
        call("POST", path, body, ok, fail);
    }

    void icon(String pkg, Consumer<Bitmap> done) {
        synchronized (icons) {
            Bitmap cached = icons.get(pkg);
            if (cached != null) {
                done.accept(cached);
                return;
            }
        }
        String h = host;
        String t = token();
        net.execute(() -> {
            try {
                HttpURLConnection c = open("GET", "icon?pkg=" + URLEncoder.encode(pkg, "UTF-8"), h, t);
                Bitmap b;
                try (InputStream in = c.getInputStream()) {
                    b = BitmapFactory.decodeStream(in);
                }
                if (b == null) return;
                synchronized (icons) {
                    icons.put(pkg, b);
                }
                main.post(() -> done.accept(b));
            } catch (IOException ignored) {
            }
        });
    }

    private void call(String method, String path, byte[] body, Callback ok, Consumer<String> fail) {
        String h = host;
        String t = token();
        net.execute(() -> {
            try {
                if (h == null) throw new IOException("no TV chosen");
                HttpURLConnection c = open(method, path, h, t);
                if (body != null) {
                    c.setDoOutput(true);
                    c.setFixedLengthStreamingMode(body.length);
                    try (OutputStream out = c.getOutputStream()) {
                        out.write(body);
                    }
                }
                int status = c.getResponseCode();
                InputStream in = status < 400 ? c.getInputStream() : c.getErrorStream();
                String text = in == null ? "" : read(in);
                if (status == 401) {
                    logOut();
                    throw new IOException("log in with the code from the TV");
                }
                if (status >= 400) {
                    String message = text;
                    try {
                        message = new JSONObject(text).optString("error", text);
                    } catch (JSONException ignored) {
                    }
                    throw new IOException(message);
                }
                main.post(() -> ok.done(text));
            } catch (IOException e) {
                String message = e.getMessage() == null ? e.toString() : e.getMessage();
                main.post(() -> fail.accept(message));
            }
        });
    }

    private static HttpURLConnection open(String method, String path, String host, String token) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + PORT + "/api/" + path).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(3000);
        c.setReadTimeout(15000);
        if (token != null) c.setRequestProperty("X-Token", token);
        return c;
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = s.read(buffer)) > 0) out.write(buffer, 0, n);
            return out.toString("UTF-8");
        }
    }
}
