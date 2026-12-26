package studio.prism.deck;

import android.app.AlertDialog;
import android.widget.*;
import android.text.format.DateUtils;
import java.util.*;
import org.json.*;
import static studio.prism.deck.Main.*;
import static studio.prism.deck.Sample.json;

// Only windows explicitly selected for reading are copied. Live work metadata,
// file access, links, permissions and approval controls are never carried over.
final class Shelf {
    final Main a;
    JSONObject book;
    boolean busy;
    Shelf(Main a){this.a=a;}
    List<JSONObject> books(){
        ArrayList<JSONObject> out=new ArrayList<>();
        Iterator<String> it=a.pocket.records.keys();
        while(it.hasNext()){
            JSONObject item=a.pocket.get(it.next()).optJSONObject("book");
            if(item!=null)out.add(item);
        }
        Collections.sort(out,(x,y)->Long.compare(y.optLong("saved"),x.optLong("saved")));
        return out;
    }
    String tag(Pocket p,String id){return p.tag+":reading:"+Pocket.hash(id);}
    void offer(Reader r){
        if(a.demo()){a.toast("配对后可保存到本机，演示内容无需联网");return;}
        if(!a.pocket.healthy||r.items.isEmpty()||r.waiting){a.toast("请等正文载入并检查本机存储");return;}
        if(books().size()>=3&&!a.pocket.get(r.id).has("book")){a.toast("已保存 3 条，请在离线阅读中移除旧收藏");return;}
        new AlertDialog.Builder(a).setTitle("保存本页供离线阅读？")
            .setMessage("加密保留当前位置附近最多 32 条消息的节选，覆盖同一会话的旧收藏。不会保存文件、审批或权限。可在会话页的「离线」中打开。")
            .setNegativeButton("取消",null).setPositiveButton("保存到本机",(d,i)->{if(r.alive())save(r);}).show();
    }
    void save(Reader r){
        if(busy||r.items.isEmpty()||!r.alive())return;
        int index=Math.max(0,Math.min(r.rows.size()-1,r.feed.getFirstVisiblePosition()-1));
        long offset=r.rows.get(index).optLong("id");
        int at=0;while(at<r.items.size()-1&&r.items.get(at).optLong("id")<offset)at++;
        int first=Math.max(0,Math.min(at-6,r.items.size()-32));
        JSONArray rows=new JSONArray();
        for(int i=first;i<Math.min(r.items.size(),first+32);i++)rows.put(r.items.get(i));
        JSONObject meta=json("identity",r.id,"key",r.key,"title",a.topic().optString("title"),
            "agent",r.agent,"project",a.proj().optString("name"),"count",rows.length(),"saved",System.currentTimeMillis());
        String raw=json("meta",meta,"rows",rows,"offset",offset,"y",r.top(),"width",r.feed.getWidth(),"font",r.font,
            "expanded",r.opened.contains(offset)).toString();
        Pocket p=a.pocket;String key=tag(p,r.id);
        if(p.prefs==null||!p.healthy)return;
        busy=true;
        Pocket.disk.execute(()->{
            boolean ok=false;
            try{
                String sealed=Pocket.seal(p.key,key,raw);
                synchronized(p){if(!p.detached)ok=p.prefs.edit().putString(key,sealed).commit();}
            }catch(Exception ignored){}
            final boolean wrote=ok;
            a.main.post(()->{
                busy=false;if(a.pocket!=p||p.detached||a.isDestroyed())return;
                if(!wrote){a.toast("保存未完成，请检查存储空间");return;}
                p.put(r.id,"book",meta);
                p.flush(success->{
                    if(a.screen==1||a.screen==9)a.render();
                    a.toast(success?"已加密保存到离线阅读":"离线索引未保存");
                });
            });
        });
    }
    void read(JSONObject meta){
        if(busy)return;
        Pocket p=a.pocket;String id=meta.optString("identity"),key=tag(p,id);
        int view=a.renderId;busy=true;
        Pocket.disk.execute(()->{
            JSONObject decoded=null;
            try{decoded=new JSONObject(Pocket.unseal(p.key,key,p.prefs.getString(key,"")));}catch(Exception ignored){}
            JSONObject obj=decoded;
            a.main.post(()->{
                busy=false;if(a.pocket!=p||view!=a.renderId||a.isDestroyed())return;
                if(obj==null||!id.equals(obj.optJSONObject("meta").optString("identity"))){a.toast("原文不可用，请联网后重新收藏");return;}
                book=obj;a.parent=9;a.selected=meta.optString("key");a.nav(4);
            });
        });
    }
    JSONObject project(){
        JSONObject t=book.optJSONObject("meta");
        return json("key","local","name",t.optString("project"),"threads",new JSONArray().put(t));
    }
    void remove(JSONObject meta){
        if(busy)return;
        String id=meta.optString("identity");
        new AlertDialog.Builder(a).setTitle("移除离线收藏？").setMessage("仅移除本机收藏的消息，保留草稿和电脑原文。")
            .setNegativeButton("保留",null).setPositiveButton("移除",(d,i)->{
                if(busy)return;
                Pocket p=a.pocket;p.prefs.edit().remove(tag(p,id)).apply();
                p.get(id).remove("book");p.flush(null);a.render();
            }).show();
    }
    void show(){
        a.empty(a.content,"仅保存在这台手机 · 最多 3 条会话\n打开的是收藏时的内容，不会提交操作。");
        for(JSONObject t:books()){
            LinearLayout card=a.panel(),row=a.row();
            row.addView(a.brandMark(Presence.AgentKind.from(t.optString("agent")).markId, false), a.dp(30), a.dp(30)); a.space(row, 9);
            a.stretch(row,a.trim(a.text(t.optString("project")+" / "+t.optString("agent"),14,INK,true),1));
            TextView drop=a.pad(a.text("移除",13,SALMON,false),8,12);drop.setOnClickListener(v->remove(t));row.addView(drop);
            card.addView(row,W,H);a.gap(card,7);
            card.addView(a.trim(a.text(t.optString("title"),17,INK,true),2));a.gap(card,10);
            String age=DateUtils.getRelativeTimeSpanString(t.optLong("saved"),System.currentTimeMillis(),60000).toString();
            if(System.currentTimeMillis()-t.optLong("saved")<60000)age="刚刚";
            card.addView(a.text(t.optInt("count")+" 条节选  ·  "+age+"保存",13,LIME,false));
            a.action(card,()->read(t),CARD,17);a.content.addView(card,W,H);a.gap(a.content,12);
        }
        if(books().isEmpty())a.empty(a.content,"联网打开会话，在「•••」选择「保存本页供离线阅读」。");
    }
}