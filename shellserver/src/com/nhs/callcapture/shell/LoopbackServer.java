package com.nhs.callcapture.shell;

import android.net.ConnectivityManager;
import android.os.Process;
import android.system.OsConstants;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 127.0.0.1 loopback server with:
 * - ServerSocket backlog 8 & BindException retries
 * - Peer UID verification via /proc/net/tcp (with ConnectivityManager fallback)
 * - Mutual HMAC-SHA256 challenge-response handshake using CALLCAPTURE_TOKEN
 */
public final class LoopbackServer {

    public static final int DEFAULT_PORT = 47832;
    public static final String APP_PACKAGE = "com.nhs.callcapture";

    private static final int BACKLOG = 8;
    private static final int BIND_RETRIES = 5;
    private static final int SOCKET_TIMEOUT_MS = 30_000;

    private final int preferredPort;
    private final boolean strictPort;
    private final byte[] sharedSecret;
    private final CallWatch watch;
    private final File portFile;
    private final SecureRandom random = new SecureRandom();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private ServerSocket serverSocket;
    private ExecutorService clientPool;

    public LoopbackServer(int preferredPort, boolean strictPort, String token, CallWatch watch, File portFile) {
        if (token == null || token.trim().isEmpty()) {
            throw new IllegalArgumentException("CALLCAPTURE_TOKEN must not be empty");
        }
        this.preferredPort = preferredPort;
        this.strictPort = strictPort;
        this.sharedSecret = token.trim().getBytes(StandardCharsets.UTF_8);
        this.watch = watch;
        this.portFile = portFile;
    }

