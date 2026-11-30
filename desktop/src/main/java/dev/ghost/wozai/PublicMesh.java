package dev.ghost.wozai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.ghost.nearbyim.core.TextLimits;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.SwingUtilities;

/** One app-owned native Mesh engine. Only replay metadata and the public identity reach disk. */
final class PublicMesh implements AutoCloseable {
    record Message(String id, String body, String nickname, boolean own, String status, long time) {
        Message withStatus(String next) { return new Message(id, body, nickname, own, next, time); }
    }
    record Snapshot(boolean starting, boolean running, int neighbors, List<Message> messages) { }
    private record Send(String body, String nickname, CompletableFuture<Boolean> result) { }

    private final Map<String, Message> messages = new LinkedHashMap<>();
    private final Set<String> neighbors = new HashSet<>();
    private final Map<String, Send> requests = new HashMap<>();
    private final AtomicBoolean updatePending = new AtomicBoolean();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(task -> daemon(task, "nearby-mesh-writer"));
    private final Runnable changed;
    private final Path state;
    private Process process;
    private BufferedWriter input;
    private boolean starting, running, closed;

    PublicMesh(Path state, Runnable changed) { this.state = state; this.changed = changed; }

    void start() {
        synchronized (this) {
            if (closed || starting || process != null) return;
            starting = true;
        }
        daemon(this::run, "nearby-mesh-core").start();
        notifyChanged();
    }

    private void run() {
        Process child = null;
        try {
            String override = System.getProperty("wozai.meshCore");
            Path binary = override == null
                    ? Path.of(System.getProperty("wozai.installDir", "."), "lib", "app", "mesh-lab")
                    : Path.of(override);
            child = new ProcessBuilder(binary.toAbsolutePath().toString(), "run",
                    "--state", state.toString(), "--listen", "0.0.0.0:0", "--discover", "--relay")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            synchronized (this) {
                if (closed) return;
                process = child;
                input = child.outputWriter(StandardCharsets.UTF_8);
            }
            try (var output = child.inputReader(StandardCharsets.UTF_8)) {
                for (String line; (line = output.readLine()) != null;) apply(JsonParser.parseString(line).getAsJsonObject());
            }
        } catch (IOException | RuntimeException unavailable) {
            // The private client continues working if the public engine cannot start.
        } finally {
            stop(child);
            synchronized (this) {
                starting = running = false;
                process = null; input = null; neighbors.clear();
                requests.values().forEach(request -> request.result().complete(false));
                requests.clear();
                messages.replaceAll((id, message) -> message.status().equals("meshQueued")
                        ? message.withStatus("meshStopped") : message);
            }
            notifyChanged();
        }
    }

    synchronized boolean running() { return running; }

    synchronized Snapshot snapshot() {
        return new Snapshot(starting, running, neighbors.size(), List.copyOf(messages.values()));
    }

    static int bodyLimit(String nickname) {
        // Use the same bounded signature header as the Rust engine and Android Next.
        int bytes = TextLimits.utf8Bytes(nickname);
        boolean valid = !nickname.isBlank() && bytes >= 0 && bytes <= 128
                && nickname.codePointCount(0, nickname.length()) <= 32
                && nickname.codePoints().noneMatch(c -> Character.isISOControl(c) || c == 0x061c
                        || c == 0x200e || c == 0x200f || (c >= 0x2028 && c <= 0x202e)
                        || (c >= 0x2066 && c <= 0x2069));
        return valid ? 2048 - "[WoZai Mesh] \n".length() - bytes : 2048;
    }

    static boolean canSend(String text, String nickname) {
        int bytes = TextLimits.utf8Bytes(text);
        return !text.isBlank() && bytes > 0 && bytes <= bodyLimit(nickname);
    }

    synchronized CompletableFuture<Boolean> send(String text, String nickname) {
        if (!running || requests.size() >= 4 || !canSend(text, nickname))
            return CompletableFuture.completedFuture(false);
        var result = new CompletableFuture<Boolean>();
        String id = UUID.randomUUID().toString();
        requests.put(id, new Send(text, nickname, result));
        JsonObject command = new JsonObject();
        command.addProperty("cmd", "send"); command.addProperty("text", text);
        command.addProperty("nickname", nickname); command.addProperty("ttl", 60); command.addProperty("hops", 4);
        command.addProperty("request", id);
        BufferedWriter target = input;
        writer.execute(() -> {
            try { target.write(command.toString()); target.newLine(); target.flush(); }
            catch (IOException error) { result.complete(false); }
        });
        return result.completeOnTimeout(false, 5, TimeUnit.SECONDS).whenComplete((ok, error) -> {
            synchronized (this) { requests.remove(id); }
        });
    }

    private synchronized void apply(JsonObject value) {
        if (closed) return;
        String id = string(value, "id");
        switch (string(value, "event")) {
            case "ready" -> { starting = false; running = true; }
            case "neighbor_up" -> neighbors.add(string(value, "peer"));
            case "neighbor_down" -> neighbors.remove(string(value, "peer"));
            case "queued" -> {
                Send request = requests.remove(string(value, "request"));
                if (request != null) {
                    add(id, request.body(), request.nickname(), true, "meshQueued");
                    request.result().complete(true);
                }
            }
            case "message" -> {
                String nickname = string(value, "nickname");
                if (nickname.isEmpty()) nickname = value.getAsJsonArray("path").get(0).getAsString().substring(0, 8);
                add(id, string(value, "text"), nickname, false, "meshReceived");
            }
            case "handed" -> transition(id, "meshHanded");
            case "expired" -> transition(id, "meshExpired");
            case "error" -> {
                Send request = requests.remove(string(value, "request"));
                if (request != null) request.result().complete(false);
            }
            default -> { return; }
        }
        notifyChanged();
    }

    private void add(String id, String text, String name, boolean own, String status) {
        messages.putIfAbsent(id, new Message(id, text, name, own, status, System.currentTimeMillis()));
        while (messages.size() > 200) messages.remove(messages.keySet().iterator().next());
    }
    private void transition(String id, String next) {
        messages.computeIfPresent(id, (key, old) -> old.own() && !old.status().equals("meshExpired") ? old.withStatus(next) : old);
    }
    private void notifyChanged() {
        if (updatePending.compareAndSet(false, true)) SwingUtilities.invokeLater(() -> {
            updatePending.set(false);
            changed.run();
        });
    }
    private static String string(JsonObject object, String field) {
        var value = object.get(field);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }
    private static Thread daemon(Runnable task, String name) {
        Thread thread = new Thread(task, name); thread.setDaemon(true); return thread;
    }
    private static void stop(Process child) {
        if (child == null) return;
        try {
            child.getOutputStream().close();
            if (!child.waitFor(2, TimeUnit.SECONDS)) {
                child.descendants().forEach(ProcessHandle::destroyForcibly);
                child.destroyForcibly();
            }
        } catch (IOException ignored) { child.destroy(); }
        catch (InterruptedException interrupted) { child.destroy(); Thread.currentThread().interrupt(); }
    }
    @Override public void close() {
        Process child;
        synchronized (this) { closed = true; child = process; }
        writer.shutdownNow();
        stop(child);
    }
}
