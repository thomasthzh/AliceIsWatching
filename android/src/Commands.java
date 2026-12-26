package studio.prism.deck;

import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;
import static studio.prism.deck.Main.*;

// Local command dispatch. Never turn a slash command into a hidden prompt.
final class Commands {
    final Reader r;final Studio ui;final Main a;
    final ArrayList<Entry> all=new ArrayList<>(),hits=new ArrayList<>();
    final LinearLayout rows;final ScrollView menu;
    int index,generation,at;
    String original;
    Runnable pending;
    boolean button;
    static class Entry {
        String key,hint;Runnable go;
        Entry(String key,String hint,Runnable go){this.key=key;this.hint=hint;this.go=go;}
    }
    void add(String name,String hint,Runnable go){all.add(new Entry("/"+name,hint,go));}
    Commands(Reader r){
        this.r=r;ui=r.ui;a=r.a;
        rows=a.pad(a.col(),6,4);menu=new ScrollView(a);
        menu.setBackground(ui.outline(ui.panel,14));menu.addView(rows,W,H);
        menu.setVisibility(View.GONE);r.dock.addView(menu,0,new LinearLayout.LayoutParams(W,H));
        if(ui instanceof Studio.Codex){
            Studio.Codex c=(Studio.Codex)ui;
            if(c.picker.enabled()){
                add("model","模型与推理强度",()->c.picker.open("model"));
                add("permissions","权限与审批",c.picker::permissions);
                add("speed","标准 · Fast · 可用加速",()->c.picker.open("speed"));
            }
            if(!r.history())add("diff","查看暂存与未暂存更改",c::changes);
            add("status","线程、已选档位与计划",c.picker::status);
            add("resume","切换项目内会话",r::switcher);
            if(!r.history())add("mention","引用项目文件路径",()->insert("@"));
        }else if(ui instanceof Studio.GravityApp){
            Studio.GravityApp g=(Studio.GravityApp)ui;
            if(g.has("task.md"))add("tasks","查看待办与进度",g::tasks);
            JSONArray docs=a.topic().optJSONArray("artifacts");
            if(docs!=null)for(int i=0;i<docs.length();i++){
                String name=docs.optString(i);
                add(name.equals("task.md")?"task":name.startsWith("implementation")?"plan":"walkthrough","打开"+r.artifactName(name),()->r.artifact(name));
            }
            add("overview","切换会话与成果",g::overview);
        }else{
            Studio.Harness h=(Studio.Harness)ui;
            add("todo","当前任务清单",()->h.board.open("todos"));
            add("deliverables","按轮查看交付物",()->h.board.open("files"));
            add("turns","步骤、工具、用量和结束原因",()->h.board.open("turns"));
            add("trace","已加载的消息与工具轨迹",h::timeline);
            add("web","进入 DSH Web 或第三方客户端",h::handoff);
        }
        if(!r.history())add("files","浏览项目文件",ui::files);
        add("find","在当前会话中查找",r::find);
        r.composer.setOnKeyListener((v,key,e)->{
            if(!visible())return false;
            if(key!=KeyEvent.KEYCODE_TAB&&key!=KeyEvent.KEYCODE_DPAD_UP&&key!=KeyEvent.KEYCODE_DPAD_DOWN&&key!=KeyEvent.KEYCODE_ESCAPE&&key!=KeyEvent.KEYCODE_ENTER)return false;
            if(e.getAction()!=KeyEvent.ACTION_DOWN)return true;
            if(key==KeyEvent.KEYCODE_ESCAPE){close();return true;}
            if(hits.isEmpty())return true;
            if(key==KeyEvent.KEYCODE_TAB||key==KeyEvent.KEYCODE_ENTER){pick(hits.get(index));return true;}
            index=(index+(key==KeyEvent.KEYCODE_DPAD_UP?-1:1)+hits.size())%hits.size();
            paint();return true;
        });
    }
    boolean visible(){return menu.getVisibility()==View.VISIBLE;}
    void close(){
        generation++;button=false;
        if(pending!=null)a.main.removeCallbacks(pending);
        menu.setVisibility(View.GONE);hits.clear();rows.removeAllViews();
    }
    void toggle(){
        if(visible()){close();return;}
        open(true);
    }
    void changed(){open(false);}
    void open(boolean forced){
        close();if(!r.alive()||r.local||r.focus)return;
        original=r.composer.getText().toString();index=0;at=original.length();
        while(at>0&&!Character.isWhitespace(original.charAt(at-1)))at--;
        String token=original.substring(at);if(!forced&&r.composer.getSelectionStart()>0&&r.composer.getSelectionStart()!=original.length())return;
        boolean slash=token.matches("/[a-zA-Z0-9_-]*");
        if(forced||slash){
            button=!slash;
            String filter=slash?token.toLowerCase(Locale.ROOT):"/";
            for(Entry entry:all)if(entry.key.startsWith(filter))hits.add(entry);
            if(!hits.isEmpty())paint();
            return;
        }
        if(!token.startsWith("@")||token.length()>100)return;
        String q=token.substring(1);
        if(ui instanceof Studio.GravityApp){
            JSONArray docs=a.topic().optJSONArray("artifacts");
            if(docs!=null)for(int i=0;i<docs.length();i++){
                String name=docs.optString(i);
                if(name.contains(q)||r.artifactName(name).contains(q))
                    hits.add(new Entry("@"+name,"引用"+r.artifactName(name),()->insert("《"+r.artifactName(name)+"》("+name+") ")));
            }
        }
        if(!hits.isEmpty())paint();
        if(r.history())return;
        final int stamp=generation;
        Main.Answer cb=(res,err)->{
            if(!r.alive()||stamp!=generation||err!=null||res==null)return;
            JSONArray list=res.optJSONArray("list");
            if(list==null)return;
            for(int i=0;i<list.length()&&hits.size()<12;i++){
                String file=list.optJSONObject(i).optString("name");
                if(file.isEmpty()||!file.toLowerCase(Locale.ROOT).contains(q.toLowerCase(Locale.ROOT)))continue;
                hits.add(new Entry(file,"项目路径",()->insert("@"+(file.contains(" ")?"\""+file+"\"":file)+" ")));
            }
            if(!hits.isEmpty())paint();
        };
        if(a.demo())cb.done(Sample.files(""),null);
        else if(!a.offline){
            pending=()->{if(stamp==generation&&r.alive())a.request("files?key="+Uri.encode(a.project)+"&q="+Uri.encode(q),null,cb);};
            a.main.postDelayed(pending,210);
        }
    }
    void insert(String word){
        String existing=r.composer.getText().toString();
        if(!existing.isEmpty()&&!Character.isWhitespace(existing.charAt(existing.length()-1)))r.composer.append(" ");
        r.composer.append(word);r.composer.setSelection(r.composer.length());r.composer.requestFocus();
    }
    void paint(){
        rows.removeAllViews();menu.setVisibility(View.VISIBLE);
        for(int i=0;i<hits.size();i++){
            Entry e=hits.get(i);boolean current=i==index;
            LinearLayout row=a.pad(a.row(),11,2);
            TextView command=a.trim(a.text(e.key,14,ui.ink,true),1);command.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            if(e.key.startsWith("/")){
                command.setMinWidth(a.dp(114));row.addView(command);a.stretch(row,a.trim(a.text(e.hint,13,ui.muted,false),1));
            }else{
                a.stretch(row,command);a.space(row,4);row.addView(a.text(e.hint,12,ui.muted,false));
            }
            row.addView(a.icon("chevron_right", ui.accent), a.dp(15), a.dp(15));
            a.action(row, () -> pick(e), current ? ui.bubble : 0x00000000, 10); rows.addView(row, W, a.dp(Tokens.TOUCH_MIN_DP));
        }
        ViewGroup.LayoutParams lp=menu.getLayoutParams();
        int lines=a.root.getHeight()>0&&a.root.getHeight()<a.dp(510)?2:4;
        lp.height=a.dp(8+44*Math.min(lines,hits.size()));menu.setLayoutParams(lp);
        menu.post(()->menu.scrollTo(0,a.dp(44*Math.max(0,index-lines+1))));
    }
    void pick(Entry e){
        if(!r.alive()||!hits.contains(e)||!original.equals(r.composer.getText().toString()))return;
        boolean keep=button;String prefix=original.substring(0,at);close();
        if(!keep){r.composer.setText(prefix);r.composer.setSelection(prefix.length());}
        e.go.run();
    }
    boolean consume(){
        String raw=r.composer.getText().toString().trim();
        if(visible()&&!button&&original.substring(at).startsWith("/")&&at>0){
            a.toast("请先选择命令，或返回关闭候选");return true;
        }
        if(!raw.startsWith("/")||raw.startsWith("//"))return false;
        String cmd=raw.split("\\s+",2)[0].toLowerCase(Locale.ROOT);
        for(Entry e:all)if(e.key.equals(cmd)){
            close();String rest=raw.substring(cmd.length()).trim();
            r.composer.setText(rest);r.composer.setSelection(rest.length());e.go.run();return true;
        }
        if(cmd.matches("/[a-z0-9_-]*")){
            if(visible()&&hits.size()==1)pick(hits.get(0));
            else a.toast("请点选候选。发送普通斜杠文本时以 // 开头。");
            return true;
        }
        return false;
    }
}
