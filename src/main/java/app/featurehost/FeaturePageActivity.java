package app.featurehost;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONException;
import org.json.JSONObject;
import org.yhwh.runtime.NativeCapabilities;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** Hosts an installed feature at its own HTTPS origin, apart from the app's account WebView. */
public final class FeaturePageActivity extends Activity {
    private static final int WEB_PERMISSION = 0x5321;
    private static final int PICK_FILE = 0x5322;
    private static final int MAX_HTML = 48000;
    private static final String BOOT = "<script>(()=>{'use strict';const calls=new Map();let seq=0,connect;"
        + "const ready=new Promise((resolve,reject)=>{const timeout=setTimeout(()=>reject(new Error('Android did not connect to this feature. Reopen it to retry.')),15000);connect=p=>{clearTimeout(timeout);resolve(p)}});ready.catch(()=>{});const api={describe:()=>send('describe',{}),request:r=>send('request',r)};"
        + "async function send(method,request){const p=await ready;const id=String(++seq);return new Promise((ok,bad)=>{calls.set(id,{ok,bad});"
        + "try{const payload=JSON.stringify({id,method,request});if(payload.length>340000)throw new Error('Android request exceeds 340,000 characters.');p.postMessage(payload);}catch(e){calls.delete(id);bad(e)}})}"
        + "window.addEventListener('message',function bind(e){if(e.data!=='yhwh-feature-port'||!e.ports[0]||e.source&&e.source!==window)return;"
        + "window.removeEventListener('message',bind);const p=e.ports[0];p.onmessage=e=>{const m=JSON.parse(e.data),c=calls.get(m.id);"
        + "if(c){calls.delete(m.id);if(m.ok)c.ok(m.value);else c.bad(Object.assign(new Error(m.error?.message||'Android request failed'),{code:m.error?.code}));}};"
        + "p.start();connect(p);});Object.defineProperty(window,'yhwh',{value:Object.freeze(api)});})();</script>";

    private String origin;
    private String html;
    private String featureTitle;
    private WebView view;
    private WebMessagePort port;
    private NativeCapabilities broker;
    private ValueCallback<Uri[]> fileResult;
    private WebGrant pending;
    private Object pendingOwner;
    private AlertDialog approval;
    private SharedPreferences grants;
    private boolean loaded;

