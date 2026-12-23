package app.optagent;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** File picker exclusively for the user's agent snippets. No app data backup
 * or arbitrary path access. Workshop still validates each imported item. */
final class SnippetFiles {
    private static final int SAVE = 27110, OPEN = 27111, LIMIT = 1500000;
    private final Activity owner;
    private final WebView web;
    private final String name;
    private byte[] pending;
    private boolean picking;
    private static class TooLarge extends IOException {}
    private static class WrongFormat extends IOException {}

    SnippetFiles(Activity owner, WebView web, String name) {
        this.owner = owner;
        this.web = web;
        this.name = name;
    }

    private void event(String key, String text) {
        String literal = JSONObject.quote(text).replace("\u2028","\\u2028").replace("\u2029","\\u2029");
        owner.runOnUiThread(() -> {
            if (!owner.isDestroyed() && !owner.isFinishing()) {
                web.evaluateJavascript("window.dispatchEvent(new CustomEvent('snippet-file',{detail:{" +
                        key + ":" + literal + "}}))", null);
            }
        });
    }
    private void message(String text) { event("message",text); }

    // Bound JSON nesting before Android's recursive parser sees an imported file.
    private void validate(String value) throws WrongFormat {
        boolean quoted = false;
        int depth = 0;
        for (int i=0; i<value.length(); i++) {
            char c=value.charAt(i);
            if (quoted && c=='\\') { i++; continue; }
            if (c=='"') quoted=!quoted;
            if (!quoted && (c=='{' || c=='[') && ++depth>64) throw new WrongFormat();
            if (!quoted && (c=='}' || c==']') && --depth<0) throw new WrongFormat();
        }
        if (quoted || depth!=0) throw new WrongFormat();
        try {
            JSONObject doc=new JSONObject(value);
            if (!"agent-snippets".equals(doc.opt("format")) || doc.optInt("version")!=1
                    || !name.equals(doc.opt("app")) || doc.optJSONArray("items")==null
                    || doc.has("profile") || doc.has("members") || doc.has("projects"))
                throw new WrongFormat();
        } catch (org.json.JSONException e) { throw new WrongFormat(); }
    }

    @JavascriptInterface public void exportFile(String json) {
        if (json==null || json.length()>LIMIT) { message("Keep the snippets file under 1.5 MB."); return; }
        byte[] bytes=json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length>LIMIT) { message("Keep the snippets file under 1.5 MB."); return; }
        try { validate(json); }
        catch (WrongFormat e) { message("Could not prepare these snippets."); return; }
        choose(bytes);
    }

    @JavascriptInterface public void importFile() { choose(null); }

    private void choose(byte[] bytes) {
        owner.runOnUiThread(() -> {
            if (owner.isDestroyed() || owner.isFinishing()) return;
            if (picking) { message("Finish choosing a file first."); return; }
            picking=true;
            pending=bytes;
            Intent pick=new Intent(bytes==null?Intent.ACTION_OPEN_DOCUMENT:Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(bytes==null?"*/*":"application/json");
            if (bytes!=null) pick.putExtra(Intent.EXTRA_TITLE,name+"-snippets.json");
            try { owner.startActivityForResult(pick,bytes==null?OPEN:SAVE); }
            catch (Exception e) { picking=false; pending=null; message("Could not open the file picker."); }
        });
    }

    boolean result(int request, int result, Intent data) {
        if (request!=SAVE && request!=OPEN) return false;
        picking=false;
        byte[] bytes=pending;
        pending=null;
        Uri uri=data==null?null:data.getData();
        if (result!=Activity.RESULT_OK || uri==null) { message("File selection cancelled."); return true; }
        if (!"content".equals(uri.getScheme())) { message("Choose a file through Android Files."); return true; }
        if (request==SAVE && bytes==null) { message("Export expired. Please try again."); return true; }
        new Thread(() -> {
            try {
                if (request==SAVE) {
                    try (OutputStream stream=owner.getContentResolver().openOutputStream(uri,"wt")) {
                        if (stream==null) throw new IOException();
                        stream.write(bytes);
                    }
                    message("Snippets saved.");
                } else {
                    ByteArrayOutputStream out=new ByteArrayOutputStream();
                    try (InputStream in=owner.getContentResolver().openInputStream(uri)) {
                        if (in==null) throw new IOException();
                        byte[] chunk=new byte[8192];
                        int n;
                        while ((n=in.read(chunk))!=-1) {
                            if (out.size()+n>LIMIT) throw new TooLarge();
                            out.write(chunk,0,n);
                        }
                    }
                    String json=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString();
                    if (json.startsWith("\uFEFF")) json=json.substring(1);
                    validate(json);
                    event("json",json);
                }
            } catch (TooLarge e) { message("Keep the snippets file under 1.5 MB."); }
            catch (WrongFormat | java.nio.charset.CharacterCodingException e) { message("Choose a "+name+" snippets JSON file."); }
            catch (Exception e) { message("Could not read or write that snippets file."); }
        }, "snippet-file").start();
        return true;
    }
}
