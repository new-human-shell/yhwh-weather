package app.optagent;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.window.OnBackInvokedDispatcher;

/** A local tool editor. Only packaged scripts can invoke these bridges.
 * SettingsAdapter implements a small allowlist specific to the containing app. */
public final class AgentActivity extends Activity {
    static final String APP_NAME = "YHWH Weather";
    static final String APP_VERSION = "2.3.3";
    static final String RETURN_SCHEME = "yhwh-weather-agent";
    private WebView web;
    private org.yhwh.runtime.NativeCapabilities capabilities;
    private FolderStream folders;
    private ChatAssistant assistant;
    private SnippetFiles snippets;

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root=new FrameLayout(this);
        root.setBackgroundColor(0xfffcfaf4);
        if (Build.VERSION.SDK_INT>=30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v,insets)->{
                Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
                v.setPadding(bars.left,bars.top,bars.right,bars.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        web=new WebView(this);
        web.setBackgroundColor(0xfffcfaf4);
        WebSettings s=web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowContentAccess(false);
        s.setAllowFileAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setBlockNetworkLoads(true);
        s.setGeolocationEnabled(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.setWebViewClient(new LocalAssets(getAssets()));
        assistant=ChatAssistant.attach(this,web);
        snippets=new SnippetFiles(this,web,APP_NAME);
        web.addJavascriptInterface(assistant,"Plan");
        folders=new FolderStream(this,web);
        web.addJavascriptInterface(folders,"FolderStream");
        DeviceTools.install(this,web);
        capabilities=org.yhwh.runtime.NativeCapabilities.install(this,web,LocalAssets.HOME);
        web.addJavascriptInterface(snippets,"Snippets");
        web.addJavascriptInterface(new SettingsHost(),"SettingsHost");
        root.addView(web,new FrameLayout.LayoutParams(-1,-1));
        setContentView(root);
        if (Build.VERSION.SDK_INT>=33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::back);
        web.loadUrl(LocalAssets.HOME);
    }

    private final class SettingsHost {
        @JavascriptInterface public String name(){return APP_NAME;}
        @JavascriptInterface public String read(){
            try {
                String settings=SettingsAdapter.read(getApplicationContext());
                if (settings!=null && settings.length()<=65536) return settings;
            } catch (Exception ignored) {}
            return "{}";
        }
        @JavascriptInterface public boolean apply(String settings){
            if (settings==null || settings.isEmpty() || settings.length()>65536) return false;
            try {return SettingsAdapter.apply(getApplicationContext(),settings);}
            catch (Exception ignored){return false;}
        }
        @JavascriptInterface public void action(String name){
            if(!"locationMode".equals(name) && !"city".equals(name) && !"refresh".equals(name) && !"units".equals(name)
                    && !"locate".equals(name))return;
            runOnUiThread(()->{
                setResult(RESULT_OK, new Intent().putExtra("action",name));
                finish();
            });
        }
        @JavascriptInterface public void close(){runOnUiThread(AgentActivity.this::finish);}
    }

    private void back(){
        if (web==null) {finish();return;}
        web.evaluateJavascript("Boolean(window.Workshop && typeof window.Workshop.back==='function' && window.Workshop.back())",
            handled->{if(!"true".equals(handled))finish();});
    }
    @Override public void onBackPressed(){back();}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(capabilities!=null&&capabilities.onActivityResult(request,result,data))return;
        if(folders!=null)folders.result(request,result,data);
        snippets.result(request,result,data);
    }
    @Override protected void onResume(){
        super.onResume();
        if(assistant!=null)assistant.onResume(this);
    }
    @Override protected void onPause(){
        if(assistant!=null)assistant.onPause(this);
        super.onPause();
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(request,permissions,results);
        if(capabilities!=null)capabilities.onRequestPermissionsResult(request,permissions,results);
    }

    @Override protected void onDestroy(){
        if(capabilities!=null)capabilities.close();
        if(assistant!=null)assistant.detach(this);
        if(web!=null){
            web.removeJavascriptInterface("Plan");
            web.removeJavascriptInterface("FolderStream");
            web.removeJavascriptInterface("DeviceTools");
            if(folders!=null)folders.close();
            web.removeJavascriptInterface("Snippets");
            web.removeJavascriptInterface("SettingsHost");
            if(web.getParent() instanceof ViewGroup)((ViewGroup)web.getParent()).removeView(web);
            web.destroy();
            web=null;
        }
        super.onDestroy();
    }
}
