package studio.prism.deck;

import android.app.AlertDialog;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;
import static studio.prism.deck.Main.*;
import static studio.prism.deck.Sample.json;

// Remote matches carry the same identity and row proof as desktop handoffs.
final class Discover {
    final Main a;
    final ArrayList<JSONObject> hits=new ArrayList<>();
    String query="",agent="",cursor="";
    int slot,skipped,serial;
    long before;
    boolean more,waiting;
    String error="";
    Discover(Main a){this.a=a;}
    void clear(){
        serial++;hits.clear();query=agent=cursor=error="";slot=skipped=0;before=0;waiting=more=false;
    }
    void choose(){
        EditText input=a.input("关键词、代码或短语");
        if(a.screen==8)input.setText(query);
        new AlertDialog.Builder(a).setTitle("搜索会话").setView(input)
            .setNegativeButton("取消",null)
            .setNeutralButton("筛选标题",(d,i)->{
                a.sessionSearch=input.getText().toString().trim();a.relay.only=false;a.nav(1);
            }).setPositiveButton("查正文",(d,i)->start(input.getText().toString().trim())).show();
    }
    void start(String q){
        if(q.isEmpty()){a.toast("请输入关键词");return;}
        if(!a.demo()&&(a.offline||!a.home.optBoolean("search"))){a.toast("搜索电脑正文需连接 1.0 网关，离线收藏可在本机查找");return;}
        clear();query=q;agent=new String[]{"","Codex","Antigravity","DSH Go"}[a.filter];
        a.scrollY.put("8:",0);a.nav(8);load(5);
    }
    JSONObject[] resolve(String id){
        for(JSONObject[] row:a.topics())if(!row[1].optBoolean("invalid")&&Relay.id(row[1]).equals(id))return row;
        return null;
    }
    JSONObject examples(){
        JSONArray list=new JSONArray();
        for(JSONObject[] row:a.topics()){
            JSONObject t=row[1];if(!agent.isEmpty()&&!agent.equals(t.optString("agent")))continue;
            String key=t.optString("key");
            for(int page=96;page>0;page-=32){
                JSONArray data=Sample.page(key,page).optJSONArray("list");
                for(int i=data.length()-1;i>=0;i--){
                    JSONObject m=data.optJSONObject(i);
                    if(!m.optString("text").toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT)))continue;
                    list.put(json("identity",Relay.id(t),"offset",m.optLong("id"),"mark",m.optString("mark"),
                        "excerpt",m.optString("text"),"role",m.optString("role")));
                    if(list.length()>=32)return json("hits",list);
                }
            }
        }
        return json("hits",list);
    }
    void load(int retries){
        if(waiting||a.screen!=8)return;
        final int ticket=++serial;
        waiting=true;error="";a.render();
        Main.Answer done=(o,e)->{
            if(ticket!=serial)return;
            waiting=false;
            if(e!=null)error=e;
            else{
                JSONArray list=o.optJSONArray("hits");
                for(int i=0;i<list.length();i++)hits.add(list.optJSONObject(i));
                slot=o.optInt("slot");before=o.optLong("before");cursor=o.optString("identity");
                skipped+=o.optInt("skipped");more=o.optBoolean("more");
                if(a.screen==8&&more&&list.length()==0&&retries>0){load(retries-1);return;}
            }
            if(a.screen==8)a.render();
        };
        if(a.demo())done.done(examples(),null);
        else a.request("search",json("query",query,"agent",agent,"slot",slot,"before",before,"identity",cursor),done);
    }
    void jump(JSONObject hit){
        JSONObject[] target=resolve(hit.optString("identity"));
        if(target==null){a.toast("原会话已变化，请重新搜索");return;}
        if(a.offline){a.toast("电脑离线，连接后再打开原文");return;}
        a.relay.desktop=json("identity",Relay.id(target[1]),"offset",hit.optLong("offset"),"mark",hit.optString("mark"),
            "query",query,"deep",hit.optBoolean("deep"),"excerpt",hit.optString("excerpt"));
        a.openChat(target[0],target[1]);
    }
    void show(){
        LinearLayout dest=a.content;
        LinearLayout bar=a.row();
        a.stretch(bar,a.trim(a.text("“"+query+"”",18,INK,true),2));
        TextView edit=a.pad(a.text("换个词",14,LIME,true),7,12);edit.setOnClickListener(v->choose());bar.addView(edit);
        dest.addView(bar,W,H);
        dest.addView(a.text((agent.isEmpty()?"全部来源":agent)+"  ·  "+hits.size()+" 条命中"+(skipped==0?"":"  ·  "+skipped+" 条记录不可读"),13,SUB,false));
        a.gap(dest,17);
        Rich rich=new Rich(a,15,LIME,true,query);
        HashMap<String,JSONObject[]> index=new HashMap<>();
        for(JSONObject[] row:a.topics())if(!row[1].optBoolean("invalid"))index.put(Relay.id(row[1]),row);
        for(JSONObject hit:hits){
            JSONObject[] row=index.get(hit.optString("identity"));if(row==null)continue;
            JSONObject t=row[1];
            LinearLayout card=a.panel(),head=a.row();
            head.addView(a.icon(Marks.icon(t.optString("agent")),SUB),a.dp(23),a.dp(23));a.space(head,8);
            a.stretch(head,a.trim(a.text(row[0].optString("name")+"  /  "+t.optString("agent"),13,SUB,true),1));
            head.addView(a.text(hit.optString("role").equals("me")?"提问":hit.optString("role").equals("activity")?"工具":"回复",12,LIME,false));
            card.addView(head,W,H);a.gap(card,10);
            card.addView(a.trim(a.text(t.optString("title"),16,INK,true),1));a.gap(card,6);
            TextView excerpt=a.trim(a.text("",15,INK,false),4);
            String raw=hit.optString("excerpt");
            String clean=raw.replaceAll("(?m)^#{1,5}\\s+","").replace("**","").replace("```","").replaceAll("\\s+"," ").trim();
            if(!clean.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT)))clean=raw;
            android.text.SpannableStringBuilder text=new android.text.SpannableStringBuilder(clean);
            rich.mark(text);excerpt.setText(text);card.addView(excerpt,W,H);
            a.action(card,()->jump(hit),CARD,16);dest.addView(card,W,H);a.gap(dest,12);
        }
        if(waiting)a.empty(dest,"正在查找正文…");
        else if(!error.isEmpty()||more){
            if(!error.isEmpty())a.empty(dest,error);
            if(hits.size()<160)dest.addView(a.button(error.isEmpty()?"继续搜索":"重试",false,()->load(5)),W,H);
            else a.empty(dest,"结果较多，请缩小搜索范围");
        }else if(hits.isEmpty())a.empty(dest,"所选会话中没有找到该内容");
    }
}