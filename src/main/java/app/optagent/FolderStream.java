package app.optagent;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Folder access belongs to this Activity. Only metadata and temporary opaque
 * handles reach its local WebView. Android grants the external viewer one URI.
 */
public final class FolderStream {
    public static final int REQUEST = 0x5646;
    private static final String[] COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE};
    private final Activity activity;
    private final WebView web;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    // Only the main thread touches the picker queue and live request table.
    private final Map<String,Scan> live = new HashMap<>();
    private final ArrayDeque<Scan> queue = new ArrayDeque<>();
    private Scan picking;
    private volatile boolean closed;

    public FolderStream(Activity activity, WebView web) {
        this.activity = activity;
        this.web = web;
    }

    private static final class FileRef {
        final String document, mime;
        FileRef(String document, String mime) { this.document = document; this.mime = mime; }
    }
    private static final class Folder {
        final String document, prefix;
        Folder(String document, String prefix) { this.document = document; this.prefix = prefix; }
    }
    private static final class Scan {
        final String id, glob;
        final CancellationSignal signal = new CancellationSignal();
        final Map<String,FileRef> refs = new ConcurrentHashMap<>();
        // A tool folds one batch at a time into private state. Directory listings
        // keep their original streaming and per-file opening behavior.
        final Semaphore applied;
        final Semaphore slots = new Semaphore(3);
        volatile boolean stopped;
        Uri tree;
        Future<?> task;
        Scan(String id, String glob, boolean forTool) {
            this.id = id;
            this.glob = glob;
            this.applied = forTool ? new Semaphore(0) : null;
        }
    }

    @JavascriptInterface public void pickForTool(String id, String glob) {
        pick(id, glob, true);
    }

    @JavascriptInterface public void acknowledgeBatch(String id) {
        ui.post(() -> {
            Scan scan = live.get(id);
            if (scan != null && scan.applied != null) scan.applied.release();
        });
    }

    @JavascriptInterface public void pick(String id, String glob) {
        pick(id, glob, false);
    }

    private void pick(String id, String glob, boolean forTool) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,96}")) return;
        ui.post(() -> {
            if (closed) return;
            Scan old = live.remove(id);
            if (old != null) stop(old);
            if (glob == null || glob.isEmpty() || glob.length() > 256 || glob.startsWith("/")
                    || glob.indexOf('\\') >= 0 || glob.matches("(?s).*\\p{Cntrl}.*")) {
                send(id, "error", "Choose a relative file pattern up to 256 characters.", false);
                return;
            }
            Scan scan = new Scan(id, glob, forTool);
            live.put(id, scan);
            queue.addLast(scan);
            nextPicker();
        });
    }

    private void nextPicker() {
        while (!closed && picking == null && !queue.isEmpty()) {
            Scan next = queue.removeFirst();
            if (next.stopped) continue;
            picking = next;
            try {
                activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), REQUEST);
            } catch (RuntimeException unavailable) {
                picking = null;
                live.remove(next.id);
                send(next.id, "error", "Android could not open the folder picker.", false);
            }
        }
    }

    // Activity callbacks run on the main thread. A cancelled picker still owns
    // its pending result, so it can never grant a folder to the next request.
    public void result(int request, int result, Intent data) {
        if (closed || request != REQUEST || picking == null) return;
        Scan scan = picking;
        picking = null;
        try {
            if (scan.stopped) return;
            if (result != Activity.RESULT_OK) {
                live.remove(scan.id);
                send(scan.id, "cancelled", null, false);
                return;
            }
            Uri tree = data == null ? null : data.getData();
            if (tree == null || !"content".equals(tree.getScheme()) || tree.getAuthority() == null
                    || (data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) {
                throw new IllegalArgumentException();
            }
            String root = DocumentsContract.getTreeDocumentId(tree);
            if (root == null || root.isEmpty()) throw new IllegalArgumentException();
            scan.tree = tree;
            send(scan.id, "start", null, false);
            scan.task = workers.submit(() -> walk(scan, root));
        } catch (RuntimeException invalid) {
            live.remove(scan.id);
            send(scan.id, "error", "Choose a readable folder in Android Files.", false);
        } finally {
            nextPicker();
        }
    }

    @JavascriptInterface public void cancel(String id) {
        ui.post(() -> {
            Scan scan = live.remove(id);
            if (scan == null || closed) return;
            stop(scan);
            send(id, "cancelled", null, false);
        });
    }

    private void stop(Scan scan) {
        scan.stopped = true;
        queue.remove(scan);
        if (scan.task != null && scan.task.cancel(true)) {
            // A remote provider can block CancellationSignal.cancel() in Binder.
            new Thread(() -> {
                try { scan.signal.cancel(); } catch (RuntimeException ignored) {}
            }, "folder-cancel").start();
        }
        // Dropping the request releases the entire handle map without a
        // linear clear on the UI thread. Queued callbacks check its identity.
    }

    @JavascriptInterface public void open(String id, String key) {
        ui.post(() -> {
            if (closed || id == null || !id.matches("[A-Za-z0-9_-]{1,96}")) return;
            Scan scan = live.get(id);
            FileRef ref = scan == null || key == null ? null : scan.refs.get(key);
            if (ref == null) {
                send(id, "error", "Select the folder again to open this file.", true);
                return;
            }
            try {
                Uri file = DocumentsContract.buildDocumentUriUsingTree(scan.tree, ref.document);
                activity.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(file, ref.mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            } catch (RuntimeException unavailable) {
                send(id, "error", "No viewer could open this file. Check your access and installed apps.", true);
            }
        });
    }

    public void close() {
        if (closed) return;
        closed = true;
        queue.clear();
        for (Scan scan : live.values()) stop(scan);
        live.clear();
        picking = null;
        workers.shutdownNow();
    }

    // Glob metacharacters are only * and ?. Match a basename anywhere in the
    // tree, or the whole relative path if the pattern includes a slash.
    static boolean matches(String pattern, String name, String path) {
        String value = pattern.indexOf('/') < 0 ? name : path;
        int p = 0, i = 0, star = -1, retry = 0;
        while (i < value.length()) {
            int a = p == pattern.length() ? -1 : pattern.codePointAt(p);
            int b = value.codePointAt(i);
            if (a == '*') {
                star = ++p;
                retry = i;
            } else if (a == '?' || fold(a) == fold(b)) {
                p += Character.charCount(a);
                i += Character.charCount(b);
            } else if (star >= 0) {
                retry += Character.charCount(value.codePointAt(retry));
                i = retry;
                p = star;
            } else return false;
        }
        while (p < pattern.length() && pattern.charAt(p) == '*') p++;
        return p == pattern.length();
    }

    private static int fold(int cp) { return Character.toLowerCase(Character.toUpperCase(cp)); }

    private void walk(Scan scan, String root) {
        int skipped = 0;
        try {
            ContentResolver resolver = activity.getContentResolver();
            Set<String> seen = new HashSet<>();
            ArrayDeque<Folder> dirs = new ArrayDeque<>();
            seen.add(root);
            dirs.add(new Folder(root, ""));
            JSONArray batch = new JSONArray();
            long last = 0;
            int weight = 0;
            while (!dirs.isEmpty() && !scan.stopped) {
                Folder dir = dirs.removeFirst();
                try (Cursor c = resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(scan.tree, dir.document),
                        COLUMNS, null, null, null, scan.signal)) {
                    if (c == null) throw new IllegalStateException();
                    int doc = c.getColumnIndexOrThrow(COLUMNS[0]);
                    int label = c.getColumnIndexOrThrow(COLUMNS[1]);
                    int type = c.getColumnIndexOrThrow(COLUMNS[2]);
                    int size = c.getColumnIndex(COLUMNS[3]);
                    while (!scan.stopped && c.moveToNext()) {
                        String document = c.getString(doc), name = c.getString(label), mime = c.getString(type);
                        if (document == null || document.isEmpty() || name == null || name.isEmpty()) {
                            skipped++;
                            continue;
                        }
                        String path = dir.prefix + name;
                        if (Document.MIME_TYPE_DIR.equals(mime)) {
                            if (seen.add(document)) dirs.addLast(new Folder(document, path + "/"));
                            continue;
                        }
                        if (!matches(scan.glob, name, path)) continue;
                        if (mime == null || mime.isEmpty()) mime = "application/octet-stream";
                        long bytes = size < 0 || c.isNull(size) ? -1 : Math.max(-1, c.getLong(size));
                        JSONObject file = new JSONObject().put("name", name).put("path", path)
                                .put("size", bytes).put("mime", mime);
                        if (scan.applied == null) {
                            String key = UUID.randomUUID().toString();
                            scan.refs.put(key, new FileRef(document, mime));
                            file.put("key", key);
                        }
                        batch.put(file);
                        weight += name.length() + path.length() + mime.length() + 128;
                        long now = android.os.SystemClock.elapsedRealtime();
                        if (last == 0 || batch.length() >= 48 || weight >= 32768 || now - last >= 80) {
                            emit(scan, "batch", batch, skipped);
                            batch = new JSONArray();
                            last = now;
                            weight = 0;
                        }
                    }
                    Bundle extras = c.getExtras();
                    if (extras != null && (extras.getBoolean(DocumentsContract.EXTRA_LOADING, false)
                            || extras.containsKey(DocumentsContract.EXTRA_ERROR))) skipped++;
                } catch (RuntimeException denied) {
                    if (scan.stopped) return;
                    if (dir.document.equals(root)) throw denied;
                    skipped++;
                }
                if (batch.length() > 0) {
                    emit(scan, "batch", batch, skipped);
                    batch = new JSONArray();
                    weight = 0;
                }
            }
            if (!scan.stopped) emit(scan, "done", null, skipped);
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | JSONException | java.util.concurrent.TimeoutException unreadable) {
            ui.post(() -> {
                if (!closed && live.get(scan.id) == scan) {
                    live.remove(scan.id);
                    send(scan.id, "error", "Cannot list this folder. Check access or choose another folder.", false);
                }
            });
        }
    }

    // Bound the number of undelivered batches without limiting total results.
    private void emit(Scan scan, String type, JSONArray files, int skipped) throws JSONException, InterruptedException, java.util.concurrent.TimeoutException {
        if (scan.stopped) return;
        JSONObject event = new JSONObject().put("id", scan.id).put("type", type).put("skipped", skipped);
        if (files != null) event.put("files", files);
        String js = script(event);
        scan.slots.acquire();
        ui.post(() -> {
            if (closed || live.get(scan.id) != scan) {
                scan.slots.release();
                return;
            }
            try { web.evaluateJavascript(js, ignored -> scan.slots.release()); }
            catch (RuntimeException destroyed) { scan.slots.release(); }
        });
        if (scan.applied != null && files != null && !scan.applied.tryAcquire(45, TimeUnit.SECONDS)) {
            throw new java.util.concurrent.TimeoutException("Folder scan stopped responding.");
        }
    }

    private void send(String id, String type, String message, boolean opening) {
        try {
            JSONObject event = new JSONObject().put("id", id).put("type", type);
            if (message != null) event.put("message", message);
            if (opening) event.put("opening", true);
            web.evaluateJavascript(script(event), null);
        } catch (JSONException | RuntimeException ignored) {}
    }

    private static String script(JSONObject event) {
        return "window.dispatchEvent(new CustomEvent('folder-result',{detail:JSON.parse("
                + JSONObject.quote(event.toString()).replace("\u2028","\\u2028").replace("\u2029","\\u2029") + ")}))";
    }
}