    public static void open(Activity parent, String featureId, String title, String document) {
        if (featureId == null || !featureId.matches("[a-zA-Z0-9_.:-]{1,160}") ||
                document == null || document.trim().isEmpty() || document.length() > MAX_HTML)
            throw new IllegalArgumentException("Invalid feature document or identity");
        Intent i = new Intent(parent, FeaturePageActivity.class);
        i.putExtra("feature", featureId).putExtra("title", title).putExtra("document", document);
        parent.startActivity(i);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Intent i = getIntent();
        String feature = i.getStringExtra("feature");
        String document = i.getStringExtra("document");
        if (feature == null || !feature.matches("[a-zA-Z0-9_.:-]{1,160}") ||
                document == null || document.trim().isEmpty() || document.length() > MAX_HTML) {
            finish();
            return;
        }
        featureTitle = i.getStringExtra("title");
        if (featureTitle == null || featureTitle.trim().isEmpty()) featureTitle = "Installed feature";
        setTitle(featureTitle);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(feature.getBytes(StandardCharsets.UTF_8));
            StringBuilder host = new StringBuilder();
            for (int n = 0; n < 20; n++) host.append(String.format(Locale.ROOT, "%02x", hash[n] & 255));
            origin = "https://" + host + ".feature.invalid";
        } catch (Exception e) { throw new IllegalStateException(e); }
        // Place the host API before generated scripts. Keep the original document's doctype.
        int start = document.trim().toLowerCase(Locale.ROOT).startsWith("<!doctype")
                ? document.indexOf('>') + 1 : 0;
        html = document.substring(0, start) + BOOT + document.substring(start);
        grants = getSharedPreferences("generated-feature-grants", MODE_PRIVATE);
        broker = new NativeCapabilities(this,origin);
        view = new WebView(this);
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setGeolocationEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false);
        view.setWebViewClient(new PageClient());
        view.setWebChromeClient(new Chrome());
        setContentView(view);
        view.loadUrl(origin + "/");
    }

    private boolean sameOrigin(Uri u) {
        return u != null && "https".equals(u.getScheme()) && u.getUserInfo() == null &&
                (u.getPort() == -1 || u.getPort() == 443) && Uri.parse(origin).getHost().equals(u.getHost());
    }

    private final class PageClient extends WebViewClient {
        @Override public WebResourceResponse shouldInterceptRequest(WebView web, WebResourceRequest request) {
            if (!sameOrigin(request.getUrl())) return null;
            boolean main = request.isForMainFrame() && "/".equals(request.getUrl().getPath());
            return new WebResourceResponse("text/html","UTF-8",main ? 200 : 404,main ? "OK" : "Not found",
                    Collections.singletonMap("Cache-Control","no-store"),
                    new ByteArrayInputStream((main ? html : "").getBytes(StandardCharsets.UTF_8)));
        }
        @Override public boolean shouldOverrideUrlLoading(WebView web, WebResourceRequest request) {
            if (!request.isForMainFrame()) return false;
            Uri url = request.getUrl();
            if (sameOrigin(url)) return false;
            String scheme = url.getScheme();
            if (request.hasGesture() && ("https".equals(scheme) || "http".equals(scheme))) {
                try { startActivity(new Intent(Intent.ACTION_VIEW,url)); } catch (ActivityNotFoundException ignored) { }
            }
            return true;
        }
        @Override public void onPageStarted(WebView web, String url, android.graphics.Bitmap icon) {
            closePort();
        }
        @Override public void onPageFinished(WebView web, String url) {
            if (loaded || !sameOrigin(Uri.parse(url)) || !"/".equals(Uri.parse(url).getPath())) return;
            loaded = true;
            final WebMessagePort[] ports = view.createWebMessageChannel();
            port = ports[0];
            port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                @Override public void onMessage(WebMessagePort source, WebMessage message) {
                    if (port != ports[0] || isFinishing() || view == null || view.getUrl() == null || !sameOrigin(Uri.parse(view.getUrl()))) return;
                    receive(ports[0], message.getData());
                }
            });
            view.postWebMessage(new WebMessage("yhwh-feature-port",new WebMessagePort[]{ports[1]}),Uri.parse(origin));
        }
    }

    private void receive(WebMessagePort sender, String data) {
        if (data == null || data.length() > 340000) return;
        try {
            JSONObject msg = new JSONObject(data);
            final String id = msg.getString("id");
            if (!id.matches("[0-9]{1,15}")) return;
            if ("describe".equals(msg.getString("method"))) {
                send(sender, id, new JSONObject().put("ok",true).put("value",new JSONObject(broker.describe())));
            } else if ("request".equals(msg.getString("method"))) {
                JSONObject req = msg.optJSONObject("request");
                if (req == null) {
                    send(sender,id,new JSONObject().put("ok",false).put("error",new JSONObject()
                        .put("code","invalid_request").put("message","Expected an Android request object.")));
                    return;
                }
                if ("page".equals(req.optString("op"))) {
                    send(sender,id,new JSONObject().put("ok",false).put("error",new JSONObject()
                        .put("code","unsupported").put("message","Open features from the app's feature list.")));
                    return;
                }
                broker.perform(req, result -> runOnUiThread(() -> send(sender,id,result)));
            }
        } catch (JSONException ignored) { }
    }
    private void send(WebMessagePort sender, String id, JSONObject result) {
        if (sender != port || isFinishing()) return;
        try { sender.postMessage(new WebMessage(result.put("id",id).toString())); }
        catch (JSONException | IllegalStateException ignored) { }
    }
    private void closePort() {
        loaded = false;
        if (port != null) { port.close(); port = null; }
    }

    private interface WebGrant { void finish(boolean approved); }
    private boolean has(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

    private void ask(Object owner, String[] permissions, String purpose, WebGrant action) {
        if (pending != null || isFinishing()) { action.finish(false); return; }
        ArrayList<String> missing = new ArrayList<>();
        for (String p : permissions) if (!has(p)) missing.add(p);
        final String key = origin + ":" + purpose;
        pendingOwner = owner;
        pending = approved -> {
            if (approved) grants.edit().putBoolean(key,true).apply();
            action.finish(approved);
        };
        if (!missing.isEmpty()) {
            try { requestPermissions(permissions, WEB_PERMISSION); }
            catch (RuntimeException e) { finishGrant(false); }
        } else if (grants.getBoolean(key,false)) {
            finishGrant(true);
        } else {
            approval = new AlertDialog.Builder(this).setTitle(featureTitle)
                    .setMessage("Allow this feature to use " + purpose + "?")
                    .setPositiveButton("Allow",(dlg,which)->finishGrant(true))
                    .setNegativeButton("Deny",(dlg,which)->finishGrant(false))
                    .setOnCancelListener(dlg->finishGrant(false)).show();
        }
    }
    private void finishGrant(boolean accepted) {
        WebGrant result = pending;
        pending = null;
        pendingOwner = null;
        if (approval != null) { approval.dismiss(); approval = null; }
        if (result != null) result.finish(accepted);
    }
    private final class Chrome extends WebChromeClient {
        @Override public void onPermissionRequest(final PermissionRequest req) {
            if (!sameOrigin(req.getOrigin())) { req.deny(); return; }
            Set<String> needed = new LinkedHashSet<>();
            for (String r : req.getResources()) {
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) needed.add(Manifest.permission.CAMERA);
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) needed.add(Manifest.permission.RECORD_AUDIO);
            }
            if (needed.isEmpty()) { req.deny(); return; }
            String purpose = needed.size() == 2 ? "the camera and microphone" :
                    needed.contains(Manifest.permission.CAMERA) ? "the camera" : "the microphone";
            ask(req,needed.toArray(new String[0]),purpose,allowed -> {
                ArrayList<String> approved = new ArrayList<>();
                if (allowed) for (String r : req.getResources()) {
                    if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r) && has(Manifest.permission.CAMERA)) approved.add(r);
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r) && has(Manifest.permission.RECORD_AUDIO)) approved.add(r);
                }
                if (approved.isEmpty()) req.deny(); else req.grant(approved.toArray(new String[0]));
            });
        }
        @Override public void onPermissionRequestCanceled(PermissionRequest req) {
            if (pendingOwner == req) { pending = null; finishGrant(false); }
        }
        @Override public void onGeolocationPermissionsShowPrompt(String site, GeolocationPermissions.Callback cb) {
            if (!sameOrigin(Uri.parse(site))) { cb.invoke(site,false,false); return; }
            ask(cb,new String[]{Manifest.permission.ACCESS_COARSE_LOCATION}, "your approximate location",
                    allowed -> cb.invoke(site,allowed && has(Manifest.permission.ACCESS_COARSE_LOCATION),false));
        }
        @Override public boolean onShowFileChooser(WebView web, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (fileResult != null) fileResult.onReceiveValue(null);
            fileResult = callback;
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            String[] accepts = params.getAcceptTypes();
            if (accepts != null && accepts.length == 1 && accepts[0].contains("/")) pick.setType(accepts[0]);
            else if (accepts != null && accepts.length > 1) pick.putExtra(Intent.EXTRA_MIME_TYPES,accepts);
            pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,params.getMode()==FileChooserParams.MODE_OPEN_MULTIPLE);
            try { startActivityForResult(pick,PICK_FILE); }
            catch (ActivityNotFoundException e) { fileResult = null; callback.onReceiveValue(null); }
            return true;
        }
    }
    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code,permissions,results);
        if (code != WEB_PERMISSION) { broker.onRequestPermissionsResult(code,permissions,results); return; }
        boolean granted = false;
        for (int value : results) granted |= value == PackageManager.PERMISSION_GRANTED;
        finishGrant(granted);
    }
    @Override protected void onActivityResult(int code,int result,Intent data) {
        super.onActivityResult(code,result,data);
        if (code != PICK_FILE) { if (broker != null) broker.onActivityResult(code,result,data); return; }
        ValueCallback<Uri[]> cb = fileResult;
        fileResult = null;
        if (cb == null) return;
        ArrayList<Uri> selected = new ArrayList<>();
        if (result == RESULT_OK && data != null) {
            if (data.getData() != null && "content".equals(data.getData().getScheme())) selected.add(data.getData());
            if (data.getClipData() != null) for (int n=0; n < data.getClipData().getItemCount(); n++) {
                Uri u=data.getClipData().getItemAt(n).getUri();
                if (u!=null && "content".equals(u.getScheme()) && !selected.contains(u)) selected.add(u);
            }
        }
        cb.onReceiveValue(selected.isEmpty() ? null : selected.toArray(new Uri[0]));
    }
    @Override protected void onDestroy() {
        finishGrant(false);
        if (fileResult != null) { fileResult.onReceiveValue(null); fileResult=null; }
        if (broker != null) broker.close();
        closePort();
        if (view != null) {
            if (view.getParent() instanceof android.view.ViewGroup) ((android.view.ViewGroup)view.getParent()).removeView(view);
            view.stopLoading(); view.destroy(); view=null;
        }
        super.onDestroy();
    }
}
