package studio.prism.deck;
import android.widget.*;
import android.view.*;
import java.util.*;
import org.json.*;
import static studio.prism.deck.Main.*;

final class Relay {
    final Main a;
    LinearLayout host;
    boolean only;
    JSONObject desktop;
    String signature="";
    Relay(Main a){this.a=a;}
    static JSONObject work(JSONObject t){JSONObject w=t.optJSONObject("work");return w==null?new JSONObject():w;}
    static String id(JSONObject t){return t.optString("identity",t.optString("key"));}
    static String state(JSONObject t){return work(t).optString("state");}
    static boolean overdue(JSONObject w){
        return w.optLong("deadline")>0&&w.optLong("deadline")<=System.currentTimeMillis();
    }
    static String left(JSONObject w){
        long end=w.optLong("deadline");if(end==0)return "";
        long s=Math.max(0,(end-System.currentTimeMillis()+999)/1000);
        return String.format(Locale.ROOT,"%d:%02d",s/60,s%60);
    }
    static boolean desktopOpen(JSONObject t){return "open".equals(t.optString("turn"))&&!"running".equals(state(t))&&!"approval".equals(state(t));}
    static boolean uncertain(JSONObject t){
        return t.optString("mode").equals("resume")&&!"closed".equals(t.optString("turn"))&&
          !"open".equals(t.optString("turn"))&&!"running".equals(state(t))&&!"approval".equals(state(t));
    }
    static boolean approval(JSONObject t){return state(t).equals("approval")&&!overdue(work(t));}
    boolean draft(JSONObject t){return !a.pocket.draft(id(t)).trim().isEmpty();}
    String category(JSONObject t){
        if(t.optBoolean("invalid"))return "需重选";
        if(a.pocket.verifying(t))return "操作待核对";
        if(approval(t))return "等你审批";
        if(a.pocket.outstanding(id(t)))return "待核对";
        if(desktopOpen(t))return "电脑轮次未结束";
        if(uncertain(t))return "电脑状态待确认";
        switch(state(t)){
            case "approval":return "审批到期";
            case "pending":return overdue(work(t))?"待发过期":"待领取";
            case "running":return "手机发起 · 执行中";
            case "delivering":return "交接中";
            case "handed":return "已交给 Hook";
            case "error":return "需检查";
            case "expired":return "已过期";
        }
        if("queue".equals(t.optString("mode")))return t.has("hookAt")?"可排队":"未见 Hook";
        if("resume".equals(t.optString("mode")))return "可申请续聊";
        if(t.optString("agent").equals("DSH"))return t.has("dshWeb")?"打开 DSH Web":"查看任务与交付";
        return "只读";
    }
    int rank(JSONObject t){
        if(t.optBoolean("invalid"))return 9;
        if(a.pocket.verifying(t))return 1;
        if(approval(t))return 0;
        if(a.pocket.outstanding(id(t)))return 1;
        if(state(t).equals("error")||state(t).equals("expired"))return 2;
        if(state(t).equals("pending")&&!overdue(work(t)))return 3;
        return 9;
    }
    boolean changed(JSONObject t){
        String seen=a.pocket.get(id(t)).optString("seen");
        return !seen.isEmpty()&&!t.optString("tail").isEmpty()&&!seen.equals(t.optString("tail"));
    }
    void mount(){
        host=a.pad(a.col(),20,0);a.root.addView(host,W,H);signature="";
    }
    void update(){
        if(host==null||a.screen!=1)return;
        ArrayList<JSONObject[]> worklist=new ArrayList<>();
        JSONObject mark=a.home.optJSONObject("handoff");
        JSONObject[] jump=mark!=null&&!mark.optString("created").equals(a.pocket.seenHandoff)?a.indexed(mark.optString("identity")):null;
        JSONObject[] previous=a.indexed(a.pocket.last);
        if(jump!=null&&jump[1].optBoolean("invalid"))jump=null;
        if(previous!=null&&previous[1].optBoolean("invalid"))previous=null;
        for(JSONObject[] z:a.interactive){
            JSONObject t=z[1];
            if(t.optBoolean("invalid"))continue;
            if(rank(t)<9)worklist.add(z);
        }
        Collections.sort(worklist,(x,y)->{
            int rank=Integer.compare(rank(x[1]),rank(y[1]));if(rank!=0)return rank;
            return Long.compare(work(x[1]).optLong("deadline",Long.MAX_VALUE),work(y[1]).optLong("deadline",Long.MAX_VALUE));
        });
        if(only&&worklist.isEmpty())only=false;
        JSONObject[] urgent=worklist.isEmpty()?null:worklist.get(0);
        boolean normal=a.filter==0&&a.sessionSearch.isEmpty()&&!only;
        JSONObject[] other=normal?(jump!=null?jump:previous):null;
        if(other==urgent&&jump==null)other=null;
        String sig=a.offline+"|"+only+"|"+worklist.size()+"|"+(urgent==null?"":urgent[1].toString()+left(work(urgent[1])))+"|"+(other==null?"":other[1].toString()+draft(other[1]))+"|"+(jump!=null?mark:"");
        if(sig.equals(signature))return;
        signature=sig;host.removeAllViews();
        if(urgent!=null){
            JSONObject t=urgent[1],w=work(t);String title=category(t);
            String detail=t.optString("title");
            if(approval(t)){
                String s=w.optString("review");int idx=s.indexOf("\n\n");
                detail=idx<0?detail:s.substring(idx+2).split("\n",2)[0];
            }
            LinearLayout zone=a.pad(a.col(),14,10);zone.setBackground(a.shape(0xff29211e,16));
            LinearLayout head=a.row();String time=left(w);
            a.stretch(head,a.trim(a.text(title+(time.isEmpty()?"":"   "+time),15,SALMON,true),1));
            TextView all=a.pad(a.text(only?"显示全部":"待处理  "+worklist.size()+"  ›",13,SALMON,true),4,7);
            all.setOnClickListener(v->{only=!only;a.filter=0;a.sessionSearch="";a.render();});
            head.addView(all);zone.addView(head,W,H);
            zone.addView(a.trim(a.text(t.optString("agent")+"  /  "+urgent[0].optString("name")+"  ·  "+detail,14,INK,false),1));
            a.gap(zone,4);
            zone.setOnClickListener(v->{
                a.openChat(urgent[0],t);
                if(a.reader!=null&&approval(t)&&!a.pocket.verifying(t)&&!a.offline)a.reader.sendPressed();
            });
            host.addView(zone,W,H);a.gap(host,8);
        }
        if(other!=null){
            JSONObject[] target=other;boolean fromPC=jump!=null;
            String text=fromPC?mark.optString("summary"):target[1].optString("title");
            LinearLayout row=a.pad(a.row(),4,7);
            row.addView(a.icon(fromPC?"link":"book",LIME),a.dp(18),a.dp(18));a.space(row,8);
            row.addView(a.text(fromPC?"电脑交接":"继续阅读",13,LIME,true));a.space(row,9);
            a.stretch(row,a.trim(a.text(text,14,INK,false),1));row.addView(a.icon("go",SUB),a.dp(17),a.dp(17));
            row.setMinimumHeight(a.dp(44));a.action(row,()->{
                if(fromPC)desktop=mark;
                a.openChat(target[0],target[1]);
            },BG,9);
            host.addView(row,W,H);a.gap(host,4);
        }
    }
}
