package com.gathin.tvhome;

import android.content.Context;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A small HTTP/1.1 server for the phone remote: the page from assets/remote, and /api for PhoneRemote. */
final class RemoteServer {
    static final int PORT = 8642;
    private static final int MAX_BODY = 8 << 20;
    private static RemoteServer running;

    private final Context context;
    private final PhoneRemote api;
    private final ExecutorService workers = Executors.newFixedThreadPool(4);

    static synchronized void start(Context ctx) {
        if (running != null) return;
        running = new RemoteServer(ctx.getApplicationContext());
        Thread accept = new Thread(running::acceptLoop, "RemoteServer");
        accept.setDaemon(true);
        accept.start();
    }

    static synchronized PhoneRemote api() {
        return running.api;
    }

    private RemoteServer(Context context) {
        this.context = context;
        api = new PhoneRemote(context);
    }

    private void acceptLoop() {
        try (ServerSocket server = new ServerSocket(PORT)) {
            while (true) {
                Socket client = server.accept();
                workers.execute(() -> serve(client));
            }
        } catch (IOException e) {
            Log.w("RemoteServer", "stopped: " + e);
        }
    }

    private void serve(Socket client) {
        try (Socket socket = client) {
            socket.setSoTimeout(15000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            Request request = Request.read(in);
            Response response;
            if (request == null) {
                response = Response.error(400, "bad request");
            } else if (request.path.equals("/app.apk")) {
                response = phoneApp();
            } else if (request.path.startsWith("/api/")) {
                response = api.handle(request);
            } else {
                response = asset(request.path);
            }
            response.write(socket.getOutputStream());
        } catch (IOException e) {
            Log.w("RemoteServer", "request: " + e);
        } catch (RuntimeException e) {
            Log.e("RemoteServer", "request failed", e);
        }
    }

    private Response phoneApp() throws IOException {
        java.io.File apk = api.phoneApp();
        if (!apk.isFile()) return Response.error(404, "no phone app on this TV yet");
        return new Response(200, "application/vnd.android.package-archive",
                java.nio.file.Files.readAllBytes(apk.toPath()));
    }

    private Response asset(String path) {
        String name = path.equals("/") ? "index.html" : path.substring(1);
        if (name.contains("..") || name.startsWith("/")) return Response.error(404, "not found");
        try (InputStream in = context.getAssets().open("remote/" + name)) {
            return new Response(200, type(name), readAll(in, MAX_BODY));
        } catch (FileNotFoundException e) {
            return Response.error(404, "not found");
        } catch (IOException e) {
            return Response.error(500, e.toString());
        }
    }

    private static String type(String name) {
        if (name.endsWith(".html")) return "text/html; charset=utf-8";
        if (name.endsWith(".js")) return "text/javascript; charset=utf-8";
        if (name.endsWith(".css")) return "text/css; charset=utf-8";
        if (name.endsWith(".svg")) return "image/svg+xml";
        if (name.endsWith(".webmanifest")) return "application/manifest+json";
        if (name.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
            if (out.size() > max) throw new IOException("too large");
        }
        return out.toByteArray();
    }

    static final class Request {
        final String method;
        final String path;
        final Map<String, String> query = new HashMap<>();
        final Map<String, String> headers = new HashMap<>();
        byte[] body = new byte[0];

        private Request(String method, String path) {
            this.method = method;
            this.path = path;
        }

        String param(String name) {
            String header = headers.get(name.toLowerCase(java.util.Locale.ROOT));
            return header != null ? header : query.get(name);
        }

        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }

        static Request read(InputStream in) throws IOException {
            String line = line(in);
            if (line == null) return null;
            String[] parts = line.split(" ");
            if (parts.length < 2) return null;
            String target = parts[1];
            int q = target.indexOf('?');
            Request r = new Request(parts[0], q < 0 ? target : target.substring(0, q));
            if (q >= 0) {
                for (String pair : target.substring(q + 1).split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq <= 0) continue;
                    r.query.put(decode(pair.substring(0, eq)), decode(pair.substring(eq + 1)));
                }
            }
            while ((line = line(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    r.headers.put(line.substring(0, colon).trim().toLowerCase(java.util.Locale.ROOT),
                            line.substring(colon + 1).trim());
                }
            }
            String length = r.headers.get("content-length");
            if (length != null) {
                int n = Integer.parseInt(length);
                if (n < 0 || n > MAX_BODY) return null;
                r.body = new byte[n];
                int read = 0;
                while (read < n) {
                    int got = in.read(r.body, read, n - read);
                    if (got < 0) return null;
                    read += got;
                }
            }
            return r;
        }

        private static String decode(String s) {
            try {
                return URLDecoder.decode(s, "UTF-8");
            } catch (IllegalArgumentException | java.io.UnsupportedEncodingException e) {
                return s;
            }
        }

        private static String line(InputStream in) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int b;
            while ((b = in.read()) >= 0) {
                if (b == '\n') break;
                if (b != '\r') out.write(b);
                if (out.size() > 8192) throw new IOException("line too long");
            }
            if (b < 0 && out.size() == 0) return null;
            return out.toString("UTF-8");
        }
    }

    static final class Response {
        final int status;
        final String type;
        final byte[] body;

        Response(int status, String type, byte[] body) {
            this.status = status;
            this.type = type;
            this.body = body;
        }

        static Response json(String json) {
            return new Response(200, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
        }

        static Response error(int status, String message) {
            return new Response(status, "application/json; charset=utf-8",
                    ("{\"error\":" + org.json.JSONObject.quote(message) + "}").getBytes(StandardCharsets.UTF_8));
        }

        void write(OutputStream out) throws IOException {
            String head = "HTTP/1.1 " + status + " " + (status == 200 ? "OK" : "Error") + "\r\n"
                    + "Content-Type: " + type + "\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
        }
    }
}