    public int start() throws IOException {
        serverSocket = bindWithRetries();
        int boundPort = serverSocket.getLocalPort();
        writePortFile(boundPort);
        running.set(true);
        clientPool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "callcapture-client");
            t.setDaemon(true);
            return t;
        });
        System.out.println("[LoopbackServer] Listening on 127.0.0.1:" + boundPort);
        return boundPort;
    }

    public void acceptLoop() {
        while (running.get()) {
            try {
                Socket client = serverSocket.accept();
                clientPool.execute(() -> handleClient(client));
            } catch (IOException e) {
                if (running.get()) {
                    System.err.println("[LoopbackServer] accept error: " + e.getMessage());
                }
            }
        }
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        if (clientPool != null) {
            clientPool.shutdownNow();
        }
        if (portFile != null) {
            portFile.delete();
        }
    }

    private ServerSocket bindWithRetries() throws IOException {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        int maxPortOffset = strictPort ? 0 : 8;

        for (int offset = 0; offset <= maxPortOffset; offset++) {
            int candidate = preferredPort + offset;
            for (int attempt = 0; attempt < BIND_RETRIES; attempt++) {
                ServerSocket ss = null;
                try {
                    ss = new ServerSocket();
                    ss.setReuseAddress(true);
                    ss.bind(new InetSocketAddress(loopback, candidate), BACKLOG);
                    return ss;
                } catch (BindException e) {
                    if (ss != null) {
                        try {
                            ss.close();
                        } catch (IOException ignored) {
                        }
                    }
                    if (attempt + 1 < BIND_RETRIES) {
                        try {
                            Thread.sleep(250L);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw e;
                        }
                    }
                }
            }
        }
        throw new BindException("Unable to bind 127.0.0.1 starting at port " + preferredPort);
    }

    private void writePortFile(int port) {
        if (portFile == null) {
            return;
        }
        try {
            File parent = portFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            try (FileWriter fw = new FileWriter(portFile, false)) {
                fw.write(String.valueOf(port));
            }
        } catch (IOException e) {
            System.err.println("[LoopbackServer] Failed writing portfile: " + e.getMessage());
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(SOCKET_TIMEOUT_MS);
            if (!s.getInetAddress().isLoopbackAddress()) {
                System.err.println("[LoopbackServer] Rejected non-loopback peer: " + s.getInetAddress());
                return;
            }
            int peerUid = resolvePeerUid(s);
            if (!isAllowedUid(peerUid)) {
                System.err.println("[LoopbackServer] Rejected unauthorized peer UID=" + peerUid);
                return;
            }

            InputStream in = s.getInputStream();
            OutputStream out = new BufferedOutputStream(s.getOutputStream());

            // Mutual HMAC-SHA256 handshake
            String serverNonce = randomHex(16);
            Commands.writeLine(out, "HELLO 1 " + serverNonce);

            String authLine = readLineUtf8(in);
            if (authLine == null) {
                return;
            }
            String[] authParts = authLine.trim().split("\\s+");
            if (authParts.length != 3 || !"AUTH".equals(authParts[0])) {
                Commands.writeLine(out, "ERR expected_auth");
                return;
            }
            String clientNonce = authParts[1];
            String clientMacHex = authParts[2].toLowerCase(Locale.ROOT);
            if (clientNonce.length() < 16 || clientNonce.length() > 128) {
                Commands.writeLine(out, "ERR bad_nonce");
                return;
            }
            byte[] expectedClientMac = hmacSha256("CLIENT|" + serverNonce + "|" + clientNonce);
            byte[] providedClientMac = hexToBytes(clientMacHex);
            if (providedClientMac == null || !MessageDigest.isEqual(expectedClientMac, providedClientMac)) {
                Commands.writeLine(out, "ERR auth_failed");
                return;
            }

            String serverMacHex = bytesToHex(hmacSha256("SERVER|" + clientNonce + "|" + serverNonce));
            Commands.writeLine(out, "OK " + serverMacHex);

            // Authenticated command loop
            String line;
            while (running.get() && (line = readLineUtf8(in)) != null) {
                Commands.SessionAction action = Commands.handle(line, out, watch);
                if (action == Commands.SessionAction.CLOSE_CONNECTION) {
                    break;
                }
                if (action == Commands.SessionAction.SHUTDOWN_DAEMON) {
                    watch.stop();
                    stop();
                    break;
                }
            }
        } catch (Throwable t) {
            if (running.get()) {
                System.err.println("[LoopbackServer] Client session error: " + t.getMessage());
            }
        }
    }

    private boolean isAllowedUid(int uid) {
        if (uid == 0 || uid == Process.SHELL_UID || uid == Process.myUid()) {
            return true;
        }
        int appUid = FakeContext.getPackageUid(APP_PACKAGE);
        if (appUid > 0 && uid == appUid) {
            return true;
        }
        return false;
    }

    private int resolvePeerUid(Socket socket) {
        int clientPort = socket.getPort();
        int serverPort = socket.getLocalPort();

        Integer procUid = lookupProcNetTcp("/proc/net/tcp", "0100007F", clientPort, serverPort);
        if (procUid != null) {
            return procUid;
        }
        Integer proc6Uid = lookupProcNetTcp("/proc/net/tcp6", "0000000000000000FFFF00000100007F", clientPort, serverPort);
        if (proc6Uid != null) {
            return proc6Uid;
        }
        proc6Uid = lookupProcNetTcp("/proc/net/tcp6", "00000000000000000000000001000000", clientPort, serverPort);
        if (proc6Uid != null) {
            return proc6Uid;
        }

        try {
            ConnectivityManager cm = FakeContext.get().getConnectivityManager();
            if (cm != null) {
                InetSocketAddress localClient = new InetSocketAddress(socket.getInetAddress(), clientPort);
                InetSocketAddress remoteServer = new InetSocketAddress(socket.getLocalAddress(), serverPort);
                return cm.getConnectionOwnerUid(OsConstants.IPPROTO_TCP, localClient, remoteServer);
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static Integer lookupProcNetTcp(String path, String loopbackHex, int clientPort, int serverPort) {
        String expectedLocal = String.format(Locale.US, "%s:%04X", loopbackHex, clientPort);
        String expectedRemote = String.format(Locale.US, "%s:%04X", loopbackHex, serverPort);
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line = br.readLine(); // header
            while ((line = br.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                String[] cols = trimmed.split("\\s+");
                if (cols.length < 8) continue;
                if (expectedLocal.equalsIgnoreCase(cols[1]) && expectedRemote.equalsIgnoreCase(cols[2])) {
                    return Integer.parseInt(cols[7]);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String readLineUtf8(InputStream in) throws IOException {
        byte[] buf = new byte[256];
        int len = 0;
        while (true) {
            int b = in.read();
            if (b < 0) {
                return len == 0 ? null : new String(buf, 0, len, StandardCharsets.UTF_8);
            }
            if (b == '\n') {
                return new String(buf, 0, len, StandardCharsets.UTF_8);
            }
            if (b == '\r') {
                continue;
            }
            if (len == buf.length) {
                if (len >= 65536) {
                    throw new IOException("Line too long");
                }
                byte[] next = new byte[buf.length * 2];
                System.arraycopy(buf, 0, next, 0, len);
                buf = next;
            }
            buf[len++] = (byte) b;
        }
    }

    private byte[] hmacSha256(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(sharedSecret, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    private String randomHex(int byteCount) {
        byte[] bytes = new byte[byteCount];
        random.nextBytes(bytes);
        return bytesToHex(bytes);
    }

    private static String bytesToHex(byte[] bytes) {
        char[] hex = new char[bytes.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hex[i * 2] = digits[v >>> 4];
            hex[i * 2 + 1] = digits[v & 0x0F];
        }
        return new String(hex);
    }

    private static byte[] hexToBytes(String hex) {
        if (hex == null || (hex.length() & 1) != 0) {
            return null;
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
