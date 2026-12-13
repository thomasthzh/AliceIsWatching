package studio.prism.deck;

import android.net.Uri;
import java.util.*;
import org.json.*;
import static studio.prism.deck.Sample.json;

// Index metadata lives only for this pairing. The server sends upserts and
// deletions; never use a project name, display position or timestamp as an ID.
final class Library {
    private final Map<String,JSONObject> rows=new LinkedHashMap<>();
    private final Map<String,JSONObject> groups=new LinkedHashMap<>();
    private String epoch="";
    private long cursor;
    private JSONObject info;
    void clear(){
        rows.clear();groups.clear();epoch="";cursor=0;info=null;
    }
    String path(){
        return epoch.isEmpty()?"home":"home?library="+Uri.encode(epoch)+"&cursor="+cursor;
    }
    boolean more(){return info!=null&&info.optBoolean("more");}
    boolean loading(){return more()||info!=null&&info.optBoolean("loading");}
    JSONObject project(String key){return groups.get(key);}
    JSONObject thread(String group,String key){
        JSONObject row=rows.get(key);
        return row!=null&&group.equals(row.optString("group"))?row.optJSONObject("thread"):null;
    }
    void merge(JSONObject home){
        JSONObject batch=home.optJSONObject("library");
        if(batch==null){clear();return;}
        if(batch.optBoolean("reset")||!epoch.equals(batch.optString("epoch")))clear();
        info=batch;epoch=batch.optString("epoch");cursor=batch.optLong("cursor");
        JSONArray changes=batch.optJSONArray("rows");
        if(changes!=null&&changes.length()>0){
            for(int i=0;i<changes.length();i++){
                JSONObject row=changes.optJSONObject(i);
                if(row==null)continue;
                if(row.has("gone")){rows.remove(row.optString("gone"));continue;}
                JSONObject t=row.optJSONObject("thread");
                if(t!=null&&t.optBoolean("history")&&row.has("group"))rows.put(t.optString("key"),row);
            }
            groups.clear();
            for(JSONObject row:rows.values()){
                String group=row.optString("group");
                JSONObject p=groups.get(group);
                if(p==null){
                    p=json("key",group,"name",row.optString("name"),"history",true,"threads",new JSONArray());
                    groups.put(group,p);
                }
                p.optJSONArray("threads").put(row.optJSONObject("thread"));
            }
        }
        JSONArray projects=home.optJSONArray("projects");
        for(JSONObject p:groups.values())projects.put(p);
        batch.remove("rows");
    }
    String status(){
        if(info==null)return "";
        int total=info.optInt("total"),bad=info.optInt("skipped");
        String s=loading()?"正在同步  ·  "+rows.size()+(total>0?" / "+total:"")+" 条":
            "自动发现  ·  "+rows.size()+" 条会话";
        return s+(bad>0?"  ·  "+bad+" 项暂不可读":"");
    }
    String sources(){
        if(info==null)return "";
        JSONObject counts=info.optJSONObject("counts"),detected=info.optJSONObject("detected");
        if(counts==null||detected==null)return "";
        ArrayList<String> lines=new ArrayList<>();
        for(String key:new String[]{"Codex","Antigravity","DSH"}){
            lines.add(key+"  "+(detected.optBoolean(key)?counts.optInt(key)+" 条":"未识别"));
        }
        return android.text.TextUtils.join("   ·   ",lines);
    }
}
