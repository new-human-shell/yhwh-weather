package app.optagent;

import android.app.Activity;
import android.content.Intent;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import static app.optagent.PlanProtocol.*;

/** Optional single-device plan access. Only public account labels, models and
 * suggestions cross the local WebView bridge. All token changes run serially. */
final class ChatAssistant {
    // Keep the pending callback and account executor independent of a single
    // Activity. Android may recreate the screen while the browser is in front.
    private static ChatAssistant instance;
    private final Context app;
    private final Handler main=new Handler(Looper.getMainLooper());
    private volatile Activity activity;
    private WebView web;
    private boolean resumed;
    private String pendingResult;
    private int pendingTicket;
    private String stage;
    private volatile boolean signingIn;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final AtomicInteger version=new AtomicInteger();
    private final PlanProtocol net=new PlanProtocol();
    private volatile ServerSocket receiver;
    private JSONObject db;
    private JSONArray textModels=new JSONArray();
    private static final String KEY="Agent-Plan-1";
    private static final String DYNAMIC="dynamic_agent_client";
    private static final String REVOKE=ISSUER+"/api/accounts/oauth/revoke";
    private ChatAssistant(Context context){app=context;}
    static ChatAssistant attach(Activity a,WebView w){
        if(instance==null)instance=new ChatAssistant(a.getApplicationContext());
        instance.activity=a;instance.web=w;instance.resumed=false;
        return instance;
    }
    static boolean hasOpenScreen(){return instance!=null&&instance.activity!=null;}
    void onPause(Activity owner){if(activity==owner)resumed=false;}
    void onResume(Activity owner){
        if(activity!=owner)return;
        resumed=true;
        if(pendingResult!=null&&pendingTicket==version.get())web.evaluateJavascript(pendingResult,null);
        pendingResult=null;
        web.evaluateJavascript("window.dispatchEvent(new CustomEvent('plan-resume'))",null);
    }
    void detach(Activity owner){
        if(activity!=owner)return;
        activity=null;web=null;resumed=false;pendingResult=null;
        if(!signingIn||owner.isFinishing())stop();
    }
    private void progress(String at,String text){
        stage=at;
        int ticket=version.get();
        main.post(()->{
            if(web!=null&&resumed&&ticket==version.get())web.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('plan-result',{detail:{type:'progress',message:"+JSONObject.quote(text)+"}}))",null);
        });
    }
    private long now(){return System.currentTimeMillis()/1000;}
    private String random(){
        byte[] b=new byte[32]; new SecureRandom().nextBytes(b); return url64(b);
    }

    private static SecretKey key(boolean create)throws Exception{
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(ks.containsAlias(KEY))return (SecretKey)ks.getKey(KEY,null);
        if(!create)throw new Notice("Android could not open saved accounts. You can continue offline.");
        KeyGenerator gen=KeyGenerator.getInstance("AES","AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(KEY,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build());
        return gen.generateKey();
    }
    private static SharedPreferences prefs(Context context){return context.getSharedPreferences("agent.plan",0);}
    private static JSONObject decrypt(String saved)throws Exception{
        String[] parts=saved.split("[.]");
        if(parts.length!=2)throw new SecurityException();
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,decode(parts[0])));
        return json(c.doFinal(decode(parts[1])));
    }
    private static boolean hasPlan(JSONObject p){
        return p!=null && p.has("sub") && p.has("id_token") && p.has("access") && granted(p.optString("scope"));
    }
    // The forecast screen can open before the workshop, including after an upgrade.
    // Never start a login, queue behind a browser session or query the network
    // to paint its badge. Cache only the encrypted record and the display bit.
    private static final class Badge {
        final String encrypted;
        final boolean connected;
        Badge(String encrypted, JSONObject accounts){
            this.encrypted=encrypted;
            JSONArray list=accounts.optJSONArray("profiles");
            connected=list!=null && hasPlan(list.optJSONObject(selection(accounts)));
        }
    }
    private static volatile Badge badge;
    static boolean connected(Context context){
        try {
            String saved=prefs(context).getString("accounts",null);
            if(saved==null)return false;
            Badge seen=badge;
            if(seen==null||!seen.encrypted.equals(saved)){
                seen=new Badge(saved,decrypt(saved));
                badge=seen;
            }
            return seen.connected;
        } catch(Exception unavailable){return false;}
    }
    private void load()throws Exception{
        if(db!=null)return;
        String saved=prefs(app).getString("accounts",null);
        if(saved==null){
            db=new JSONObject().put("host","urn:uuid:"+UUID.randomUUID()).put("profiles",new JSONArray()).put("selected",-1);
            save();return;
        }
        db=decrypt(saved);
        badge=new Badge(saved,db);
    }
    private void save()throws Exception{
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE,key(true));
        String data=url64(c.getIV())+"."+url64(c.doFinal(bytes(db.toString())));
        if(!prefs(app).edit().putString("accounts",data).commit())throw new IOException();
        badge=new Badge(data,db);
    }
    private JSONArray profiles()throws Exception{return db.getJSONArray("profiles");}
    private JSONObject current()throws Exception{
        JSONObject p=profiles().optJSONObject(db.optInt("selected",-1));
        if(p==null)throw new Notice("Connect a ChatGPT account first.");
        return p;
    }
    // A web URL can't identify which account will display Usage. Keep the
    // selected identity on this device and never fall back to a browser.
    private void showUsage(int ticket)throws Exception{
        JSONObject p=profiles().optJSONObject(db.optInt("selected",-1));
        boolean signedIn=p!=null&&p.has("sub")&&p.has("id_token");
        String email=signedIn?p.optString("email","").trim():"";
        String account=!signedIn?"No ChatGPT account is signed in here.":
            email.isEmpty()?"The selected account has no email to compare.":
            "This app uses\n"+email;
        main.post(()->{
            Activity owner=activity;
            if(owner==null||!resumed||owner.isFinishing()||owner.isDestroyed()||ticket!=version.get())return;
            new android.app.AlertDialog.Builder(owner)
                .setTitle("Check ChatGPT usage")
                .setMessage(account+"\n\nCheck the email in ChatGPT before reviewing Usage or changing credit settings. If it differs, stop. This app can’t select an account in ChatGPT.")
                .setNegativeButton("Close",null)
                .setNeutralButton("Copy link",(dialog,button)->{
                    android.content.ClipboardManager clip=(android.content.ClipboardManager)owner.getSystemService(Context.CLIPBOARD_SERVICE);
                    if(clip!=null)clip.setPrimaryClip(android.content.ClipData.newPlainText("ChatGPT Usage","https://chatgpt.com/settings/usage"));
                })
                .setPositiveButton("Open ChatGPT",(dialog,button)->{
                    // Package-only launch, no URL, account hint, tokens or project data.
                    try{
                        owner.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                            .setPackage("com.openai.chatgpt").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
                    }catch(RuntimeException unavailable){
                        android.widget.Toast.makeText(owner,"ChatGPT couldn’t open. Check Usage on a signed-in device.",android.widget.Toast.LENGTH_LONG).show();
                    }
                }).show();
        });
    }
    private void open(String url)throws Exception{
        if(activity==null)throw new IOException();
        Intent browser=new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE);
        android.os.Bundle extras=new android.os.Bundle();extras.putBinder("android.support.customtabs.extra.SESSION",null);browser.putExtras(extras);
        FutureTask<Boolean> opened=new FutureTask<>(()->{
            try{
                if(activity==null||activity.isFinishing())return false;
                activity.startActivity(browser);return true;
            }catch(RuntimeException e){return false;}
        });
        main.post(opened);
        if(!opened.get(8,TimeUnit.SECONDS))throw new Notice("Choose an Android browser to complete sign-in.");
    }

    private Uri callback(ServerSocket ss,String host,String state,int ticket)throws Exception{
        long end=SystemClock.elapsedRealtime()+600000;
        ss.setSoTimeout(1000);
        while(ticket==version.get() && SystemClock.elapsedRealtime()<end){
            try(Socket s=ss.accept()){
                s.setSoTimeout(2000);
                InputStream in=new BufferedInputStream(s.getInputStream()); ByteArrayOutputStream b=new ByteArrayOutputStream();
                int last=0;
                while(b.size()<16384){
                    int v=in.read();if(v<0)break;
                    b.write(v);last=(last<<8)|v;if(last==0x0d0a0d0a)break;
                }
                if(last!=0x0d0a0d0a)continue;
                String[] rows=b.toString("US-ASCII").split("\r\n");
                String[] req=rows[0].split(" ");
                if(req.length!=3||!"GET".equals(req[0])||!req[1].startsWith("/auth/callback?"))continue;
                boolean good=false;
                for(String line:rows)if(line.regionMatches(true,0,"host:",0,5)
                        &&host.equalsIgnoreCase(line.substring(5).trim()))good=true;
                if(!good)continue;
                Uri u=Uri.parse("http://"+host+req[1]);
                if(!state.equals(u.getQueryParameter("state")))continue;
                for(String name:new String[]{"state","code","client_id","error","iss"})
                    if(u.getQueryParameters(name).size()>1)throw new SecurityException();
                boolean validIssuer=u.getQueryParameter("iss")==null||ISSUER.equals(u.getQueryParameter("iss"));
                boolean ok=validIssuer&&u.getQueryParameter("error")==null
                        &&u.getQueryParameter("code")!=null&&!u.getQueryParameter("code").isEmpty();
                // Static page. Never reflect query parameters, tokens, or user identity.
                String title=ok?"Approval received":"Sign-in incomplete";
                String page="<!doctype html><html lang=en><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"
                    +"<title>"+AgentActivity.APP_NAME+"</title><style>body{background:#fcfaf4;color:#174c48;font:18px/1.5 system-ui;"
                    +"max-width:28em;margin:12vh auto;padding:24px}h1{font:600 32px Georgia}a{display:block;text-align:center;"
                    +"color:white;background:#174c48;padding:14px;border-radius:12px;text-decoration:none;font-weight:600}</style></head>"
                    +"<body><strong>"+AgentActivity.APP_NAME+"</strong><h1>"+title+"</h1><p>"
                    +(ok?"Open "+AgentActivity.APP_NAME+" to finish checking your account.":"Open "+AgentActivity.APP_NAME+" to review sign-in and try again.")
                    +"</p><a href='intent://return/#Intent;scheme="+AgentActivity.RETURN_SCHEME+";package="+app.getPackageName()+";end'>Return to "+AgentActivity.APP_NAME+"</a>"
                    +"<p>If the button does not open the app, close this tab or switch back to "+AgentActivity.APP_NAME+".</p></body></html>";
                try{
                    s.getOutputStream().write(bytes("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n"
                        +"Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'\r\n"
                        +"Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\nContent-Length: "+bytes(page).length+"\r\n\r\n"+page));
                }catch(IOException ignored){}
                if(!validIssuer)throw new SecurityException();
                if(!ok)throw new Notice("Approval was cancelled or declined. You can try again or work offline.");
                return u;
            }catch(IOException ignored){if(ss.isClosed())break;}
        }
        throw new Notice("Sign-in expired or was cancelled. Tap Continue with ChatGPT to try again.");
    }
    private void login(int i,int ticket,boolean consent)throws Exception{
        progress("Android","Preparing the browser connection…");
        int attempt=PlanLoginService.start(app);
        try{authorize(i,ticket,consent);}finally{PlanLoginService.end(app,attempt);}
    }
    private void authorize(int i,int ticket,boolean consent)throws Exception{
        JSONObject p=i<0?new JSONObject():profiles().getJSONObject(i);
        String state=random(),nonce=random(),verifier=random();
        String challenge=url64(MessageDigest.getInstance("SHA-256").digest(bytes(verifier)));
        String redirect; Uri result;
        stage="Local return";
        try(ServerSocket ss=new ServerSocket(0,5,InetAddress.getByName("127.0.0.1"))){
            receiver=ss;
            String host="127.0.0.1:"+ss.getLocalPort();
            redirect="http://"+host+"/auth/callback";
            String url=ISSUER+"/api/accounts/authorize?"+form(
                "prompt",consent&&i>=0?"consent":null,
                "client_id",p.optString("client",DYNAMIC),"agent_name_hint",i<0?AgentActivity.APP_NAME:null,
                "ext_agent_host_id",db.getString("host"),"response_type","code",
                "redirect_uri",redirect,"scope",SCOPE,"resource",API,"state",state,"nonce",nonce,
                "code_challenge_method","S256","code_challenge",challenge,
                "login_hint",p.optString("email",null),"id_token_hint",p.optString("id_token",null));
            if(ticket!=version.get())return;
            stage="Browser";
            open(url);
            progress("Browser return","Finish sign-in in the browser, then come back to "+AgentActivity.APP_NAME+".");
            result=callback(ss,host,state,ticket);
        } finally{receiver=null;}
        if(ticket!=version.get())return;
        progress("Registration","Approval received. Checking registration…");
        String issued=result.getQueryParameter("client_id");
        if(i<0){
            if(issued==null||issued.trim().isEmpty()||issued.length()>512||issued.equals(DYNAMIC))
                throw new Notice("OpenAI did not return an app registration. Try signing in again.");
            for(int k=0;k<profiles().length();k++){
                JSONObject existing=profiles().getJSONObject(k);
                if(issued.equals(existing.optString("client"))){
                    if(existing.has("sub"))throw new Notice("This account is already registered. Select it to reconnect.");
                    i=k;p=existing;break;
                }
            }
            if(i<0){
                i=profiles().length();profiles().put(p.put("client",issued));
            }
            db.put("pending",i);save();
        }else if(issued!=null&&!issued.equals(p.getString("client")))throw new SecurityException();
        String client=p.getString("client");
        progress("Code exchange","Connecting your ChatGPT account…");
        JSONObject tokens=new JSONObject(net.request(TOKEN,null,form("grant_type","authorization_code",
            "client_id",client,"code",result.getQueryParameter("code"),"code_verifier",verifier,
            "redirect_uri",redirect,"resource",API),false));
        progress("Verification keys","Checking the OpenAI signature…");
        JSONArray keys=new JSONObject(net.request(ISSUER+"/.well-known/jwks.json",null,null,false)).getJSONArray("keys");
        stage="Verify account";
        JSONObject identity=claims(tokens.getString("id_token"),client,nonce,keys,now());
        if(p.has("sub")&&!p.getString("sub").equals(identity.getString("sub")))throw new SecurityException();
        if(ticket!=version.get())return;
        stage="Plan permissions";
        JSONObject next=credentials(tokens,null,now()).put("client",client).put("sub",identity.getString("sub"))
            .put("email",identity.optString("email",p.optString("email",null)));
        if(p.has("email")&&!p.getString("email").equalsIgnoreCase(next.optString("email")))
            throw new Notice("The email changed. Your saved account was kept. Check the account before reconnecting.");
        stage="Save account";
        profiles().put(i,next);
        db.remove("pending");
        int previous=db.optInt("selected",-1);
        JSONObject prior=profiles().optJSONObject(previous);
        // Adding another account must not silently redirect future requests.
        if(previous!=i&&prior!=null&&prior.has("sub")){
            save();
            return;
        }
        select(i);
        stage="Plan permissions";
        if(!granted(next.optString("scope")))
            throw new Notice("Signed in. Enable ChatGPT plan use to request suggestions.");
    }
    private void select(int i)throws Exception{
        profiles().getJSONObject(i);
        db.put("selected",i);textModels=new JSONArray();save();
    }
    private JSONObject refresh(JSONObject p)throws Exception{
        JSONObject next=p.optJSONObject("rotation");
        String client=p.getString("client"),subject=p.getString("sub");
        if(next==null){
            if(!p.has("refresh_token"))throw new Notice("Sign in again to request suggestions.");
            String form=form("grant_type","refresh_token","client_id",client,
                "refresh_token",p.getString("refresh_token"),"resource",API);
            String response;
            try{response=net.request(TOKEN,null,form,false);}
            catch(HttpFailure ex){
                if(ex.unusableRefresh()){clear(p);throw new Notice("This connection has expired. Reconnect your account.");}
                throw ex;
            }
            long received=now();
            try{next=credentials(new JSONObject(response),p.getString("scope"),received);}
            catch(Exception malformed){clear(p);throw new Notice("Could not confirm renewal. Sign in again.");}
            // The previous grant may be spent. Preserve the response under the
            // same encryption before fetching keys, separate from usable access.
            if(next.has("id_token")){
                p.put("rotation",next.put("received",received));
                save();
            }
        }
        String email=p.optString("email",null);
        if(next.has("id_token")){
            stage="Verify renewal";
            JSONArray keys=new JSONObject(net.request(ISSUER+"/.well-known/jwks.json",null,null,false)).getJSONArray("keys");
            try{
                JSONObject id=refreshClaims(next.getString("id_token"),client,subject,keys,next.getLong("received"));
                String renewed=id.optString("email",email);
                if(email!=null&&!email.equalsIgnoreCase(renewed))throw new SecurityException();
                email=renewed;
            }catch(Exception invalid){clear(p);throw new Notice("Could not verify renewal for this account. Sign in again.");}
            next.remove("received");
        }else next.put("id_token",p.getString("id_token"));
        next.put("email",email).put("client",client).put("sub",subject);
        profiles().put(db.getInt("selected"),next);
        save();
        return next;
    }
    private String access()throws Exception{
        JSONObject p=current();
        if(!granted(p.optString("scope")))throw new Notice("Enable ChatGPT plan usage before requesting suggestions.");
        if(p.has("rotation")||p.optLong("expires")<now()+90){
            String prior=stage;stage="Refresh sign-in";
            p=refresh(p);
            if(!granted(p.optString("scope")))throw new Notice("Reconnect and enable ChatGPT plan use.");
            if(p.getLong("expires")<=now())throw new Notice("The saved approval expired. Retry the request.");
            stage=prior;
        }
        return p.getString("access");
    }
    private void clear(JSONObject p)throws Exception{
        for(String k:new String[]{"refresh_token","access","id_token","scope","expires","rotation"})p.remove(k);
        textModels=new JSONArray();save();
    }
    private void signOut()throws Exception{
        JSONObject p=current();
        try{
            JSONObject latest=p.has("rotation")?p.getJSONObject("rotation"):p;
            if(latest.has("refresh_token")){
                String data=form("token",latest.getString("refresh_token"),"token_type_hint","refresh_token","client_id",p.getString("client"));
                for(int i=0;i<2;i++)try{net.request(REVOKE,null,data,false);break;}
                catch(Exception ex){if(i==1)throw new Notice("Signed out on this phone. Couldn’t confirm revocation. Review access in ChatGPT.");}
            }
        }finally{clear(p);}
    }
    private void discoverText()throws Exception{
        stage="Load models";
        textModels=new JSONArray();
        textModels=catalog(net.request(API+"/models",access(),null,false),false);
    }
    private String checkPlan(JSONObject data,int ticket)throws Exception{
        String model=data.getString("model");
        // Refresh the list first. Cached sign-in alone does not prove live access.
        discoverText();
        if(ticket!=version.get())throw new Notice("Canceled.");
        for(int i=0;i<textModels.length();i++){
            if(model.equals(textModels.getJSONObject(i).getString("slug"))){
                stage="Test request";
                String token=access();
                if(ticket!=version.get())throw new Notice("Canceled.");
                return net.check(model,token).toString();
            }
        }
        throw new Notice("This model is no longer listed. Choose another model to test.");
    }
    private String extend(JSONObject data)throws Exception{
        stage="Design tool";
        String model=data.getString("model");
        for(int i=0;i<textModels.length();i++)if(model.equals(textModels.getJSONObject(i).getString("slug")))
            return net.request(API+"/responses",access(),toolRequest(model,data),true);
        throw new Notice("Reload the available models and choose one.");
    }
    private static int selection(JSONObject db){
        if(db==null)return -1;
        JSONArray profiles=db.optJSONArray("profiles");
        if(profiles==null)return -1;
        int current=db.optInt("selected",-1);
        if(current>=0&&profiles.optJSONObject(current)!=null)return current;
        // Recover pending registrations if approval was interrupted.
        int pending=db.optInt("pending",-1);
        if(pending>=0&&profiles.optJSONObject(pending)!=null)return pending;
        for(int i=profiles.length()-1;i>=0;--i){
            JSONObject p=profiles.optJSONObject(i);
            if(p!=null&&!p.has("sub")&&p.has("client"))return i;
        }
        return -1;
    }
    private void respond(String op,String message,String reason,String result,int ticket){
        try{
            JSONArray labels=new JSONArray();
            if(db!=null)for(int i=0;i<profiles().length();i++){
                JSONObject p=profiles().getJSONObject(i);
                boolean verified=p.has("sub")&&p.has("id_token");
                labels.put(new JSONObject().put("email",p.optString("email","Account "+(i+1)))
                    .put("pending",!p.has("sub")).put("signedIn",verified)
                    .put("connected",hasPlan(p)));
            }
            JSONObject packet=new JSONObject().put("type",op).put("message",message).put("result",result)
                .put("selected",selection(db)).put("textModels",textModels).put("accounts",labels);
            if(message!=null)packet.put("stage",stage).put("reason",reason);
            String js="window.dispatchEvent(new CustomEvent('plan-result',{detail:JSON.parse("+JSONObject.quote(packet.toString())+")}))";
            main.post(()->{
                if(ticket!=version.get()||web==null)return;
                if(resumed)web.evaluateJavascript(js,null);
                else {pendingTicket=ticket;pendingResult=js;}
            });
        }catch(Exception ignored){}
    }
    private void stop(){
        version.incrementAndGet();ServerSocket s=receiver;
        if(s!=null)try{s.close();}catch(IOException ignored){}
        net.cancel();
    }
    @JavascriptInterface public void command(String op,String payload){
        if(activity==null||op==null||payload==null||payload.length()>150000)return;
        if("cancel".equals(op)||"signOut".equals(op))stop();
        final int ticket=version.get();
        worker.execute(()->{
            if(ticket!=version.get())return;
            String result=null,message=null,reason=null;
            stage="Saved accounts";
            try{
                JSONObject data=new JSONObject(payload);
                if(!op.equals("cancel"))load();
                switch(op){
                    case "status":case "cancel":break;
                    case "login":
                        signingIn=true;
                        try{login(data.getInt("index"),ticket,data.optBoolean("consent",false));}
                        finally{signingIn=false;}
                        break;
                    case "usage":stage="Usage";showUsage(ticket);break;
                    case "select":select(data.getInt("index"));break;
                    case "signOut":stage="Sign out";signOut();break;
                    case "textModels":discoverText();break;
                    case "checkPlan":result=checkPlan(data,ticket);break;
                    case "extend":result=extend(data);break;
                    default:return;
                }
            }catch(HttpFailure ex){
                message=ex.getMessage();
                reason="HTTP "+ex.code+(ex.reason.isEmpty()?"":" · "+ex.reason);
                if(stage.equals("Load models"))message="Account verified. "+message;
            }catch(Notice ex){message=ex.getMessage();reason="Action required";}
            catch(SecurityException ex){
                reason="Verification failed";message="Could not verify the selected ChatGPT account. Check the date and time on this phone and try again.";
            }catch(Exception ex){
                if(ex instanceof java.net.SocketTimeoutException||ex instanceof TimeoutException)reason="Timed out";
                else if(ex instanceof javax.net.ssl.SSLException)reason="TLS connection";
                else if(ex instanceof UnknownHostException)reason="Network name lookup";
                else if(ex instanceof org.json.JSONException)reason="Unexpected response";
                else if(ex instanceof java.security.GeneralSecurityException)reason="Android key storage or signature";
                else if(ex instanceof IOException)reason="Network or storage";
                else reason="Connection interrupted";
                message="Could not finish this step. Try again or use the connection details below.";
            }
            respond(op,message,reason,result,ticket);
        });
    }
}
