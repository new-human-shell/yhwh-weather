package app.optagent;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.util.Arrays;
import android.util.Base64;
import javax.net.ssl.HttpsURLConnection;

/** Public client for the locally running app. No app key or embedded login.
 * https://developers.openai.com/siwc/token-sharing-open-source/sign-in */
final class PlanProtocol {
    static final String ISSUER = "https://auth.openai.com";
    static final String TOKEN = ISSUER + "/api/accounts/oauth/token";
    static final String API = "https://api.openai.com/v1";
    static final String GRANT = "chatgpt.tokens.use.direct";
    static final String SCOPE = "openid profile email offline_access resource.invoke " + GRANT;
    static class Notice extends Exception {
        Notice(String s) {super(s);}
    }
    static final class HttpFailure extends Notice {
        final int code;
        final String reason;
        HttpFailure(int code) {this(code,"");}
        HttpFailure(int code,String reason) {
            super(explain(code,reason));this.code=code;this.reason=reason;
        }
        boolean unusableRefresh(){
            return Arrays.asList("invalid_grant","invalid_refresh_token","token_expired",
                "refresh_token_expired","refresh_token_invalidated","refresh_token_reused").contains(reason);
        }
        private static String explain(int code,String reason) {
            switch(reason){
                case "invalid_grant":return "This approval expired or was already used. Retry sign-in with this account.";
                case "invalid_client":return "OpenAI did not recognize this registration. Try Add account to start a new registration.";
                case "subscription_sharing_user_not_eligible":return "ChatGPT plan access is unavailable for this account or workspace. Choose a different account or continue offline.";
                case "subscription_sharing_usage_unavailable":return "ChatGPT could not check usage. Please try again later.";
                case "subscription_sharing_unsupported_capability":return "This model could not accept the request. Try another model.";
                case "chatpass_v2_scope_not_authorized":case "chatpass_v2_invalid_authorization_context":
                    return "This account has not authorized that operation. Check plan permissions in ChatGPT.";
                case "invalid_scope":return "OpenAI did not approve the requested plan permissions.";
            }
            return code==401 ? "This connection needs renewing. Reconnect this account." :
                code==429 ? "Check your ChatGPT limits in Manage usage, or try again later." :
                code==403 ? "OpenAI declined access. Check plan and workspace permissions in ChatGPT." :
                code==400 ? "OpenAI could not accept this request. See the connection step below." :
                "OpenAI is unavailable right now. Continue offline or try again.";
        }
    }
    // Never forward error bodies, arbitrary error codes, login hints or URLs to the UI.
    static String errorCode(String body) {
        try {
            JSONObject o=new JSONObject(body);
            // Streaming response.failed wraps the same error under response.error.
            JSONObject event=o.optJSONObject("response");
            if(event!=null && event.has("error"))o=event;
            JSONObject nested=o.optJSONObject("error");
            String v=nested==null?o.optString("error",o.optString("code")):
                nested.optString("code",nested.optString("type"));
            switch(v){
                case "invalid_grant":case "invalid_client":case "invalid_scope":
                case "invalid_refresh_token":case "token_expired":case "refresh_token_expired":
                case "refresh_token_invalidated":case "refresh_token_reused":
                case "subscription_sharing_user_not_eligible":case "subscription_sharing_usage_unavailable":
                case "subscription_sharing_unsupported_capability":case "subscription_sharing_invalid_user":
                case "subscription_sharing_usage_limit_exceeded":case "subscription_sharing_route_not_supported":
                case "chatpass_v2_scope_not_authorized":case "chatpass_v2_invalid_authorization_context":
                case "access_denied":case "invalid_request":return v;
            }
        } catch(Exception ignored){}
        return "";
    }
    static String readFailure(InputStream input){
        if(input==null)return "";
        try(InputStream stream=input){
            byte[] raw=new byte[32768];int count=0,n;
            while(count<raw.length&&(n=stream.read(raw,count,raw.length-count))>0)count+=n;
            return errorCode(new String(raw,0,count,StandardCharsets.UTF_8));
        }catch(Exception ignored){return "";}
    }
    static JSONArray catalog(String response)throws Exception{
        return catalog(response,true);
    }
    static JSONArray catalog(String response,boolean image)throws Exception{
        JSONObject body=new JSONObject(response);
        JSONArray list=body.optJSONArray("models");
        boolean standard=list==null;
        if(standard)list=body.optJSONArray("data");
        if(list==null)throw new Notice("OpenAI returned an unfamiliar model list. Reload models or continue offline.");
        JSONArray models=new JSONArray();
        for(int i=0;i<list.length();i++){
            JSONObject item=list.optJSONObject(i);
            if(item==null||!"list".equals(item.optString("visibility",standard?"list":"")))continue;
            JSONArray modes=item.optJSONArray("input_modalities");
            if(modes!=null&&modes.length()>0&&!modes.toString().contains(image?"\"image\"":"\"text\""))continue;
            String slug=item.optString("slug",item.optString("id",""));
            if(slug.isEmpty()||slug.length()>150)continue;
            if(standard&&modes==null){
                String name=slug.toLowerCase(Locale.ROOT);
                if(!name.startsWith("gpt-")||name.matches(".*(image|audio|transcrib|realtime|tts|search|instruct).*"))continue;
            }
            models.put(new JSONObject().put("slug",slug).put("display",item.optString("display_name",slug)));
        }
        if(models.length()==0)throw new Notice("No compatible model is available for this account. Try another account or continue offline.");
        return models;
    }
    static String form(String... values) throws Exception {
        StringBuilder out = new StringBuilder();
        for(int i=0;i<values.length;i+=2) {
            if(values[i+1]==null) continue;
            if(out.length()>0)out.append('&');
            out.append(values[i]).append('=').append(URLEncoder.encode(values[i+1],"UTF-8"));
        }
        return out.toString();
    }
    static byte[] bytes(String s) {return s.getBytes(StandardCharsets.UTF_8);}
    static String url64(byte[] b){return Base64.encodeToString(b,Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);}
    static byte[] decode(String s){if(!s.matches("[A-Za-z0-9_-]+={0,2}"))throw new SecurityException();return Base64.decode(s,Base64.URL_SAFE|Base64.NO_WRAP);}
    static JSONObject json(byte[] b) throws Exception {return new JSONObject(new String(b,StandardCharsets.UTF_8));}
    static JSONObject claims(String token,String client,String nonce,JSONArray keys,long now) throws Exception {
        if(nonce==null||nonce.isEmpty())throw new SecurityException();
        return verifyId(token,client,nonce,keys,now);
    }
    // Refresh has no browser challenge. Bind a newly signed token to the
    // already verified registration and subject instead.
    static JSONObject refreshClaims(String token,String client,String subject,JSONArray keys,long now)throws Exception{
        JSONObject id=verifyId(token,client,null,keys,now);
        if(subject==null||!subject.equals(id.getString("sub")))throw new SecurityException();
        return id;
    }
    private static JSONObject verifyId(String token,String client,String nonce,JSONArray keys,long now)throws Exception{
        String[] v=token.split("\\.",-1);
        if(v.length!=3 || client.isEmpty())throw new SecurityException();
        JSONObject header=json(decode(v[0]));
        if(!"RS256".equals(header.getString("alg")))throw new SecurityException();
        String kid=header.getString("kid");
        boolean good=false;
        for(int i=0;i<keys.length();i++) {
            JSONObject k=keys.getJSONObject(i);
            if(!"RSA".equals(k.optString("kty")) || !kid.equals(k.optString("kid")) ||
                    !"sig".equals(k.optString("use","sig")) || !"RS256".equals(k.optString("alg","RS256")))continue;
            Signature sig=Signature.getInstance("SHA256withRSA");
            sig.initVerify(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(
                    new BigInteger(1,decode(k.getString("n"))),new BigInteger(1,decode(k.getString("e"))))));
            sig.update(bytes(v[0]+"."+v[1]));
            if(sig.verify(decode(v[2]))) {good=true;break;}
        }
        if(!good)throw new SecurityException();
        JSONObject id=json(decode(v[1]));
        JSONArray aud=id.optJSONArray("aud");
        boolean intended=aud==null && client.equals(id.optString("aud"));
        if(aud!=null) for(int i=0;i<aud.length();i++) intended |= client.equals(aud.optString(i));
        if(!intended || !ISSUER.equals(id.getString("iss")) || id.getLong("exp")<=now ||
                id.optLong("nbf",0)>now+60 || id.getLong("iat")>now+90 ||
                (nonce!=null&&!nonce.equals(id.opt("nonce"))) || !(id.opt("sub") instanceof String) ||
                id.getString("sub").isEmpty() ||
                ((id.has("azp") || (aud!=null&&aud.length()>1)) && !client.equals(id.optString("azp"))))
            throw new SecurityException();
        return id;
    }
    static boolean granted(String scope){
        return Arrays.asList(scope.trim().split("\\s+")).contains(GRANT);
    }
    // Parse into a fresh record. Identity-only sign-in is valid, but it
    // cannot authorize inference. On refresh only, omitted scope is unchanged.
    static JSONObject credentials(JSONObject r,String priorScope,long now)throws Exception{
        boolean rotating=priorScope!=null;
        Object permissions=r.has("scope")?r.opt("scope"):priorScope;
        if(!(permissions instanceof String))throw new Notice("The granted permissions were missing. Sign in again.");
        String scope=(String)permissions;
        boolean offline=Arrays.asList(scope.trim().split("\\s+")).contains("offline_access");
        JSONObject fields=new JSONObject().put("scope",scope);
        if(r.has("id_token")){
            if(!(r.opt("id_token") instanceof String)||r.getString("id_token").isEmpty())throw new SecurityException();
            fields.put("id_token",r.getString("id_token"));
        }else if(!rotating)throw new SecurityException();
        if(r.isNull("access_token")){
            if(rotating||offline||granted(scope))throw new Notice("The requested access was missing. Sign in again.");
            return fields;
        }
        if(!"Bearer".equalsIgnoreCase(r.optString("token_type",""))||
           !(r.opt("access_token") instanceof String)||r.getString("access_token").isEmpty()||
           !(r.opt("expires_in") instanceof Number)||r.getLong("expires_in")<=0||
           r.getLong("expires_in")>Long.MAX_VALUE-now)throw new SecurityException();
        fields.put("access",r.getString("access_token")).put("expires",now+r.getLong("expires_in"));
        if(r.opt("refresh_token") instanceof String&&!r.getString("refresh_token").isEmpty())
            fields.put("refresh_token",r.getString("refresh_token"));
        else if(rotating||offline)throw new Notice("Renewal credentials were missing. Sign in again.");
        return fields;
    }
    private volatile HttpsURLConnection running;
    void cancel(){HttpsURLConnection c=running;if(c!=null)c.disconnect();}
    String request(String endpoint,String access,String body,boolean events) throws Exception {
        return request(endpoint,access,body,events,null);
    }

    // This check never sends a saved prompt, snippet or any local readings.
    static String checkBody(String model,String challenge)throws Exception{
        return toolRequest(model,new JSONObject()
            .put("instructions","Echo the user's short code exactly, without punctuation or formatting.")
            .put("input",challenge));
    }
    static void verifyEcho(String reply,String challenge)throws Notice{
        if(!challenge.equals(reply.trim()))
            throw new Notice("The reply did not match the test code. This request may still count toward usage.");
    }
    JSONObject check(String model,String access)throws Exception{
        String challenge="TEST-"+java.util.UUID.randomUUID().toString().substring(0,8);
        JSONObject receipt=new JSONObject().put("model",model);
        String reply=request(API+"/responses",access,checkBody(model,challenge),true,receipt);
        verifyEcho(reply,challenge);
        return receipt.put("completedAt",System.currentTimeMillis()).put("matched",true);
    }

    private String request(String endpoint,String access,String body,boolean events,JSONObject receipt) throws Exception {
        if(!(endpoint.equals(TOKEN)||endpoint.equals(ISSUER+"/.well-known/jwks.json")||
            endpoint.equals(ISSUER+"/api/accounts/oauth/revoke")||endpoint.equals(API+"/models")||
            endpoint.equals(API+"/responses"))) throw new SecurityException();
        if(access!=null && !endpoint.startsWith(API+"/"))throw new SecurityException();
        HttpsURLConnection c=(HttpsURLConnection)new URL(endpoint).openConnection();
        running=c;
        try{
            c.setConnectTimeout(15000); c.setReadTimeout(events?90000:22000);
            c.setUseCaches(false); c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent",AgentActivity.APP_NAME.replaceAll("[^a-zA-Z0-9_-]","")+"/"+AgentActivity.APP_VERSION+" (Android)");
            c.setRequestProperty("Accept",events?"text/event-stream":"application/json");
            if(access!=null)c.setRequestProperty("Authorization","Bearer "+access);
            if(body!=null) {
                c.setRequestMethod("POST");c.setDoOutput(true);
                c.setRequestProperty("Content-Type",events?"application/json":"application/x-www-form-urlencoded");
                byte[] data=bytes(body);c.setFixedLengthStreamingMode(data.length);
                try(OutputStream os=c.getOutputStream()){os.write(data);}
            }
            int code=c.getResponseCode();
            if(code==204&&endpoint.endsWith("/revoke"))return "";
            if(code!=200)throw new HttpFailure(code,readFailure(c.getErrorStream()));
            try(InputStream stream=c.getInputStream()){
                if(events){
                    if(receipt!=null){
                        String id=c.getHeaderField("x-request-id");
                        if(id!=null&&id.matches("[A-Za-z0-9_:-]{1,128}"))receipt.put("requestId",id);
                    }
                    return events(new BufferedReader(new InputStreamReader(stream,StandardCharsets.UTF_8)),receipt);
                }
                ByteArrayOutputStream buf=new ByteArrayOutputStream();byte[] part=new byte[8192];
                for(int n;(n=stream.read(part))!=-1;){
                    if(buf.size()+n>4194304)throw new IOException();
                    buf.write(part,0,n);
                }
                return buf.toString("UTF-8");
            }
        }finally{c.disconnect();running=null;}
    }

    // A terminal response may carry the complete output even when the stream
    // sent only part of its text as deltas. Read assistant text in output order.
    // Older responses without an output array keep their accumulated deltas.
    static String completedText(JSONObject response, StringBuilder deltas) throws Notice {
        JSONArray output = response == null ? null : response.optJSONArray("output");
        StringBuilder result = deltas;
        if (output != null) {
            result = new StringBuilder();
            for (int i = 0; i < output.length(); i++) {
                JSONObject item = output.optJSONObject(i);
                if (item == null || !"message".equals(item.optString("type"))
                        || !"assistant".equals(item.optString("role"))) continue;
                JSONArray content = item.optJSONArray("content");
                if (content == null) continue;
                for (int j = 0; j < content.length(); j++) {
                    JSONObject part = content.optJSONObject(j);
                    if (part == null || !"output_text".equals(part.optString("type"))) continue;
                    Object value = part.opt("text");
                    if (!(value instanceof String)) continue;
                    String text = (String)value;
                    if (text.length() > 66000 - result.length())
                        throw new Notice("The reply was too long. Try asking for a smaller change.");
                    result.append(text);
                }
            }
        }
        if (result.length() == 0) throw new Notice("No suggestion returned. Try another model.");
        return result.toString();
    }

    static String events(BufferedReader br)throws Exception{
        return events(br,null);
    }
    static String events(BufferedReader br,JSONObject receipt)throws Exception{
        StringBuilder text=new StringBuilder(), data=new StringBuilder();
        int received=0;
        for(;;){
            String s=br.readLine();
            if(s!=null){
                received+=s.length();if(received>4000000)throw new IOException();
                if(s.startsWith("data:"))data.append(s.substring(5).trim()).append('\n');
                if(!s.isEmpty())continue;
            }
            if(data.length()>0){
                String value=data.toString().trim();data.setLength(0);
                if(value.equals("[DONE]"))break;
                JSONObject event=new JSONObject(value);
                String type=event.optString("type");
                if(type.equals("response.output_text.delta"))text.append(event.optString("delta"));
                if(text.length()>66000)throw new Notice("The reply was too long. Try asking for a smaller change.");
                if(type.equals("response.completed")){
                    JSONObject response=event.optJSONObject("response");
                    if(response!=null){
                        if(!"completed".equals(response.optString("status","completed")))
                            throw new Notice("The model did not complete this request.");
                        // Token counts do not identify a plan or credit charge.
                        JSONObject usage=response.optJSONObject("usage");
                        if(receipt!=null&&usage!=null){
                            for(String key:new String[]{"input_tokens","output_tokens","total_tokens"}){
                                Object n=usage.opt(key);
                                if((n instanceof Integer||n instanceof Long)&&usage.getLong(key)>=0)
                                    receipt.put(key,n);
                            }
                        }
                    }
                    return completedText(response,text);
                }
                if(type.equals("error")||type.equals("response.failed")||type.equals("response.incomplete")){
                    String code=errorCode(value);
                    if(code.equals("subscription_sharing_usage_unavailable"))throw new HttpFailure(503,code);
                    if(value.contains("subscription_sharing_usage"))throw new HttpFailure(429,code);
                    if(!code.isEmpty())throw new HttpFailure(400,code);
                    throw new Notice("The request stopped. Try another model or continue offline.");
                }
            }
            if(s==null)break;
        }
        throw new Notice("The request was interrupted. No changes applied.");
    }

    static String toolRequest(String model,JSONObject data)throws Exception{
        String rules=data.getString("instructions");
        String message=data.getString("input");
        if(model.length()>150||rules.isEmpty()||rules.length()>49000||
           message.isEmpty()||message.length()>74000)throw new Notice("Try a shorter request.");
        return new JSONObject().put("model",model).put("instructions",rules)
            .put("input",new JSONArray().put(new JSONObject().put("role","user").put("content",message)))
            .put("store",false).put("stream",true).toString();
    }
}
