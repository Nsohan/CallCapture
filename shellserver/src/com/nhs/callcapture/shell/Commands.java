package com.nhs.callcapture.shell;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Authenticated loopback protocol command dispatcher:
 * PING, STATUS, CONFIG, START, STOP, LIST, FETCH, DELETE, QUIT, SHUTDOWN.
 */
public final class Commands {

    public enum SessionAction {
        CONTINUE,
        CLOSE_CONNECTION,
        SHUTDOWN_DAEMON
    }

    private Commands() {
    }

    public static SessionAction handle(String line, OutputStream out, CallWatch watch) throws IOException {
        String trimmed = line == null ? "" : line.trim();
        if (trimmed.isEmpty()) {
            writeLine(out, "ERR empty_command");
            return SessionAction.CONTINUE;
        }

        String[] parts = trimmed.split("\\s+");
        String cmd = parts[0].toUpperCase(java.util.Locale.ROOT);

        switch (cmd) {
            case "PING": {
                writeLine(out, watch.buildPingLine());
                return SessionAction.CONTINUE;
            }
            case "STATUS": {
                CallStates s = watch.getStates();
                long durSec = s.recording && s.activeRecordingStartMs > 0
                        ? Math.max(0L, (System.currentTimeMillis() - s.activeRecordingStartMs) / 1000L)
                        : 0L;
                writeLine(out, "OK"
                        + " state=" + s.callState.name()
                        + " tel=" + CallStates.formatTelephonyState(s.telephonyState)
                        + " audioMode=" + s.audioMode
                        + " managed=" + s.managedCall
                        + " autoEnabled=" + s.autoEnabled
                        + " recording=" + s.recording
                        + " activeId=" + (s.activeRecordingId.isEmpty() ? "none" : s.activeRecordingId)
                        + " recMode=" + (s.activeRecordingMode.isEmpty() ? "none" : s.activeRecordingMode)
                        + " pkg=" + (s.activeRecordingPkg.isEmpty() ? "none" : percentEncode(s.activeRecordingPkg))
                        + " duration=" + durSec);
                return SessionAction.CONTINUE;
            }
            case "CONFIG": {
                Boolean autoEnabled = null;
                AudioEncoder.Format fmt = null;
                Boolean dropSilent = null;
                Set<String> pkgs = null;
                String appComponent = null;
                String launchToken = null;

                for (int i = 1; i < parts.length; i++) {
                    int eq = parts[i].indexOf('=');
                    if (eq <= 0) continue;
                    String k = parts[i].substring(0, eq);
                    String v = percentDecode(parts[i].substring(eq + 1));
                    switch (k) {
                        case "enabled":
                            autoEnabled = Boolean.parseBoolean(v);
                            break;
                        case "format":
                            fmt = AudioEncoder.Format.parse(v);
                            break;
                        case "dropSilent":
                            dropSilent = Boolean.parseBoolean(v);
                            break;
                        case "packages":
                            pkgs = new LinkedHashSet<>();
                            for (String p : v.split(",")) {
                                String tp = p.trim();
                                if (!tp.isEmpty()) pkgs.add(tp);
                            }
                            break;
                        case "appComponent":
                            appComponent = v;
                            break;
                        case "launchToken":
                            launchToken = v;
                            break;
                    }
                }
                watch.configure(autoEnabled, fmt, dropSilent, pkgs, appComponent, launchToken);
                writeLine(out, "OK");
                return SessionAction.CONTINUE;
            }
            case "START": {
                String mode = parts.length >= 2 ? parts[1] : "auto";
                String pkg = parts.length >= 3 ? percentDecode(parts[2]) : "";
                try {
                    String id = watch.startManualRecording(mode, pkg);
                    writeLine(out, "OK id=" + id);
                } catch (Throwable t) {
                    writeLine(out, "ERR " + percentEncode(t.getMessage() == null ? "start_failed" : t.getMessage()));
                }
                return SessionAction.CONTINUE;
            }
            case "STOP": {
                CallStates.RecordingInfo info = watch.stopActiveRecording("client_stop");
                if (info == null) {
                    writeLine(out, "ERR not_recording");
                } else {
                    writeLine(out, "OK id=" + info.id
                            + " duration=" + (info.durationMs / 1000L)
                            + " size=" + info.sizeBytes
                            + " peak=" + info.peak);
                }
                return SessionAction.CONTINUE;
            }
            case "LIST": {
                List<CallStates.RecordingInfo> list = watch.listRecordings();
                writeLine(out, "OK " + list.size());
                for (CallStates.RecordingInfo r : list) {
                    writeLine(out, r.id + "|" + r.mode + "|" + percentEncode(r.pkg) + "|"
                            + r.format + "|" + r.sizeBytes + "|" + r.durationMs + "|" + r.createdAtMs);
                }
                return SessionAction.CONTINUE;
            }
            case "FETCH": {
                if (parts.length < 2) {
                    writeLine(out, "ERR missing_id");
                    return SessionAction.CONTINUE;
                }
                String id = parts[1];
                File file = watch.getRecordingFile(id);
                if (file == null || !file.exists()) {
                    writeLine(out, "ERR not_found");
                    return SessionAction.CONTINUE;
                }
                long len = file.length();
                writeLine(out, "OK " + len);
                byte[] buf = new byte[16384];
                try (BufferedInputStream bis = new BufferedInputStream(new FileInputStream(file))) {
                    int n;
                    long remaining = len;
                    while (remaining > 0 && (n = bis.read(buf, 0, (int) Math.min(buf.length, remaining))) > 0) {
                        out.write(buf, 0, n);
                        remaining -= n;
                    }
                }
                out.flush();
                return SessionAction.CONTINUE;
            }
            case "DELETE": {
                if (parts.length < 2) {
                    writeLine(out, "ERR missing_id");
                    return SessionAction.CONTINUE;
                }
                boolean ok = watch.deleteRecording(parts[1]);
                writeLine(out, ok ? "OK" : "ERR not_found");
                return SessionAction.CONTINUE;
            }
            case "QUIT": {
                writeLine(out, "OK bye");
                return SessionAction.CLOSE_CONNECTION;
            }
            case "SHUTDOWN": {
                writeLine(out, "OK shutting_down");
                return SessionAction.SHUTDOWN_DAEMON;
            }
            default: {
                writeLine(out, "ERR unknown_command");
                return SessionAction.CONTINUE;
            }
        }
    }

    public static void writeLine(OutputStream out, String line) throws IOException {
        if (!(out instanceof BufferedOutputStream)) {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } else {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    public static String percentEncode(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' || c <= ' ' || c == '=') {
                sb.append('%');
                String hex = Integer.toHexString(c & 0xFF).toUpperCase(java.util.Locale.ROOT);
                if (hex.length() == 1) sb.append('0');
                sb.append(hex);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String percentDecode(String s) {
        if (s == null || s.indexOf('%') < 0) {
            return s == null ? "" : s;
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                try {
                    int code = Integer.parseInt(s.substring(i + 1, i + 3), 16);
                    sb.append((char) code);
                    i += 2;
                    continue;
                } catch (NumberFormatException ignored) {
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
