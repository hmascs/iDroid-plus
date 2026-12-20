// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * A read-only MCP server inside the app, on loopback only. It exposes the current
 * on-device logs, so a client does not have to export and attach a ZIP for every
 * App Store login attempt. It cannot write files, run commands, control the
 * screen, or inject text.
 */
final class LogMcpServer {
    private static final String TAG = "iDroidLogMcp";
    private static final int PORT = 8765;
    private static final int MAX_BODY = 1 << 20;
    private static final int MAX_LOG = 8 << 20;
    private static final int DEFAULT_CHARS = 30000;
    private static final String PROTOCOL = "2025-06-18";

    /*
     * Keep this list in step with LogShare.GUEST_LOGS. No ADI, APNs, account
     * database, signature request or credential file is readable here.
     */
    private static final String[][] LOGS = {
        {"store_console", "root/private/var/tmp/store_console.log"},
        {"akd_gsa_diag", "root/private/var/tmp/akd_gsa_diag.log"},
        {"anisetted", "root/private/var/tmp/idroid-anisetted.log"},
        {"sapd", "root/private/var/tmp/idroid-sapd.log"},
        {"idroid_appstore_tmp", "root/private/var/tmp/idroid-appstore.log"},
        {"idroid_account", "root/private/var/tmp/idroid-account.log"},
        {"idroid_store", "root/private/var/mobile/Library/Caches/com.apple.appstored/idroid-store.log"},
        {"idroid_appstore", "root/private/var/mobile/Library/Caches/com.apple.AppStore/idroid-appstore.log"},
        {"fpdec", "root/private/var/log/idroid-fpdec.log"},
        {"ikernel", "ikernel.log"},
        {"ikernel_previous", "ikernel.previous.log"},
        {"gpu_host", "gpu-host.log"},
        {"gpu_probe", "gpu-probe.log"},
        {"fwprep", "fwprep.log"},
        {"fwprep_job", "fwprep-job.log"},
        {"fwprep_registry", "fwprep-registry.log"},
    };

    private static LogMcpServer instance;
    private final Context context;
    private volatile boolean running;
    private volatile ServerSocket server;
    private Thread thread;

    private LogMcpServer(Context context) {
        this.context = context;
    }

    static synchronized void start(Context context) {
        if (instance != null) return;
        final LogMcpServer s = new LogMcpServer(context.getApplicationContext());
        instance = s;
        s.running = true;
        s.thread = new Thread(s::serve, "idroid-log-mcp");
        s.thread.setDaemon(true);
        s.thread.start();
    }

    static synchronized void stop() {
        LogMcpServer s = instance;
        instance = null;
        if (s != null) s.close();
    }

