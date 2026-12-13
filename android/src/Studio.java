package studio.prism.deck;

import android.app.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import android.text.*;
import android.text.style.*;
import java.util.regex.*;
import android.net.Uri;
import java.util.*;
import org.json.*;
import static studio.prism.deck.Main.*;

// Only transport, navigation and reading primitives are shared.
// Each product owns its header, activity projection, document/review tools and input controls.
abstract class Studio {
    final Reader r;
    final Main a;
    final int bg,ink,muted,panel,edge,bubble,accent;
    TextView model;
    boolean shelf;
    static Studio forSession(Reader r){
        if("Antigravity".equals(r.agent))return new GravityApp(r);
        if("DSH".equals(r.agent))return new Harness(r);
        return new Codex(r);
    }
    Studio(Reader reader,int bg,int ink,int muted,int panel,int edge,int bubble,int accent){
        r=reader;a=r.a;this.bg=bg;this.ink=ink;this.muted=muted;this.panel=panel;this.edge=edge;this.bubble=bubble;this.accent=accent;
    }
    abstract void header();
    abstract void compose();
    abstract void activity(LinearLayout holder,JSONObject item,boolean expanded,Runnable toggle);
    void beforeResponse(LinearLayout holder,JSONObject item){}
    void footer(LinearLayout holder){}
    void refresh(){}
    int bodySize(){return 16;}
    String project(){return a.proj().optString("name");}
    String topic(){return a.topic().optString("title");}
    GradientDrawable outline(int fill,int radius){
        GradientDrawable g=a.shape(fill,radius);g.setStroke(Math.max(1,a.dp(.85f)),edge);return g;
    }
    void rule(LinearLayout parent){
        View line=new View(a);line.setBackgroundColor(edge);parent.addView(line,W,Math.max(1,a.dp(.65f)));
    }
    TextView link(String title,int color,Runnable tap){
        TextView t=a.pad(a.text(title,13,color,false),8,10);t.setGravity(Gravity.CENTER);t.setMinHeight(a.dp(40));
        a.action(t,tap,Color.TRANSPARENT,12);return t;
    }
    View icon(String name,String label,int color,Runnable tap){
        FrameLayout box=new FrameLayout(a);
        box.addView(a.icon(name,color),new FrameLayout.LayoutParams(a.dp(20),a.dp(20),Gravity.CENTER));
        box.setMinimumWidth(a.dp(40));box.setMinimumHeight(a.dp(42));box.setContentDescription(label);
        a.action(box,tap,Color.TRANSPARENT,18);return box;
    }
    LinearLayout top(){
        LinearLayout row=a.pad(a.row(),6,5);
        row.addView(icon("back","返回",ink,a::onBackPressed));a.space(row,4);
        a.root.setBackgroundColor(bg);a.root.addView(row,W,H);return row;
    }
    void heading(LinearLayout bar,String title,String sub){
        Main.Glyph badge=a.icon(Marks.icon(r.agent),muted);badge.setContentDescription(r.agent);
        bar.addView(badge,a.dp(25),a.dp(25));a.space(bar,8);
        LinearLayout caption=a.col();
        caption.addView(a.trim(a.text(title,16,ink,true),1),W,H);
        if(!sub.isEmpty()){a.gap(caption,4);caption.addView(a.trim(a.text(sub,12,muted,false),1),W,H);}
        caption.setContentDescription("切换同项目会话");a.action(caption,r::switcher,bg,8);a.stretch(bar,caption);
    }
    void menu(LinearLayout bar){
        r.focusButton=link("专注",muted,()->r.focus(!r.focus));
        bar.addView(r.focusButton);
        bar.addView(icon("more","会话工具",ink,r::tools));
    }
    void shelf(){
        shelf=!shelf;r.rail();
    }
    void files(){
        r.save(true);a.fromThread=true;a.query="";a.changedOnly=false;a.nav(5);
    }
    void actions(LinearLayout card,JSONObject item,String time){
        LinearLayout row=a.row();
        String body=item.optString("text");
        row.addView(icon("copy",item.optBoolean("long")?"复制节选":"复制全文",muted,()->r.rich().copy(body)));
        if(!item.optBoolean("long")&&a.proj().optJSONArray("threads").length()>1)
            row.addView(icon("share","引用到其他会话",muted,()->r.switcher(body)));
        a.stretch(row,new Space(a));row.addView(a.text(time,12,muted,false));card.addView(row,W,H);
    }
    void event(LinearLayout box,JSONObject m,boolean open,Runnable toggle,String glyph,String caption,int color){
        LinearLayout line=a.pad(a.row(),0,4);line.setMinimumHeight(a.dp(40));
        line.addView(a.icon(glyph,color),a.dp(17),a.dp(17));a.space(line,9);
        a.stretch(line,a.text(caption,14,muted,false));
        line.addView(a.icon(open?"down":"go",muted),a.dp(15),a.dp(15));
        a.action(line,toggle,Color.TRANSPARENT,6);box.addView(line,W,H);
        if(open){
            TextView detail=a.pad(r.rich().label(m.optString("text"),13,ink,false),13,8);
            detail.setBackground(a.shape(panel,10));box.addView(detail,W,H);
        }
    }
    TextView slash(){
        TextView t=link("/",ink,()->{if(r.commands!=null)r.commands.toggle();});
        t.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);t.setTextSize(18);t.setMinWidth(a.dp(34));t.setContentDescription("命令候选");
        return t;
    }
    LinearLayout inputBox(int radius){
        r.dock=a.pad(a.col(),12,9);
        LinearLayout box=a.pad(a.col(),9,7);box.setBackground(outline(panel,radius));
        a.pad(r.composer,7,6);r.composer.setBackgroundColor(Color.TRANSPARENT);
        r.composer.setHintTextColor(muted);r.composer.setTextColor(ink);r.composer.setMinHeight(a.dp(39));
        box.addView(r.composer,W,H);
        r.dock.addView(box,W,H);a.root.addView(r.dock,W,H);
        LinearLayout controls=a.row();box.addView(controls,W,H);return controls;
    }
    void send(LinearLayout controls,int fill,int color){
        TextView t=r.send;t.setTextColor(color);t.setTextSize(14);t.setGravity(Gravity.CENTER);
        a.pad(t,8,3);t.setMinWidth(a.dp(42));t.setMinHeight(a.dp(42));
        a.action(t,r::sendPressed,fill,25);controls.addView(t);
    }
    void context(LinearLayout controls){
        model=a.trim(a.text("",13,muted,false),1);model.setMinHeight(a.dp(40));model.setGravity(Gravity.CENTER_VERTICAL);
        model.setOnClickListener(v->r.capabilities());a.stretch(controls,model);
    }
    void update(String state,String label,String hint){
        String history=a.topic().optString("model");
        String effort=a.topic().optString("effort");
        String mode=r.mode().equals("open")?"只读":r.mode().equals("queue")?"等待下次调用":a.topic().optString("scope").equals("workspace-write")?"工作区写入":"只读分析";
        String context=history.isEmpty()?r.agent:history;
        if(!effort.isEmpty())context+="  ·  "+effort;
        model.setText(context+"  ·  "+mode);
        model.setContentDescription("记录中的模型与当前权限："+model.getText());
        r.send.setContentDescription(label);
        boolean arrow=label.equals("发送");
        r.send.setTextSize(arrow?23:14);
        r.send.setText(arrow?"↑":label);
        boolean important=!state.isEmpty()||a.offline;
        r.status.setVisibility(!r.focus&&important?View.VISIBLE:View.GONE);
        if(!a.offline&&!state.equals("error")&&!state.equals("approval"))r.status.setTextColor(muted);
        r.composer.setHint(hint);
        refresh();
    }
    Dialog sheet(String title,LinearLayout content){
        Dialog d=new Dialog(a);d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout v=a.pad(a.col(),19,10);v.setBackground(a.shape(panel,22));
        LinearLayout head=a.row();a.stretch(head,a.trim(a.text(title,18,ink,true),2));head.addView(link("完成",accent,d::dismiss));
        v.addView(head,W,H);a.gap(v,6);rule(v);
        ScrollView sc=new ScrollView(a);sc.addView(content,W,H);v.addView(sc,new LinearLayout.LayoutParams(W,H));
        d.setContentView(v);Window w=d.getWindow();w.setGravity(Gravity.BOTTOM);
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));d.show();w.setLayout(W,H);return d;
    }
    void choice(LinearLayout group,String glyph,String title,String value,Runnable tap){
        LinearLayout row=a.pad(a.row(),5,11);row.setMinimumHeight(a.dp(51));
        row.addView(a.icon(glyph,muted),a.dp(20),a.dp(20));a.space(row,12);
        a.stretch(row,a.trim(a.text(title,15,ink,false),2));
        if(!value.isEmpty()){row.addView(a.text(value,13,muted,false));a.space(row,6);}
        row.addView(a.icon("go",muted),a.dp(17),a.dp(17));
        a.action(row,tap,Color.TRANSPARENT,9);group.addView(row,W,H);
    }
    void stats(LinearLayout parent,JSONObject o){
        parent.addView(a.pad(a.text("+"+o.optInt("plus"),13,0xff57c88c,true),5,0));
        parent.addView(a.text("−"+o.optInt("minus"),13,0xffff8680,true));
    }

    static final class Codex extends Studio{
        final CodexPicker picker=new CodexPicker(this);
        JSONObject snapshot;
        TextView summary;
        LinearLayout review;
        Codex(Reader r){super(r,0xff181818,0xfff1f1f1,0xffababab,0xff242424,0xff414141,0xff303030,0xffe7e7e7);}
        void header(){
            LinearLayout bar=top();heading(bar,topic(),project()+"   /   Codex");
            if(!r.history())bar.addView(icon("split","审查更改",ink,this::changes));
            menu(bar);
            rule(a.root);
        }
        void activity(LinearLayout card,JSONObject item,boolean open,Runnable toggle){
            int n=item.optInt("count",1);
            event(card,item,open,toggle,"cd",n>1?"已执行 "+n+" 项操作":item.optString("text"),muted);
        }
        void compose(){
            LinearLayout line=inputBox(21);
            line.addView(icon("plus","项目与阅读工具",ink,()->options()));a.space(line,4);
            line.addView(slash());a.space(line,4);context(line);
            model.setOnClickListener(v->picker.open("model"));
            picker.grant=link("权限",muted,picker::permissions);picker.grant.setMaxLines(1);picker.grant.setMinWidth(a.dp(70));picker.grant.setTextColor(ink);
            line.addView(picker.grant);send(line,ink,bg);
        }
        void options(){
            LinearLayout v=a.col();Dialog d=sheet("当前项目",v);
            if(!r.history())choice(v,"files","文件与改动","",()->{d.dismiss();files();});
            if(!r.history())choice(v,"split","审查工作区","",()->{d.dismiss();changes();});
            choice(v,"book","提问目录","",()->{d.dismiss();r.outline();});
            choice(v,"book","阅读工具","",()->{d.dismiss();shelf();});
            if(picker.enabled()){
                choice(v,"spark","推理强度",CodexPicker.label(picker.effort),()->{d.dismiss();picker.open("effort");});
                choice(v,"spark","单轮速度",CodexPicker.label(picker.speed),()->{d.dismiss();picker.open("speed");});
            }
            choice(v,"link","会话权限",picker.policy(),()->{d.dismiss();picker.permissions();});
            choice(v,"cd","线程状态","",()->{d.dismiss();picker.status();});
        }
        void footer(LinearLayout card){
            if(r.history())return;
            review=a.pad(a.col(),13,7);review.setBackground(outline(panel,15));
            card.addView(review,W,H);refreshReview();
        }
        void refreshReview(){
            if(review==null)return;
            review.removeAllViews();LinearLayout head=a.row();head.setMinimumHeight(a.dp(38));
            summary=a.text("工作区更改",14,ink,true);a.stretch(head,summary);
            if(snapshot!=null){
                JSONObject un=snapshot.optJSONObject("unstaged");
                summary.setText(un.optInt("count")+" 个未暂存文件");stats(head,un);a.space(head,10);
            }
            head.addView(link("审查",ink,this::changes));review.addView(head,W,H);
            if(snapshot!=null){
                JSONArray list=snapshot.optJSONObject("unstaged").optJSONArray("files");
                for(int i=0;i<Math.min(3,list.length());i++)fileLine(review,list.optJSONObject(i),null);
            }
        }
        void fileLine(LinearLayout view,JSONObject o,Dialog d){
            String name=o.optString("name");LinearLayout row=a.pad(a.row(),0,8);
            row.addView(a.icon("file",muted),a.dp(16),a.dp(16));a.space(row,8);
            TextView nameView=a.trim(a.text(name,13,ink,false),1);nameView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            a.stretch(row,nameView);if(o.optBoolean("binary"))row.addView(a.text("二进制",12,muted,false));else stats(row,o);
            row.setMinimumHeight(a.dp(39));a.action(row,()->{if(d!=null)d.dismiss();file(name);},Color.TRANSPARENT,7);
            view.addView(row,W,H);
        }
        void load(boolean show){
            Main.Answer cb=(o,e)->{
                if(!r.alive())return;
                if(e!=null){if(show)a.toast(e);return;}
                snapshot=o;refreshReview();
                if(!show)return;
                LinearLayout list=a.col();String branch=o.optString("branch");
                Dialog d=sheet("工作区更改"+(branch.isEmpty()?"":"  ·  "+branch),list);
                for(String kind:new String[]{"unstaged","staged"}){
                    JSONObject section=o.optJSONObject(kind);JSONArray rows=section.optJSONArray("files");
                    LinearLayout title=a.pad(a.row(),0,14);a.stretch(title,a.text((kind.equals("staged")?"已暂存":"未暂存")+"  "+section.optInt("count"),15,ink,true));stats(title,section);
                    list.addView(title,W,H);
                    for(int i=0;i<rows.length();i++)fileLine(list,rows.optJSONObject(i),d);
                    if(section.optInt("count")>rows.length())list.addView(a.text("仅列出前 200 项",13,muted,false));
                    rule(list);
                }
                if(!r.history())choice(list,"files","浏览项目文件","",()->{d.dismiss();files();});
            };
            if(a.demo())cb.done(Sample.changes(),null);else a.request("changes?key="+a.project,null,cb);
        }
        void changes(){load(true);}
        static SpannableStringBuilder numbered(String s){
            SpannableStringBuilder text=new SpannableStringBuilder();
            Pattern hunk=Pattern.compile("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@.*");
            int old=0,next=0;boolean inside=false;
            for(String row:s.split("\n")){
                int pos=text.length(),color=0xffe1e1e1,shade=0;
                Matcher m=hunk.matcher(row);
                if(row.startsWith("diff --git ")||row.equals("工作区")||row.equals("已暂存"))inside=false;
                if(m.matches()){
                    try{old=Integer.parseInt(m.group(1));next=Integer.parseInt(m.group(2));inside=true;}catch(NumberFormatException ex){inside=false;}
                    color=0xffb6caff;
                }else if(inside&&(row.startsWith("+")||row.startsWith("-")||row.startsWith(" "))){
                    boolean add=row.startsWith("+"),del=row.startsWith("-");
                    String left=add?"":String.valueOf(old++),right=del?"":String.valueOf(next++);
                    text.append(String.format(Locale.ROOT,"%3s %3s  ",left,right));
                    text.setSpan(new ForegroundColorSpan(0xff9a9a9a),pos,text.length(),33);
                    if(add){color=0xff8debb0;shade=0xff123423;}
                    if(del){color=0xffffa29b;shade=0xff401e21;}
                }else if(row.startsWith("index ")||row.startsWith("+++ ")||row.startsWith("--- ")||row.startsWith("diff --git "))continue;
                int start=text.length();text.append(row).append("\n");
                text.setSpan(new ForegroundColorSpan(color),start,text.length(),33);
                if(shade!=0)text.setSpan(new BackgroundColorSpan(shade),pos,text.length(),33);
            }
            return text;
        }
        void file(String name){
            Main.Answer cb=(o,err)->{
                if(!r.alive())return;if(err!=null){a.toast(err);return;}
                LinearLayout body=a.col();String raw=o.optString("text");
                TextView code=a.pad(a.text("",13,ink,false),0,12);code.setTypeface(Typeface.MONOSPACE);
                code.setTextIsSelectable(true);code.setText(numbered(raw));code.setLineSpacing(a.dp(7),1f);
                HorizontalScrollView wide=new HorizontalScrollView(a);wide.addView(code,H,H);body.addView(wide,W,H);
                body.addView(link("复制补丁",ink,()->r.rich().copy(raw)));
                sheet(name,body);
            };
            if(a.demo())cb.done(Sample.json("text",Sample.file(name,true)),null);
            else a.request("file?key="+a.project+"&name="+Uri.encode(name)+"&diff=1",null,cb);
        }
        void update(String state,String label,String hint){
            super.update(state,label,r.mode().equals("open")?"起草后转到 Codex":"发消息，输入 / 命令或 @ 引用文件");
            picker.paint();
            if(state.equals("approval")&&!a.offline){r.status.setText((a.demo()?"演示 · ":"")+"请求权限  "+Relay.left(r.work())+"  ·  点此查看命令");r.status.setOnClickListener(v->r.sendPressed());}
        }
    }
    static final class GravityApp extends Studio{
        GravityApp(Reader r){super(r,0xff101114,0xffe5e7eb,0xffa5acb6,0xff1b1d21,0xff343840,0xff272a30,0xffa9c8ff);}
        void header(){
            LinearLayout bar=top();heading(bar,topic(),project()+"   /   "+a.topic().optString("source","Antigravity"));
            bar.addView(icon("split","总览",ink,this::overview));menu(bar);rule(a.root);
        }
        void activity(LinearLayout card,JSONObject m,boolean open,Runnable toggle){
            event(card,m,open,toggle,"spark",m.optInt("count",1)+" 个执行步骤",accent);
        }
        void compose(){
            LinearLayout controls=inputBox(16);
            controls.addView(icon("plus","项目总览",ink,this::overview));controls.addView(slash());a.space(controls,3);
            context(controls);model.setOnClickListener(v->{if(has("task.md"))tasks();else overview();});
            controls.addView(icon("book","阅读工具",muted,this::shelf));a.space(controls,4);send(controls,accent,bg);
        }
        void update(String state,String label,String hint){
            super.update(state,label,r.mode().equals("queue")?"补充要求，@ 引用成果":"起草后转到 Antigravity");
            if(has("task.md")){model.setText("任务进度  ⌄");model.setContentDescription("按状态查看任务清单");}
            else if(r.mode().equals("queue")&&!a.topic().has("hookAt")&&!a.demo()&&state.isEmpty())model.setText("Antigravity  ·  等待 Hook 接入");
        }
        void footer(LinearLayout holder){
            r.docs=a.col();holder.addView(r.docs,W,H);refresh();
        }
        void refresh(){
            if(r.docs==null)return;
            JSONArray docs=a.topic().optJSONArray("artifacts");
            String sig=docs==null?"":docs.toString();if(sig.equals(r.docs.getTag()))return;
            r.docs.removeAllViews();r.docs.setTag(sig);
            if(docs==null)return;
            for(int k=0;k<docs.length();k++){
                String name=docs.optString(k);
                LinearLayout line=a.pad(a.row(),13,11);line.setBackground(outline(panel,13));
                line.addView(a.icon(name.equals("task.md")?"check":"file",accent),a.dp(21),a.dp(21));a.space(line,11);
                LinearLayout text=a.col();text.addView(a.text(r.artifactName(name),15,ink,true));a.gap(text,3);
                text.addView(a.trim(a.text(name,12,muted,false),1));a.stretch(line,text);
                line.addView(a.icon("go",muted),a.dp(16),a.dp(16));
                line.setOnClickListener(v->r.artifact(name));r.docs.addView(line,W,H);a.gap(r.docs,7);
            }
        }
        boolean has(String name){
            JSONArray docs=a.topic().optJSONArray("artifacts");
            for(int i=0;docs!=null&&i<docs.length();i++)if(name.equals(docs.optString(i)))return true;
            return false;
        }
        void tasks(){
            if(!has("task.md")){a.toast("未开放任务清单");return;}
            Main.Answer cb=(obj,error)->{
                if(!r.alive())return;if(error!=null){a.toast(error);return;}
                LinearLayout box=a.col();Dialog d=sheet("Antigravity · 任务进度",box);
                String text=obj.optString("text");
                String[] lines=text.split("\n");
                ArrayList<String> tasks=new ArrayList<>();ArrayList<Integer> states=new ArrayList<>();
                Pattern item=Pattern.compile("^\\s*[-*+]\\s+\\[([xX/ ])\\]\\s+(.+)$");
                int done=0;boolean fence=false;
                for(String line:lines){
                    if(line.trim().startsWith("```")||line.trim().startsWith("~~~")){fence=!fence;continue;}
                    Matcher m=item.matcher(line);if(fence||!m.matches())continue;
                    int state=m.group(1).equals("/")?1:m.group(1).equals(" ")?0:2;
                    if(state==2)done++;
                    states.add(state);tasks.add(m.group(2).trim());
                }
                box.addView(a.pad(a.text("已完成 "+done+" / "+tasks.size()+"  ·  点选任务，带入反馈草稿",13,accent,true),4,13),W,H);
                int visible=0;
                for(int status:new int[]{1,0,2})for(int i=0;i<tasks.size();i++){
                    if(states.get(i)!=status||visible>=80)continue;
                    visible++;String name=tasks.get(i);String label=new String[]{"待办","进行中","已完成"}[status];
                    choice(box,status==2?"check":"spark",name,label,()->{
                        d.dismiss();if(!r.alive())return;
                        r.composer.append((r.composer.length()==0?"":"\n")+"《任务清单》"+label+" · "+name+"\n反馈：");
                        r.composer.setSelection(r.composer.length());r.composer.requestFocus();
                    });
                }
                if(tasks.size()>visible)box.addView(a.text("其余任务请打开原文查看",13,muted,false));
                choice(box,"file","打开原文","task.md",()->{d.dismiss();r.artifact("task.md");});
            };
            if(a.demo())cb.done(Sample.json("text",Sample.artifact("task.md")),null);
            else a.request(r.path("artifact")+"&name=task.md",null,cb);
        }
        void overview(){
            LinearLayout list=a.col();Dialog d=sheet("总览",list);
            if(!r.history())choice(list,"split","审查改动","Git",()->{d.dismiss();r.save(true);a.fromThread=true;a.query="";a.changedOnly=true;a.nav(5);});
            if(!r.history())choice(list,"files","浏览项目文件","",()->{d.dismiss();files();});
            choice(list,"work","切换项目会话",project(),()->{d.dismiss();r.switcher();});
            choice(list,"link","在 Antigravity 中打开","",()->{d.dismiss();r.original();});
            rule(list);
            JSONArray docs=a.topic().optJSONArray("artifacts");
            list.addView(a.pad(a.text("成果  ·  "+(docs==null?0:docs.length()),13,muted,true),4,14));
            if(docs!=null)for(int i=0;i<docs.length();i++){
                String name=docs.optString(i);choice(list,"file",r.artifactName(name),"",()->{d.dismiss();r.artifact(name);});
            }
        }
    }
    static final class Harness extends Studio{
        final HarnessBoard board=new HarnessBoard(this);
        Harness(Reader r){super(r,0xffffffff,0xff202536,0xff636b7e,0xfff5f7fb,0xffdae0ea,0xffeaf1ff,0xff3566d7);}
        int bodySize(){return 17;}
        void header(){
            LinearLayout bar=top();heading(bar,topic(),"DeepSeek Harness   ·   "+project());
            menu(bar);
            LinearLayout tabs=a.pad(a.row(),12,1);
            board.tabs(tabs);
            a.root.addView(tabs,W,H);a.gap(a.root,6);rule(a.root);
        }
        void beforeResponse(LinearLayout box,JSONObject item){
            LinearLayout by=a.row();by.addView(a.icon("whale",accent),a.dp(26),a.dp(26));a.space(by,9);
            a.stretch(by,a.trim(a.text(item.optString("model",a.topic().optString("model","DeepSeek Harness")),15,ink,true),1));
            box.addView(by,W,H);a.gap(box,10);
        }
        void activity(LinearLayout card,JSONObject m,boolean open,Runnable toggle){
            LinearLayout section=a.pad(a.col(),13,5);section.setBackground(outline(panel,13));
            event(section,m,open,toggle,"work","工具调用  ·  "+m.optInt("count",1)+" 项",accent);
            card.addView(section,W,H);
        }
        void compose(){
            LinearLayout line=inputBox(23);
            line.addView(icon("book","阅读工具",accent,this::shelf));a.space(line,6);
            line.addView(slash());context(line);model.setOnClickListener(v->board.open("turns"));
            if(!r.history())line.addView(icon("files","项目文件",muted,this::files));
            send(line,accent,Color.WHITE);
        }
        void update(String state,String label,String hint){
            super.update(state,label,"写草稿，/ 查看任务、交付物与用量");
            model.setText("DeepSeek Harness  ⌄");board.refresh();board.paint();
        }
        void handoff(){
            LinearLayout box=a.col();Dialog d=sheet("继续 DeepSeek Harness 会话",box);
            String web=a.topic().optString("dshWeb");
            if(web.startsWith("https://")){
                choice(box,"whale","打开官方 DSH Web","",()->{d.dismiss();a.goApp(null,web);});
                board.small(box,web);
            }else board.small(box,"未设置 DSH Web。可在电脑项目配置中添加 DSHWeb 的 HTTPS 地址。");
            choice(box,"link","打开 DSH Go","第三方",()->{d.dismiss();a.goApp("io.github.ccch1mneyyy.dsh_app",null);});
            board.small(box,"在原应用手动选择电脑与会话，不会自动发送草稿。");
        }
        void timeline(){
            LinearLayout list=a.col();Dialog d=sheet("已载入的执行轨迹",list);
            for(int i=r.rows.size()-1;i>=0;i--){
                JSONObject item=r.rows.get(i);final int index=i;
                String role=item.optString("role");
                String title=item.optString("text").replaceAll("\\s+"," ");
                choice(list,role.equals("activity")?"work":role.equals("me")?"chats":"whale",title.substring(0,Math.min(title.length(),65)),r.clock(item),
                    ()->{d.dismiss();if(role.equals("activity")){r.opened.add(item.optLong("id"));r.adapter.notifyDataSetChanged();}r.feed.setSelectionFromTop(index+1,0);});
            }
        }
    }
}
