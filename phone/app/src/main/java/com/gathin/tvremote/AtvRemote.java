package com.gathin.tvremote;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * A client of the TV's Android TV Remote service, the one the Google TV app talks to: it takes keys for any app on the
 * TV, but only from another device. Pairing shows a code on the TV once per TV; the client certificate is kept in the
 * app's files and is the same for every TV.
 */
final class AtvRemote {
    private static final String TAG = "AtvRemote";
    private static final int PAIRING_PORT = 6467;
    private static final int REMOTE_PORT = 6466;
    private static final int STATUS_OK = 200;
    private static final int ENCODING_HEXADECIMAL = 3;
    private static final int ROLE_INPUT = 1;
    // ping, key, ime, voice, power, volume and app link: what the Google TV app announces.
    private static final int FEATURES = 622;
    static final int SHORT = 3;

    private static AtvRemote instance;

    private final Context context;
    private final SharedPreferences prefs;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private KeyPair keys;
    private X509Certificate cert;
    private SSLSocket pairing;
    private SSLSocket remote;
    private OutputStream remoteOut;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile String host;
    private volatile String state = "unpaired";
    private volatile String error;
    private volatile Boolean on;
    private volatile Runnable listener;

    static synchronized AtvRemote get(Context ctx) {
        if (instance == null) instance = new AtvRemote(ctx.getApplicationContext());
        return instance;
    }

    private AtvRemote(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences("remote", Context.MODE_PRIVATE);
        host = prefs.getString("host", null);
        if (paired()) {
            state = "disconnected";
            io.execute(this::connectQuietly);
        }
    }

    String host() {
        return host;
    }

    void setHost(String newHost) {
        io.execute(() -> {
            closePairing();
            closeRemote();
            host = newHost;
            prefs.edit().putString("host", newHost).apply();
            error = null;
            setState(paired() ? "disconnected" : "unpaired");
            if (paired()) connectQuietly();
        });
    }

    boolean paired() {
        return host != null && prefs.getBoolean("paired_" + host, false);
    }

    /** Called on the main thread whenever state(), error() or on() may have changed. */
    void setListener(Runnable listener) {
        this.listener = listener;
    }

    private void setState(String s) {
        state = s;
        Runnable l = listener;
        if (l != null) main.post(l);
    }

    String state() {
        return state;
    }

    String error() {
        return error;
    }

    Boolean on() {
        return on;
    }

    void startPairing() {
        io.execute(() -> {
            try {
                closePairing();
                error = null;
                pairing = open(PAIRING_PORT);
                OutputStream out = pairing.getOutputStream();
                InputStream in = pairing.getInputStream();
                outer().message(10, new Proto().string(1, "atvremote").string(2, "Phone remote")).send(out);
                expect(in, 11);
                Proto encoding = new Proto().varint(1, ENCODING_HEXADECIMAL).varint(2, 6);
                outer().message(20, new Proto().message(1, encoding).varint(3, ROLE_INPUT)).send(out);
                expect(in, 20);
                outer().message(30, new Proto().message(1, encoding).varint(2, ROLE_INPUT)).send(out);
                expect(in, 31);
                setState("code");
            } catch (IOException | GeneralSecurityException e) {
                fail("pairing", e);
                closePairing();
            }
        });
    }

    void finishPairing(String code) {
        io.execute(() -> {
            try {
                if (pairing == null) throw new IOException("start pairing first");
                String hex = code.trim().toUpperCase(Locale.ROOT);
                if (!hex.matches("[0-9A-F]{6}")) throw new IOException("the code is 6 letters and digits");
                RSAPublicKey mine = (RSAPublicKey) cert.getPublicKey();
                RSAPublicKey tv = (RSAPublicKey) pairing.getSession().getPeerCertificates()[0].getPublicKey();
                MessageDigest sha = MessageDigest.getInstance("SHA-256");
                sha.update(unsigned(mine.getModulus()));
                sha.update(unsigned(mine.getPublicExponent()));
                sha.update(unsigned(tv.getModulus()));
                sha.update(unsigned(tv.getPublicExponent()));
                sha.update(new byte[] {(byte) Integer.parseInt(hex.substring(2, 4), 16),
                        (byte) Integer.parseInt(hex.substring(4, 6), 16)});
                byte[] secret = sha.digest();
                if ((secret[0] & 0xFF) != Integer.parseInt(hex.substring(0, 2), 16)) {
                    throw new IOException("that is not the code on the TV");
                }
                outer().message(40, new Proto().bytes(1, secret)).send(pairing.getOutputStream());
                expect(pairing.getInputStream(), 41);
                closePairing();
                prefs.edit().putBoolean("paired_" + host, true).apply();
                error = null;
                setState("disconnected");
                connect();
            } catch (IOException | GeneralSecurityException e) {
                fail("pairing", e);
                setState(paired() ? "disconnected" : "unpaired");
                closePairing();
            }
        });
    }

