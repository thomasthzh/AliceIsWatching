package studio.prism.deck;

import android.content.SharedPreferences;
import android.util.Base64;
import android.os.Handler;
import android.os.Looper;
import java.util.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.*;
import static studio.prism.deck.Sample.json;

// Only user-composed text, opaque row anchors and pending-send state go to disk.
// No transcript, provider output, permission decision or approval command is persisted.
final class Pocket {
    static final ExecutorService disk=Executors.newSingleThreadExecutor();
    // The Activity may be recreated while the serial disk writer is still busy.
    static final class Pending {
        final SharedPreferences prefs; final SecretKey key; final String text;
        Pending(SharedPreferences prefs,SecretKey key,String text){this.prefs=prefs;this.key=key;this.text=text;}
    }
    static final ConcurrentMap<String,Pending> staged=new ConcurrentHashMap<>();
    final Handler main=new Handler(Looper.getMainLooper());
    final SharedPreferences prefs;
    final SecretKey key;
    final String tag;
    volatile boolean detached;
    JSONObject records=new JSONObject();
    String last="",seenHandoff="";
    final Set<String> checking=new HashSet<>(),posting=new HashSet<>();
    final Map<String,Long> lastCheck=new HashMap<>();
    boolean healthy=true;
    static String hash(String s){
        try{return Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP|Base64.URL_SAFE);}
        catch(Exception e){throw new IllegalStateException(e);}
    }
    static Pocket open(Main a){
        if(a.demo())return new Pocket(null,null,"demo");
        try{return new Pocket(a.getSharedPreferences("prism",0),a.api.key(),a.api.binding());}
        catch(Exception e){Pocket p=new Pocket(null,null,"unavailable");p.healthy=false;return p;}
    }
    Pocket(SharedPreferences p,SecretKey key,String binding){
        this.prefs=p;this.key=key;this.tag="prism-resume:"+hash(binding);
        if(p==null)return;
        Pending write=staged.get(tag);
        String saved=p.getString(tag,"");
        boolean inherit=write!=null&&write.prefs==p&&write.key.equals(key);
        if(!inherit&&saved.isEmpty())return;
        try{
            JSONObject data=new JSONObject(inherit?write.text:unseal(key,tag,saved));
            records=data.getJSONObject("records");last=data.optString("last");seenHandoff=data.optString("seenHandoff");
        }catch(Exception failure){healthy=false;}
    }
    static String seal(SecretKey key,String tag,String value)throws Exception{
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE,key);
        c.updateAAD(tag.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(c.getIV(),Base64.NO_WRAP)+"."+Base64.encodeToString(c.doFinal(value.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
    }
    static String unseal(SecretKey key,String tag,String data)throws Exception{
        String[] parts=data.split("\\.",2);
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)));
        c.updateAAD(tag.getBytes(StandardCharsets.UTF_8));
        return new String(c.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
    }
    JSONObject get(String id){JSONObject o=records.optJSONObject(id);return o==null?new JSONObject():o;}
    void put(String id,Object... kv){
        try{
            JSONObject o=get(id);
            for(int i=0;i<kv.length;i+=2)o.put((String)kv[i],kv[i+1]);
            o.put("updated",System.currentTimeMillis());records.put(id,o);
        }catch(JSONException e){throw new IllegalStateException(e);}
    }
    void rememberDraft(String id,String text){
        put(id,"draft",text.isEmpty()?null:text);
    }
    String draft(String id){return get(id).optString("draft");}
    // Persist only a fingerprint of the outstanding request, never a decision.
    static String operation(JSONObject t){
        JSONObject w=Relay.work(t);
        String state=Relay.state(t);
        if("approval".equals(state)&&!w.optString("request").isEmpty())return hash("review:"+w.optString("request"));
        if("pending".equals(state)||"running".equals(state)&&w.optBoolean("stoppable"))
            return hash(state+":"+w.optString("nonce"));
        return "";
    }
    boolean verifying(JSONObject t){
        String check=get(Relay.id(t)).optString("control");
        return !check.isEmpty()&&check.equals(operation(t));
    }
    void updated(JSONObject t){
        JSONObject rec=get(Relay.id(t));
        if(rec.has("control")&&!verifying(t)){rec.remove("control");schedule();}
    }
    boolean outstanding(String id){return !get(id).optString("nonce").isEmpty();}
    void begin(String id,String text,String nonce){put(id,"nonce",nonce,"digest",hash(text),"pendingText",text);}
    void unconfirmed(String id){
        JSONObject o=get(id);
        String original=o.optString("pendingText");
        if(!original.isEmpty()&&!original.equals(draft(id).trim())){
            if(draft(id).trim().isEmpty())rememberDraft(id,original);
            else put(id,"unsent",original);
        }
        o.remove("nonce");o.remove("digest");o.remove("pendingText");
    }
    boolean confirm(String id,String nonce){
        JSONObject o=get(id);
        if(nonce.isEmpty()||!o.optString("nonce").equals(nonce))return false;
        if(hash(draft(id).trim()).equals(o.optString("digest")))o.remove("draft");
        o.remove("nonce");o.remove("digest");o.remove("pendingText");return true;
    }
    interface Saved{void done(boolean ok);}
    final Runnable later=()->flush(null);
    void schedule(){main.removeCallbacks(later);main.postDelayed(later,550);}
    void flush(Saved cb){
        main.removeCallbacks(later);
        if(detached||prefs==null||!healthy){if(cb!=null)cb.done(false);return;}
        String text=json("records",records,"last",last,"seenHandoff",seenHandoff).toString();
        Pending write=new Pending(prefs,key,text);
        staged.put(tag,write);
        disk.execute(()->{
            boolean ok=false;
            try{
                String value=seal(key,tag,text);
                synchronized(this){if(!detached)ok=prefs.edit().putString(tag,value).commit();}
            }catch(Exception ignored){}
            staged.remove(tag,write);
            boolean wrote=ok;
            main.post(()->{if(!detached){healthy=wrote;if(cb!=null)cb.done(wrote);}});
        });
    }
    synchronized void detach(){detached=true;staged.remove(tag);main.removeCallbacks(later);}
}