    private void close() {
        running = false;
        ServerSocket s = server;
        server = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void serve() {
        ServerSocket s = null;
        try {
            s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT));
            server = s;
            if (!running) return;
            Log.i(TAG, "read-only log MCP listening on 127.0.0.1:" + PORT + "/mcp");
            while (running) {
                final Socket socket = s.accept();
                Thread t = new Thread(() -> handle(socket), "idroid-log-mcp-conn");
                t.setDaemon(true);
                t.start();
            }
        } catch (IOException e) {
            if (running) Log.e(TAG, "cannot listen on loopback", e);
        } finally {
            if (s != null) {
                try {
                    s.close();
                } catch (IOException ignored) {
                }
            }
            synchronized (LogMcpServer.class) {
                if (instance == this) instance = null;
            }
        }
    }

    private void handle(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(15000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String request = readLine(in);
            if (request == null) return;
            String[] parts = request.split(" ");
            if (parts.length < 2) {
                respond(out, 400, "Bad Request", "text/plain", "bad request");
                return;
            }
            String method = parts[0];
            String target = parts[1];
            int length = 0;
            boolean chunked = false;
            String header;
            while ((header = readLine(in)) != null && !header.isEmpty()) {
                int colon = header.indexOf(':');
                if (colon < 0) continue;
                String name = header.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String value = header.substring(colon + 1).trim();
                if (name.equals("content-length")) {
                    try {
                        length = Integer.parseInt(value);
                    } catch (NumberFormatException e) {
                        respond(out, 400, "Bad Request", "text/plain", "bad content-length");
                        return;
                    }
                } else if (name.equals("transfer-encoding") && value.toLowerCase(Locale.ROOT).contains("chunked")) {
                    chunked = true;
                }
            }
            if (!target.equals("/mcp") && !target.startsWith("/mcp?")) {
                respond(out, 404, "Not Found", "text/plain", "not found");
                return;
            }
            if (method.equals("GET")) {
                respondWithHeaders(out, 405, "Method Not Allowed", "text/plain", "POST only", "Allow: POST, DELETE\r\n");
                return;
            }
            if (method.equals("DELETE")) {
                respond(out, 200, "OK", "text/plain", "");
                return;
            }
            if (!method.equals("POST")) {
                respondWithHeaders(out, 405, "Method Not Allowed", "text/plain", "POST only", "Allow: POST, DELETE\r\n");
                return;
            }
            if (!chunked && (length < 0 || length > MAX_BODY)) {
                respond(out, 413, "Payload Too Large", "text/plain", "request too large");
                return;
            }
            byte[] body = chunked ? readChunked(in) : readFixed(in, length);
            if (body == null) {
                respond(out, 400, "Bad Request", "text/plain", "bad body");
                return;
            }
            byte[] response = handleBody(body);
            if (response == null) respond(out, 202, "Accepted", null, null);
            else respondBytes(out, 200, "OK", "application/json; charset=utf-8", response);
        } catch (Exception e) {
            Log.w(TAG, "connection failed", e);
        }
    }

    private byte[] handleBody(byte[] body) throws JSONException, IOException {
        String text = new String(body, StandardCharsets.UTF_8).trim();
        if (text.startsWith("[")) {
            JSONArray requests = new JSONArray(text);
            JSONArray responses = new JSONArray();
            for (int i = 0; i < requests.length(); i++) {
                JSONObject message = requests.optJSONObject(i);
                if (message == null) continue;
                JSONObject response = dispatch(message);
                if (response != null) responses.put(response);
            }
            return responses.length() == 0 ? null : responses.toString().getBytes(StandardCharsets.UTF_8);
        }
        JSONObject message = new JSONObject(text);
        JSONObject response = dispatch(message);
        return response == null ? null : response.toString().getBytes(StandardCharsets.UTF_8);
    }

    private JSONObject dispatch(JSONObject message) throws JSONException, IOException {
        boolean hasId = message.has("id");
        Object id = hasId ? message.get("id") : null;
        String method = message.optString("method", "");
        if (!hasId) return null;  // notifications have no response
        JSONObject response = new JSONObject();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        try {
            if (method.equals("initialize")) {
                response.put("result", initializeResult());
            } else if (method.equals("ping")) {
                response.put("result", new JSONObject());
            } else if (method.equals("tools/list")) {
                response.put("result", toolsList());
            } else if (method.equals("tools/call")) {
                response.put("result", callTool(message.optJSONObject("params")));
            } else {
                response.put("error", rpcError(-32601, "method not found: " + method));
            }
        } catch (Exception e) {
            response.put("result", toolError("error: " + e.getMessage()));
        }
        return response;
    }

    private JSONObject initializeResult() throws JSONException {
        JSONObject result = new JSONObject();
        result.put("protocolVersion", PROTOCOL);
        JSONObject capabilities = new JSONObject();
        capabilities.put("tools", new JSONObject());
        result.put("capabilities", capabilities);
        JSONObject info = new JSONObject();
        info.put("name", "idroid-log-mcp");
        info.put("version", "1.0.0");
        result.put("serverInfo", info);
        result.put("instructions",
                "Read-only access to the current iDroid logs on this device. Call list_logs, "
                        + "then read_log with an allowlisted entry; grep and tail keep output bounded.");
        return result;
    }

    private JSONObject toolsList() throws JSONException {
        JSONArray tools = new JSONArray();
        JSONObject list = new JSONObject();
        list.put("name", "list_logs");
        list.put("description", "List the current iDroid logs on this device with size and modification time. Read-only; no export is needed.");
        list.put("inputSchema", new JSONObject().put("type", "object").put("properties", new JSONObject()));
        tools.put(list);

        JSONObject read = new JSONObject();
        read.put("name", "read_log");
        read.put("description", "Read one allowlisted on-device iDroid log. Supports grep and tail; never writes, runs commands, or reads ADI/APNs/credential/signature files.");
        JSONObject props = new JSONObject();
        props.put("entry", new JSONObject().put("type", "string")
                .put("description", "Log alias, e.g. store_console, akd_gsa_diag, ikernel, idroid_appstore."));
        props.put("grep", new JSONObject().put("type", "string")
                .put("description", "Optional Java regular expression; only matching lines."));
        props.put("tail_lines", new JSONObject().put("type", "integer")
                .put("minimum", 0).put("maximum", 100000).put("default", 200)
                .put("description", "Keep only the last N matching lines; 0 means all (bounded)."));
        props.put("max_chars", new JSONObject().put("type", "integer")
                .put("minimum", 1000).put("maximum", 100000).put("default", DEFAULT_CHARS));
        read.put("inputSchema", new JSONObject().put("type", "object")
                .put("properties", props)
                .put("required", new JSONArray().put("entry")));
        tools.put(read);
        return new JSONObject().put("tools", tools);
    }

    private JSONObject callTool(JSONObject params) throws JSONException, IOException {
        if (params == null) return toolError("missing params");
        String name = params.optString("name", "");
        JSONObject args = params.optJSONObject("arguments");
        if (args == null) args = new JSONObject();
        if (name.equals("list_logs")) return infoResult(listLogs());
        if (name.equals("read_log")) return infoResult(readLog(args));
        return toolError("unknown tool: " + name);
    }

    private JSONObject infoResult(String text) throws JSONException {
        JSONArray content = new JSONArray();
        content.put(new JSONObject().put("type", "text").put("text", text));
        return new JSONObject().put("content", content).put("isError", false);
    }

    private JSONObject toolError(String text) throws JSONException {
        JSONArray content = new JSONArray();
        content.put(new JSONObject().put("type", "text").put("text", text));
        return new JSONObject().put("content", content).put("isError", true);
    }

    private String listLogs() {
        File home = Kernel.home(context);
        StringBuilder out = new StringBuilder();
        SimpleDateFormat time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        for (String[] log : LOGS) {
            File file = new File(home, log[1]);
            out.append(log[0]).append(": ");
            if (file.isFile()) {
                out.append("size=").append(file.length())
                        .append(" mtime=").append(time.format(new Date(file.lastModified())))
                        .append(" path=").append(file.getAbsolutePath());
            } else {
                out.append("missing");
            }
            out.append('\n');
        }
        return out.toString();
    }

    private String readLog(JSONObject args) throws JSONException, IOException {
        String entry = args.optString("entry", args.optString("name", ""));
        if (entry.isEmpty()) throw new IOException("entry is required");
        String[] log = resolve(entry);
        if (log == null) throw new IOException("entry is not an allowlisted iDroid log: " + entry);
        File file = new File(Kernel.home(context), log[1]);
        if (!file.isFile()) throw new IOException("log is missing: " + log[0]);
        int tail = clamp(args.optInt("tail_lines", 200), 0, 100000);
        int maxChars = clamp(args.optInt("max_chars", DEFAULT_CHARS), 1000, 100000);
        String grep = args.has("grep") ? args.optString("grep", "") : "";
        String text = new String(readTail(file), StandardCharsets.UTF_8);
        if (!grep.isEmpty()) {
            Pattern pattern;
            try {
                pattern = Pattern.compile(grep);
            } catch (PatternSyntaxException e) {
                throw new IOException("invalid grep regex: " + e.getMessage());
            }
            List<String> matched = new ArrayList<>();
            for (String line : text.split("\n", -1)) {
                if (pattern.matcher(line).find()) matched.add(line);
            }
            text = join(matched);
        }
        if (tail > 0) {
            String[] lines = text.split("\n", -1);
            int start = Math.max(0, lines.length - tail);
            text = join(Arrays.asList(lines).subList(start, lines.length));
        }
        if (text.length() > maxChars) {
            text = "... [truncated] ...\n" + text.substring(text.length() - maxChars);
        }
        SimpleDateFormat time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        return "log: " + log[0] + "\nfile: " + file.getAbsolutePath()
                + "\nsize: " + file.length() + "\nmtime: " + time.format(new Date(file.lastModified()))
                + "\n---\n" + text;
    }

    private static String[] resolve(String entry) {
        String name = entry.trim().toLowerCase(Locale.ROOT);
        if (name.endsWith(".log")) name = name.substring(0, name.length() - 4);
        String base = name.contains("/") ? name.substring(name.lastIndexOf('/') + 1) : name;
        for (String[] log : LOGS) {
            if (log[0].equals(name)) return log;
            String file = log[1].substring(log[1].lastIndexOf('/') + 1);
            if (file.equals(name + ".log") || file.equals(base + ".log")) return log;
        }
        return null;
    }

    private static byte[] readTail(File file) throws IOException {
        long length = file.length();
        long start = Math.max(0, length - MAX_LOG);
        int size = (int) (length - start);
        byte[] data = new byte[size];
        try (RandomAccessFile r = new RandomAccessFile(file, "r")) {
            r.seek(start);
            int off = 0;
            while (off < size) {
                int n = r.read(data, off, size - off);
                if (n < 0) break;
                off += n;
            }
            if (off != size) data = Arrays.copyOf(data, off);
        }
        return data;
    }

    private static String join(List<String> lines) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) out.append('\n');
            out.append(lines.get(i));
        }
        return out.toString();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(value, max));
    }

    private static JSONObject rpcError(int code, String message) throws JSONException {
        return new JSONObject().put("code", code).put("message", message);
    }

    private static byte[] readFixed(InputStream in, int length) throws IOException {
        if (length == 0) return new byte[0];
        byte[] data = new byte[length];
        int off = 0;
        while (off < length) {
            int n = in.read(data, off, length - off);
            if (n < 0) return null;
            off += n;
        }
        return data;
    }

    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String line = readLine(in);
            if (line == null) return null;
            int semi = line.indexOf(';');
            if (semi >= 0) line = line.substring(0, semi);
            int size;
            try {
                size = Integer.parseInt(line.trim(), 16);
            } catch (NumberFormatException e) {
                return null;
            }
            if (size == 0) {
                while (true) {
                    String trailer = readLine(in);
                    if (trailer == null || trailer.isEmpty()) return out.toByteArray();
                }
            }
            if (out.size() + size > MAX_BODY) return null;
            byte[] data = readFixed(in, size);
            if (data == null) return null;
            out.write(data);
            readLine(in);  // CRLF after the chunk
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int count = 0;
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                byte[] bytes = line.toByteArray();
                int n = bytes.length;
                if (n > 0 && bytes[n - 1] == '\r') n--;
                return new String(bytes, 0, n, StandardCharsets.UTF_8);
            }
            if (b != '\r') {
                if (++count > 8192) return null;
                line.write(b);
            }
        }
        return line.size() == 0 ? null : forLine(line);
    }

    private static String forLine(ByteArrayOutputStream line) {
        return new String(line.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void respond(OutputStream out, int code, String reason, String type, String body)
            throws IOException {
        respondWithHeaders(out, code, reason, type, body, null);
    }

    private static void respondWithHeaders(OutputStream out, int code, String reason, String type,
                                            String body, String headers) throws IOException {
        byte[] bytes = body == null ? null : body.getBytes(StandardCharsets.UTF_8);
        respondBytesWithHeaders(out, code, reason, type, bytes, headers);
    }

    private static void respondBytes(OutputStream out, int code, String reason, String type,
                                     byte[] bytes) throws IOException {
        respondBytesWithHeaders(out, code, reason, type, bytes, null);
    }

    private static void respondBytesWithHeaders(OutputStream out, int code, String reason, String type,
                                                byte[] bytes, String headers) throws IOException {
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        if (type != null) head.append("Content-Type: ").append(type).append("\r\n");
        head.append("Content-Length: ").append(bytes == null ? 0 : bytes.length).append("\r\n");
        head.append("Cache-Control: no-store\r\n");
        head.append("Connection: close\r\n");
        if (headers != null) head.append(headers);
        head.append("\r\n");
        out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
        if (bytes != null && bytes.length > 0) out.write(bytes);
        out.flush();
    }
}