    void key(int keyCode, int direction) {
        send(new Proto().message(10, new Proto().varint(1, keyCode).varint(2, direction)));
    }

    void tap(int keyCode) {
        key(keyCode, SHORT);
    }

    /** Runs after everything asked for so far has been sent. */
    void then(Runnable done) {
        io.execute(done);
    }

    /** Types through key presses, which every TV keyboard takes: letters, digits and a little punctuation. */
    void type(String text) {
        for (char ch : text.toLowerCase(Locale.ROOT).toCharArray()) {
            int code;
            if (ch >= 'a' && ch <= 'z') code = KeyEvent.KEYCODE_A + (ch - 'a');
            else if (ch >= '0' && ch <= '9') code = KeyEvent.KEYCODE_0 + (ch - '0');
            else if (ch == ' ') code = KeyEvent.KEYCODE_SPACE;
            else if (ch == '.') code = KeyEvent.KEYCODE_PERIOD;
            else if (ch == ',') code = KeyEvent.KEYCODE_COMMA;
            else if (ch == '-') code = KeyEvent.KEYCODE_MINUS;
            else if (ch == '@') code = KeyEvent.KEYCODE_AT;
            else if (ch == '/') code = KeyEvent.KEYCODE_SLASH;
            else if (ch == '\n') code = KeyEvent.KEYCODE_ENTER;
            else continue;
            tap(code);
        }
    }

    private void send(Proto message) {
        io.execute(() -> {
            try {
                if (remoteOut == null) connect();
                write(message);
            } catch (IOException | GeneralSecurityException e) {
                fail("send", e);
                closeRemote();
            }
        });
    }

    private void connectQuietly() {
        try {
            connect();
        } catch (IOException | GeneralSecurityException e) {
            fail("connect", e);
        }
    }

    private void connect() throws IOException, GeneralSecurityException {
        if (!paired()) throw new IOException("not paired with this TV");
        closeRemote();
        SSLSocket socket = open(REMOTE_PORT);
        remote = socket;
        remoteOut = socket.getOutputStream();
        setState("connected");
        Thread reader = new Thread(() -> read(socket), "AtvRemote reader");
        reader.setDaemon(true);
        reader.start();
    }

    private void read(SSLSocket socket) {
        try {
            InputStream in = socket.getInputStream();
            while (true) {
                Proto.Reader r = new Proto.Reader(Proto.receive(in));
                while (r.next()) handle(r.field, r.bytes);
            }
        } catch (IOException e) {
            io.execute(() -> {
                if (remote == socket) {
                    closeRemote();
                    setState("disconnected");
                }
            });
        }
    }

    private void handle(int field, byte[] body) throws IOException {
        switch (field) {
            case 1:
                write(new Proto().message(1, new Proto().varint(1, FEATURES).message(2, new Proto()
                        .string(1, Build.MODEL).string(2, Build.MANUFACTURER).varint(3, 1).string(4, "1")
                        .string(5, "atvremote").string(6, "1.0.0"))));
                break;
            case 2:
                write(new Proto().message(2, new Proto().varint(1, FEATURES)));
                break;
            case 8:
                write(new Proto().message(9, new Proto().varint(1, Proto.Reader.first(body, 1, 0))));
                break;
            case 40:
                on = Proto.Reader.first(body, 1, 0) != 0;
                setState(state);
                break;
            default:
                break;
        }
    }

    private void write(Proto message) throws IOException {
        OutputStream out = remoteOut;
        if (out == null) throw new IOException("not connected");
        synchronized (out) {
            message.send(out);
        }
    }

    private static Proto outer() {
        return new Proto().varint(1, 2).varint(2, STATUS_OK);
    }

    private static void expect(InputStream in, int field) throws IOException {
        Proto.Reader r = new Proto.Reader(Proto.receive(in));
        boolean found = false;
        long status = STATUS_OK;
        while (r.next()) {
            if (r.field == 2) status = r.value;
            if (r.field == field) found = true;
        }
        if (status != STATUS_OK) throw new IOException("the TV answered " + status);
        if (!found) throw new IOException("the TV answered something else");
    }

    private SSLSocket open(int port) throws IOException, GeneralSecurityException {
        loadIdentity();
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(new KeyManager[] {new Identity()}, new TrustManager[] {new AnyServer()}, null);
        String host = this.host;
        if (host == null) throw new IOException("no TV chosen");
        Socket plain = new Socket();
        plain.connect(new InetSocketAddress(host, port), 3000);
        SSLSocket socket = (SSLSocket) tls.getSocketFactory().createSocket(plain, host, port, true);
        socket.startHandshake();
        return socket;
    }

    private void closePairing() {
        closeQuietly(pairing);
        pairing = null;
    }

    private void closeRemote() {
        closeQuietly(remote);
        remote = null;
        remoteOut = null;
        if ("connected".equals(state)) setState("disconnected");
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private void fail(String what, Exception e) {
        error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        Log.w(TAG, what + ": " + error);
        setState(state);
    }

    private void loadIdentity() throws IOException, GeneralSecurityException {
        if (cert != null) return;
        File keyFile = new File(context.getFilesDir(), "atv_remote_key");
        File certFile = new File(context.getFilesDir(), "atv_remote_cert");
        CertificateFactory x509 = CertificateFactory.getInstance("X.509");
        if (keyFile.isFile() && certFile.isFile()) {
            PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(
                    new PKCS8EncodedKeySpec(Files.readAllBytes(keyFile.toPath())));
            cert = (X509Certificate) x509.generateCertificate(new java.io.ByteArrayInputStream(
                    Files.readAllBytes(certFile.toPath())));
            keys = new KeyPair(cert.getPublicKey(), key);
            return;
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
        byte[] der = selfSigned(keys);
        cert = (X509Certificate) x509.generateCertificate(new java.io.ByteArrayInputStream(der));
        Files.write(keyFile.toPath(), keys.getPrivate().getEncoded());
        Files.write(certFile.toPath(), der);
    }

    private static byte[] unsigned(BigInteger n) {
        byte[] b = n.toByteArray();
        int skip = 0;
        while (skip < b.length - 1 && b[skip] == 0) skip++;
        byte[] out = new byte[b.length - skip];
        System.arraycopy(b, skip, out, 0, out.length);
        return out;
    }

    private static byte[] selfSigned(KeyPair pair) throws GeneralSecurityException {
        byte[] sha256WithRsa = der(0x30, der(0x06, new byte[] {0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D,
                0x01, 0x01, 0x0B}), new byte[] {0x05, 0x00});
        byte[] name = der(0x30, der(0x31, der(0x30, der(0x06, new byte[] {0x55, 0x04, 0x03}),
                der(0x0C, "cleanyourtv phone remote".getBytes(StandardCharsets.UTF_8)))));
        SimpleDateFormat utc = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.ROOT);
        utc.setTimeZone(TimeZone.getTimeZone("UTC"));
        long now = System.currentTimeMillis();
        byte[] validity = der(0x30, der(0x17, utc.format(new Date(now - 86_400_000L)).getBytes(StandardCharsets.US_ASCII)),
                der(0x17, "491231235959Z".getBytes(StandardCharsets.US_ASCII)));
        byte[] serial = der(0x02, new BigInteger(63, new SecureRandom()).add(BigInteger.ONE).toByteArray());
        byte[] tbs = der(0x30, new byte[] {(byte) 0xA0, 0x03, 0x02, 0x01, 0x02}, serial, sha256WithRsa, name, validity,
                name, pair.getPublic().getEncoded());
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(tbs);
        byte[] signature = signer.sign();
        byte[] bits = new byte[signature.length + 1];
        System.arraycopy(signature, 0, bits, 1, signature.length);
        return der(0x30, tbs, sha256WithRsa, der(0x03, bits));
    }

    private static byte[] der(int tag, byte[]... parts) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (byte[] p : parts) body.write(p, 0, p.length);
        int length = body.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (length < 0x80) {
            out.write(length);
        } else {
            byte[] l = unsigned(BigInteger.valueOf(length));
            out.write(0x80 | l.length);
            out.write(l, 0, l.length);
        }
        byte[] b = body.toByteArray();
        out.write(b, 0, b.length);
        return out.toByteArray();
    }

    private final class Identity implements X509KeyManager {
        @Override public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) { return "me"; }
        @Override public X509Certificate[] getCertificateChain(String alias) { return new X509Certificate[] {cert}; }
        @Override public PrivateKey getPrivateKey(String alias) { return keys.getPrivate(); }
        @Override public String[] getClientAliases(String keyType, Principal[] issuers) { return new String[] {"me"}; }
        @Override public String[] getServerAliases(String keyType, Principal[] issuers) { return null; }
        @Override public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) { return null; }
    }

    // The service's certificate is self-signed; pairing checks it by its key.
    @SuppressLint({"TrustAllX509TrustManager", "CustomX509TrustManager"})
    private static final class AnyServer implements X509TrustManager {
        @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
        @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }
}
