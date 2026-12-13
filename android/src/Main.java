package studio.prism.deck;

import android.app.*;
import android.os.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import android.text.*;
import android.text.style.*;
import android.text.format.DateUtils;
import android.net.Uri;
import android.util.TypedValue;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

import static studio.prism.deck.Sample.json;

public class Main extends Activity {
    static final int BG=0xff101115, CARD=0xff1b1d23, EDGE=0xff30323b, INK=0xfff6f6fa, SUB=0xffa3a6b4, LIME=0xff72e4c2, SALMON=0xffff936a, VIOLET=0xffb7a6ff;
    static final int W=-1,H=-2;
    int dp(float i){return Math.round(getResources().getDisplayMetrics().density*i);}
    LinearLayout col(){LinearLayout a=new LinearLayout(this);a.setOrientation(LinearLayout.VERTICAL);return a;}
    LinearLayout row(){LinearLayout a=new LinearLayout(this);a.setGravity(Gravity.CENTER_VERTICAL);return a;}
    <T extends View>T pad(T a,int x,int y){a.setPadding(dp(x),dp(y),dp(x),dp(y));return a;}
    void gap(LinearLayout a,int y){a.addView(new Space(this),W,dp(y));}
    void space(LinearLayout a,int x){a.addView(new Space(this),dp(x),1);}
    void stretch(LinearLayout a,View b){a.addView(b,new LinearLayout.LayoutParams(0,H,1));}
    void line(LinearLayout a){View v=new View(this);v.setBackgroundColor(EDGE);a.addView(v,W,1);}
    GradientDrawable shape(int color,int r){
        GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(r));return g;
    }
    TextView text(String t,int size,int color,boolean bold){
        TextView v=new TextView(this);v.setTextColor(color);v.setTextSize(TypedValue.COMPLEX_UNIT_SP,size);
        v.setTypeface(Typeface.create(bold?"sans-serif-medium":"sans-serif",Typeface.NORMAL));
        if(bold)v.getPaint().setFakeBoldText(true);
        v.setText(t);v.setIncludeFontPadding(false);v.setLineSpacing(dp(3),1);
        return v;
    }
    TextView trim(TextView t,int lines){
        t.setMaxLines(lines);t.setEllipsize(TextUtils.TruncateAt.END);return t;
    }
    void action(View v,Runnable r,int color,int radius){
        v.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x24ffffff),shape(color,radius),null));
        v.setOnClickListener(w->r.run());v.setFocusable(true);
    }
    TextView button(String name,boolean fill,Runnable r){
        TextView b=pad(text(name,15,fill?BG:INK,true),14,11);b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(49));action(b,r,fill?SALMON:0xff2a2c35,14);return b;
    }
    TextView pill(String s,int c,int bg){
        TextView t=pad(text(s,12,c,true),10,6);t.setBackground(shape(bg,15));t.setGravity(Gravity.CENTER);return t;
    }
    LinearLayout panel(){LinearLayout p=pad(col(),17,17);p.setBackground(shape(CARD,19));return p;}
    LinearLayout heading(String s,String trailing){
        LinearLayout l=row();stretch(l,text(s,18,INK,true));
        if(!trailing.isEmpty())l.addView(text(trailing,13,SUB,false));
        return l;
    }
    void empty(LinearLayout p,String s){p.addView(pad(text(s,15,SUB,false),0,15),W,H);}
    EditText input(String hint){
        EditText a=pad(new EditText(this),15,12);a.setSingleLine(true);a.setHint(hint);a.setHintTextColor(SUB);a.setTextColor(INK);
        a.setBackground(shape(0xff24262f,13));a.setTextSize(15);a.setMinHeight(dp(50));return a;
    }
    class Glyph extends View{
        String name;int color;
        Glyph(String n,int c){super(Main.this);name=n;color=c;}
        void drawShape(Canvas a,Paint p,int c,float...v){
            p.setColor(c);Path path=new Path();path.moveTo(v[0],v[1]);for(int i=2;i<v.length;i+=2)path.lineTo(v[i],v[i+1]);
            path.close();a.drawPath(path,p);
        }
        @Override public void onDraw(Canvas a){
            Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);float u=Math.min(getWidth(),getHeight())/24f;
            a.translate((getWidth()-u*24)/2f,(getHeight()-u*24)/2f);a.scale(u,u);
            p.setColor(color);p.setStrokeWidth(1.8f);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);p.setStyle(Paint.Style.STROKE);
            switch(name){
                case "logo":case "cd":case "ag":case "whale":
                    Marks.draw(Main.this,a,name,24);break;
                case "work":
                    a.drawRoundRect(3,3,10,10,2,2,p);a.drawRoundRect(14,3,21,10,2,2,p);
                    a.drawRoundRect(3,14,10,21,2,2,p);a.drawRoundRect(14,14,21,21,2,2,p);break;
                case "chats":
                    Path k=new Path();k.moveTo(7,18);k.lineTo(4,21);k.lineTo(4,7);k.quadTo(4,3,8,3);k.lineTo(17,3);k.quadTo(21,3,21,7);k.lineTo(21,14);k.quadTo(21,18,17,18);k.close();a.drawPath(k,p);
                    a.drawLine(8,9,16,9,p);a.drawLine(8,13,13,13,p);break;
                case "link":
                    a.drawRoundRect(2,4,22,17,3,3,p);a.drawLine(8,21,16,21,p);a.drawLine(12,17,12,21,p);a.drawCircle(12,10,2,p);break;
                case "back":a.drawLine(6,12,19,12,p);a.drawLine(5,12,12,5,p);a.drawLine(5,12,12,19,p);break;
                case "down":a.drawLine(6,9,12,15,p);a.drawLine(12,15,18,9,p);break;
                case "more":p.setStyle(Paint.Style.FILL);for(int i=5;i<=19;i+=7)a.drawCircle(i,12,1.65f,p);break;
                case "plus":a.drawLine(4,12,20,12,p);a.drawLine(12,4,12,20,p);break;
                case "split":a.drawRoundRect(2,3,22,21,4,4,p);a.drawLine(14,4,14,20,p);break;
                case "book":a.drawRoundRect(3,3,21,21,3,3,p);for(int i=7;i<=17;i+=5)a.drawLine(7,i,i==17?14:17,i,p);break;
                case "file":{Path q=new Path();q.moveTo(5,2);q.lineTo(14,2);q.lineTo(20,8);q.lineTo(20,22);q.lineTo(5,22);q.close();a.drawPath(q,p);a.drawLine(14,2,14,8,p);a.drawLine(14,8,20,8,p);a.drawLine(9,13,16,13,p);a.drawLine(9,17,14,17,p);break;}
                case "check":a.drawRoundRect(3,3,21,21,4,4,p);a.drawLine(7,12,11,16,p);a.drawLine(11,16,17,8,p);break;
                case "copy":a.drawRoundRect(8,8,21,21,3,3,p);a.drawLine(4,15,4,4,p);a.drawLine(4,4,15,4,p);break;
                case "share":{Path q=new Path();q.moveTo(3,19);q.quadTo(4,10,18,10);q.moveTo(13,4);q.lineTo(20,10);q.lineTo(13,16);a.drawPath(q,p);break;}
                case "spark":p.setStyle(Paint.Style.FILL);drawShape(a,p,color,11,2,14,9,21,12,14,15,11,22,8,15,1,12,8,9);a.drawCircle(19,4,2,p);break;
                case "go":a.drawLine(9,6,15,12,p);a.drawLine(9,18,15,12,p);break;
                case "files":a.drawRoundRect(2,6,22,20,3,3,p);a.drawLine(4,3,10,3,p);a.drawLine(10,3,13,6,p);break;
                default:a.drawCircle(12,12,4,p);
            }
        }
    }
    Glyph icon(String s,int color){return new Glyph(s,color);}
    class Cover extends Glyph{
        Cover(){super("logo",INK);}
        @Override protected void onMeasure(int width,int height){
            setMeasuredDimension(MeasureSpec.getSize(width),MeasureSpec.getMode(height)==MeasureSpec.EXACTLY?MeasureSpec.getSize(height):dp(156));
        }
        @Override public void onDraw(Canvas canvas){
            int w=getWidth(),h=getHeight();Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new LinearGradient(0,h,w,0,new int[]{0xff1c243b,0xff242d52,0xff364075},null,Shader.TileMode.CLAMP));
            canvas.drawRoundRect(0,0,w,h,dp(22),dp(22),p);
            float edge=Math.min(h*.78f,w*.34f);
            canvas.translate(w-edge-dp(15),(h-edge)/2);
            Marks.draw(Main.this,canvas,"logo",edge);

        }
    }

    LinearLayout root,content;Link api;
    Handler main=new Handler(Looper.getMainLooper());
    ExecutorService pool=Executors.newFixedThreadPool(3);
    boolean visible,syncing,offline;
    int screen=1,filter=0,renderId=0,epoch=0,lastTab=1;
    Reader reader;
    Map<String,Reader.Position> saved=new HashMap<>();
    LinkedHashMap<String,Reader.Cache> recent=new LinkedHashMap<>();
    Pocket pocket;
    final Library library=new Library();
    private JSONObject topicsHome;
    final ArrayList<JSONObject[]> sortedTopics=new ArrayList<>(),interactive=new ArrayList<>();
    private final Map<String,JSONObject[]> byIdentity=new HashMap<>();
    private final Runnable nextBatch=()->{if(visible&&library.loading())refresh();};
    final Relay relay=new Relay(this);
    final Discover discover=new Discover(this);
    final Shelf shelf=new Shelf(this);
    boolean fromThread=false;
    int inboxAt=-1,inboxOffset=0;
    String project="",selected="",file="",query="";
    boolean diff=false,changedOnly=false;
    JSONObject home;
    Map<String,Integer> scrollY=new HashMap<>();
    ScrollView sc;
    String scrollKey="";
    TextView badge,linkStatus;
    long lastSync,elapsed=-1;
    String lastIssue="";
    void showHealth(){
        if(linkStatus==null||screen!=2)return;
        String msg=offline?"连接中断 · "+lastIssue:lastSync>0?"最近同步  "+new java.text.SimpleDateFormat("HH:mm:ss",Locale.ROOT).format(new Date(lastSync))+
            "   ·   "+elapsed+" ms":"正在连接电脑…";
        linkStatus.setText(msg);linkStatus.setTextColor(offline?SALMON:LIME);
    }
    final Runnable timer=new Runnable(){public void run(){if(visible){refresh();main.postDelayed(this,screen==4?1300:3100);}}};
    @Override public void onCreate(Bundle state){
        super.onCreate(state);api=new Link(this);pocket=Pocket.open(this);
        root=col();root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v,ins)->{
            v.setPadding(ins.getSystemWindowInsetLeft(),ins.getSystemWindowInsetTop(),ins.getSystemWindowInsetRight(),ins.getSystemWindowInsetBottom());return ins;
        });
        if(Build.VERSION.SDK_INT>=30)getWindow().setDecorFitsSystemWindows(false);
        setContentView(root);
        home=demo()?Sample.home():json("projects",new JSONArray());render();
    }
    @Override public void onResume(){super.onResume();visible=true;main.removeCallbacks(timer);timer.run();}
    @Override public void onPause(){if(screen==4&&reader!=null)reader.save(false);pocket.flush(null);visible=false;main.removeCallbacks(timer);super.onPause();}
    @Override public void onDestroy(){epoch++;pool.shutdownNow();main.removeCallbacksAndMessages(null);super.onDestroy();}
    boolean demo(){return api.base.isEmpty();}
    JSONArray projects(){return home.optJSONArray("projects");}
    JSONObject proj(){
        if(screen==4&&shelf.book!=null)return shelf.project();
        JSONObject auto=library.project(project);if(auto!=null)return auto;
        JSONArray a=projects();for(int i=0;i<a.length();i++){JSONObject p=a.optJSONObject(i);if(project.equals(p.optString("key")))return p;}
        return json("threads",new JSONArray());
    }
    JSONObject topic(){
        if(shelf.book==null){
            JSONObject auto=library.thread(project,selected);if(auto!=null)return auto;
        }
        JSONArray a=proj().optJSONArray("threads");for(int i=0;i<a.length();i++){JSONObject t=a.optJSONObject(i);if(selected.equals(t.optString("key")))return t;}
        return new JSONObject();
    }
    String when(JSONObject t){
        long date=t.optLong("stamp");if(date==0)return "暂无更新";
        return DateUtils.getRelativeTimeSpanString(date,System.currentTimeMillis(),DateUtils.MINUTE_IN_MILLIS,DateUtils.FORMAT_ABBREV_RELATIVE).toString();
    }
    void toast(String t){Toast.makeText(this,t,Toast.LENGTH_LONG).show();}
    static String error(Exception e){
        if(e instanceof java.net.SocketTimeoutException)return "连接超时，请检查手机与电脑的 Tailscale";
        if(e instanceof IOException&&e.getMessage()!=null&&e.getMessage().matches("(?s).*[\\u4e00-\\u9fff].*"))return e.getMessage();
        return "未能连接。检查 Tailscale、HTTPS 地址和电脑上的爱丽丝在看着你网关。";
    }
    interface Answer{void done(JSONObject o,String err);}
    void request(String path,JSONObject body,Answer cb){
        final int ver=epoch;
        String base=api.base,tk=api.token,tag=path.equals("home")?api.etag:"";
        String route=path.equals("home")?library.path():path;
        pool.submit(()->{
            try{
                JSONObject obj=api.fetch(base,tk,route,body,tag);
                main.post(()->{if(ver==epoch)cb.done(obj,null);});
            }catch(Exception ex){main.post(()->{if(ver==epoch)cb.done(ex instanceof Link.Declined?json("declined",true):null,error(ex));});}
        });
    }
    void refresh(){
        if(syncing||pairing||demo())return;
        syncing=true;
        long began=SystemClock.elapsedRealtime();
        request("home",null,(obj,err)->{
            syncing=false;
            if(err!=null){
                boolean first=!offline;offline=true;lastIssue=err;showHealth();
                if(badge!=null)badge.setText("连接中断");
                if(screen==4&&reader!=null)reader.syncControls();
                if(inbox!=null){if(first)updateInbox();else relay.update();}if(first)toast(err);return;
            }
            elapsed=Math.max(0,SystemClock.elapsedRealtime()-began);lastSync=System.currentTimeMillis();
            received(obj);showHealth();
        });
    }
    void received(JSONObject obj){
        boolean reconnect=offline;offline=false;
        if(badge!=null){badge.setText("●  已连接");badge.setTextColor(LIME);badge.setBackground(shape(0xff193029,15));}
        String prior=topic().optString("rev");
        boolean changed=obj!=null&&obj.has("projects");
        if(changed){
            library.merge(obj);home=obj;api.etag=obj.optString("_tag");topicsHome=null;
            main.removeCallbacks(nextBatch);
            if(library.loading())main.postDelayed(nextBatch,library.more()?40:650);
            if(screen==3&&project.startsWith("g-")&&library.project(project)==null){nav(0);return;}
            if(reader!=null&&shelf.book==null&&!reader.id.equals(topic().optString("identity",selected))){
                reader.save(true);selected=project="";nav(1);toast("记录来源已变化，请重新选择");return;
            }
        }
        topics();
        for(JSONObject[] row:interactive){
            JSONObject t=row[1];String id=Relay.id(t);
            if(changed&&!pocket.posting.contains(id))pocket.updated(t);
            if(!pocket.outstanding(id))continue;
            String nonce=pocket.get(id).optString("nonce");
            if(nonce.equals(Relay.work(t).optString("nonce")))accepted(id,nonce);
            else if(!pocket.posting.contains(id))reconcile(t,false);
        }
        if(screen==1){
            if(changed||reconnect||relay.only)updateInbox();else relay.update();
        }else if((screen==0||screen==3)&&changed)render();
        else if(screen==8&&changed&&!discover.hits.isEmpty())render();
        else if(reader!=null&&shelf.book==null){
            reader.syncControls();
            boolean newRev=!prior.equals(topic().optString("rev"));
            if(reader.retryBody)reader.recoverBody();
            else if(newRev&&!reader.pageRev.equals(topic().optString("rev")))reader.incoming();
        }
    }
    void checkAction(Reader r){
        if(syncing||offline){toast("正在等待最新状态");return;}
        String proof=Pocket.operation(topic());
        syncing=true;api.etag="";
        request("home",null,(fresh,err)->{
            syncing=false;
            if(err!=null||fresh==null){toast("未取得最新状态，未重试操作");return;}
            received(fresh);
            if(!r.alive()||!pocket.verifying(topic())||!proof.equals(Pocket.operation(topic())))return;
            new AlertDialog.Builder(this).setTitle("电脑仍在等待这项操作")
                .setMessage("本次只核对了状态，没有重复提交。请确认电脑当前情况后，再重新选择操作。")
                .setNegativeButton("继续等待",null).setPositiveButton("重新选择",(d,i)->{
                    if(!r.alive()||!proof.equals(Pocket.operation(topic())))return;
                    pocket.get(r.id).remove("control");pocket.flush(null);r.syncControls();
                }).show();
        });
    }
    void accepted(String id,String nonce){
        if(!pocket.confirm(id,nonce))return;
        pocket.flush(null);
        if(reader!=null&&reader.id.equals(id)){
            if(pocket.draft(id).isEmpty())reader.composer.setText("");
            reader.syncControls();
        }
        if(inbox!=null)updateInbox();
    }
    void reconcile(JSONObject t,boolean manual){
        String id=Relay.id(t),nonce=pocket.get(id).optString("nonce");
        if(nonce.isEmpty()||demo()||offline||pocket.posting.contains(id)||pocket.checking.contains(id))return;
        long now=System.currentTimeMillis();
        if(!manual&&now-pocket.lastCheck.getOrDefault(id,0L)<12000)return;
        pocket.lastCheck.put(id,now);pocket.checking.add(id);
        request("receipt?key="+Uri.encode(t.optString("key"))+"&identity="+Uri.encode(id)+"&nonce="+Uri.encode(nonce),null,(reply,err)->{
            pocket.checking.remove(id);
            if(!nonce.equals(pocket.get(id).optString("nonce")))return;
            if(err==null&&reply.optBoolean("accepted")&&id.equals(reply.optString("identity"))&&nonce.equals(reply.optString("nonce"))){
                accepted(id,nonce);if(manual)toast("电脑已收到，未重复发送");return;
            }
            if(!manual||reader==null||!reader.id.equals(id))return;
            if(err!=null){toast(err);return;}
            String original=pocket.get(id).optString("pendingText");
            new AlertDialog.Builder(this).setTitle("网关未找到这次回执")
                .setMessage("先查看原会话。不会自动重发。解除核对后保留草稿，若已另写新内容，可在「•••」找回上次原文。\n\n"+original)
                .setNeutralButton("复制原文",(d,i)->{if(reader!=null&&reader.id.equals(id))reader.rich().copy(original);})
                .setNegativeButton("继续等待",null).setPositiveButton("我已核对",(d,i)->{
                    if(!nonce.equals(pocket.get(id).optString("nonce")))return;
                    pocket.unconfirmed(id);pocket.flush(null);
                    if(reader!=null&&reader.id.equals(id)){
                        if(reader.composer.length()==0)reader.composer.setText(pocket.draft(id));
                        reader.syncControls();
                    }
                }).show();
        });
    }
    void nav(int target){
        if(target!=4)shelf.book=null;
        if(target<=2)lastTab=target;
        screen=target;render();
    }
    int parent=0;
    @Override public void onBackPressed(){
        if(screen==6){nav(5);return;}
        if(screen==4){if(reader.commands!=null&&reader.commands.visible()){reader.commands.close();return;}if(reader.focus){reader.focus(false);return;}reader.save(true);nav(parent);return;}
        if(screen==5&&fromThread){fromThread=false;nav(4);return;}
        if(screen==5||screen==7){nav(3);return;}
        if(screen==3){nav(0);return;}
        if(screen!=1){nav(1);return;}
        super.onBackPressed();
    }
    void render(){
        if(sc!=null)scrollY.put(scrollKey,sc.getScrollY());
        sc=null;renderId++;int id=renderId;
        root.removeAllViews();root.setBackgroundColor(BG);
        int flags=getWindow().getDecorView().getSystemUiVisibility();
        boolean light=screen==4&&"DSH".equals(topic().optString("agent"));
        int bars=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(light?flags|bars:flags&~bars);
        getWindow().setStatusBarColor(light?Color.WHITE:BG);getWindow().setNavigationBarColor(light?Color.WHITE:BG);
        badge=null;linkStatus=null;inbox=null;reader=null;
        if(screen==4){reader=new Reader(this);reader.show();return;}
        if(screen<3){
            LinearLayout l=pad(row(),18,13);l.addView(icon("logo",INK),dp(42),dp(42));space(l,10);
            LinearLayout identity=col();identity.addView(trim(text("爱丽丝在看着你",18,INK,true),1));
            gap(identity,1);TextView mark=text("AliceIsWatching",11,SUB,true);mark.setLetterSpacing(.04f);identity.addView(mark);
            stretch(l,identity);
            badge=pill(demo()?"离线演示":offline?"连接中断":lastSync==0&&!home.has("library")&&projects().length()==0?"连接中":"●  已连接",demo()?SALMON:LIME,demo()?0xff362822:0xff193029);
            badge.setOnClickListener(v->nav(2));l.addView(badge);root.addView(l,W,H);
        }else{
            LinearLayout l=pad(row(),9,6);Glyph back=icon("back",INK);
            back.setContentDescription("返回");pad(back,12,12);action(back,this::onBackPressed,BG,24);
            l.addView(back,dp(48),dp(48));space(l,5);
            String t=screen==8?"搜索正文":screen==9?"离线阅读":screen==3?proj().optString("name"):screen==5?"文件与改动":screen==6?file.substring(file.lastIndexOf('/')+1):"询问 Codex";
            stretch(l,trim(text(t,19,INK,true),1));
            if(screen==6){
                TextView mode=pill(diff?"查看原文":"查看差异",SALMON,0xff392820);
                mode.setOnClickListener(v->{diff=!diff;render();});l.addView(mode);
            }
            space(l,9);root.addView(l,W,H);
        }
        if(screen==1){all();bottomTabs();return;}
        sc=new ScrollView(this);sc.setVerticalScrollBarEnabled(false);sc.setFillViewport(true);
        scrollKey=""+screen+":"+(screen>=3&&screen<8?project:"")+(screen==6?file+diff:"");
        content=pad(col(),20,6);sc.addView(content,W,H);
        root.addView(sc,new LinearLayout.LayoutParams(W,0,1));
        switch(screen){
            case 0:work();break;

            case 2:connect();break;
            case 3:projectPage();break;
            case 5:files();break;
            case 6:code();break;
            case 7:review();break;
            case 8:discover.show();break;
            case 9:shelf.show();break;
        }
        gap(content,28);
        int y=scrollY.containsKey(scrollKey)?scrollY.get(scrollKey):0;
        if(y!=0)sc.post(()->{if(id==renderId)sc.scrollTo(0,y);});
        if(screen<=2)bottomTabs();
    }
    void bottomTabs(){
        line(root);LinearLayout tabs=pad(row(),12,5);
        String[] ns={"项目","会话","连接"},icons={"work","chats","link"};
        for(int i:new int[]{1,0,2}){
            final int x=i;LinearLayout box=pad(col(),0,7);box.setGravity(Gravity.CENTER);
            int c=i==screen?LIME:SUB;box.addView(icon(icons[i],c),dp(23),dp(23));gap(box,4);
            TextView label=text(ns[i],12,c,i==screen);label.setGravity(Gravity.CENTER);
            box.addView(label,W,H);
            action(box,()->nav(x),BG,16);stretch(tabs,box);
        }
        root.addView(tabs,W,H);
    }

    ArrayList<JSONObject[]> topics(){
        if(topicsHome==home)return sortedTopics;
        topicsHome=home;sortedTopics.clear();interactive.clear();byIdentity.clear();
        for(int i=0;i<projects().length();i++){
            JSONObject p=projects().optJSONObject(i);JSONArray a=p.optJSONArray("threads");
            for(int j=0;j<a.length();j++){
                JSONObject[] row={p,a.optJSONObject(j)};
                sortedTopics.add(row);byIdentity.put(Relay.id(row[1]),row);
                if(!row[1].optBoolean("history"))interactive.add(row);
            }
        }
        Collections.sort(sortedTopics,(a,b)->Long.compare(b[1].optLong("stamp"),a[1].optLong("stamp")));
        return sortedTopics;
    }
    JSONObject[] indexed(String id){
        topics();return byIdentity.get(id);
    }
    void openChat(JSONObject p,JSONObject t){
        if(t.optBoolean("invalid")){toast("电脑上的记录已变化，请重新选择记录并启动网关");return;}
        if(screen==1&&inbox!=null){inboxAt=inbox.getFirstVisiblePosition();inboxOffset=inbox.getChildCount()==0?0:inbox.getChildAt(0).getTop();}
        parent=screen;project=p.optString("key");selected=t.optString("key");fromThread=false;nav(4);
    }
    void work(){
        ArrayList<JSONObject[]> list=topics();
        LinearLayout head=row();stretch(head,text("工作台",30,INK,true));head.addView(text(projects().length()+" 个项目  /  "+list.size()+" 条会话",13,SUB,false));
        content.addView(head);gap(content,17);
        FrameLayout frame=new FrameLayout(this);
        frame.addView(new Cover(),new FrameLayout.LayoutParams(W,W));
        LinearLayout info=pad(col(),20,19);
        info.addView(text(list.isEmpty()?"本地工作区":"最近更新",12,0xffddd3ee,true));
        gap(info,9);
        String n=list.isEmpty()?"连接你的电脑":list.get(0)[0].optString("name");
        TextView title=trim(text(n,23,INK,true),1);title.setMaxWidth(dp(206));info.addView(title);
        gap(info,5);
        info.addView(text(list.isEmpty()?"查看私网和项目配置":list.get(0)[1].optString("agent")+"   /   "+when(list.get(0)[1]),13,0xffcdc5db,false));
        gap(info,21);
        info.addView(text(list.isEmpty()?"查看连接  →":"继续阅读  →",14,0xffffb293,true));
        frame.addView(info,W,H);frame.setOnClickListener(v->{if(list.isEmpty())nav(2);else openChat(list.get(0)[0],list.get(0)[1]);});
        content.addView(frame,W,H);gap(content,25);
        content.addView(heading("我的项目",""));gap(content,12);
        if(projects().length()==0)empty(content,offline?"暂时离线，请检查连接":"正在等待电脑同步…");
        for(int i=0;i<Math.min(projectLimit,projects().length());i++){
            JSONObject p=projects().optJSONObject(i);JSONArray a=p.optJSONArray("threads");
            LinearLayout card=pad(row(),15,16);
            int accent=new int[]{SALMON,VIOLET,LIME}[i%3];
            FrameLayout mark=new FrameLayout(this);mark.setBackground(shape((accent&0xffffff)|0x1c000000,14));
            mark.addView(icon("files",accent),new FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER));
            card.addView(mark,dp(46),dp(46));space(card,13);
            LinearLayout body=col();body.addView(trim(text(p.optString("name"),17,INK,true),1));gap(body,7);
            LinkedHashSet<String> tags=new LinkedHashSet<>();for(int k=0;k<a.length();k++){tags.add(a.optJSONObject(k).optString("agent"));}
            String detail=a.length()==0?"文件与 Git":TextUtils.join("  ·  ",tags);
            body.addView(trim(text(detail,13,SUB,false),1));stretch(card,body);space(card,6);
            if("running".equals(p.optString("status")))card.addView(pill("分析中",LIME,0xff1d372e));
            else card.addView(text(""+a.length(),15,SUB,false));space(card,7);
            card.addView(icon("go",SUB),dp(18),dp(18));
            action(card,()->{project=p.optString("key");showLimit=30;nav(3);},CARD,17);
            content.addView(card,W,H);gap(content,11);
        }
        if(projects().length()>projectLimit)content.addView(button("更多项目",false,()->{projectLimit+=24;render();}),W,H);
        if(demo()){
            gap(content,7);
            TextView t=button("配对我的 Windows 电脑",true,()->nav(2));content.addView(t,W,H);
        }
    }
    void topicRow(JSONObject p,JSONObject t,boolean showProject){
        boolean cd=t.optString("agent").equals("Codex");
        boolean dsh="DSH".equals(t.optString("agent"));int c=cd?LIME:dsh?0xff8db5ff:VIOLET;
        LinearLayout l=panel(),top=row();top.addView(icon(cd?"cd":dsh?"whale":"ag",c),dp(20),dp(20));space(top,7);
        top.addView(text(t.optString("agent"),13,c,true));space(top,9);
        stretch(top,trim(text(showProject?p.optString("name"):"",12,SUB,false),1));space(top,5);top.addView(text(when(t),12,SUB,false));
        l.addView(top);gap(l,10);l.addView(trim(text(t.optString("title"),16,INK,true),2));
        if(!t.optString("title").equals(t.optString("hint"))){gap(l,6);l.addView(trim(text(t.optString("hint"),14,SUB,false),2));}
        action(l,()->openChat(p,t),CARD,17);content.addView(l,W,H);gap(content,12);
    }
    String sessionSearch="";
    LinearLayout avatar(boolean cd,boolean dsh,int d){
        LinearLayout box=col();box.setGravity(Gravity.CENTER);

        box.addView(icon(cd?"cd":dsh?"whale":"ag",cd?LIME:dsh?0xff8db5ff:VIOLET),dp(d),dp(d));return box;
    }
    String actionLabel(JSONObject t){return relay.category(t);}
    class ThreadRow extends LinearLayout{
        TextView agent,stamp,title,hint,owner;LinearLayout glyph;
        ThreadRow(){
            super(Main.this);setOrientation(VERTICAL);setPadding(dp(20),0,dp(20),0);
            LinearLayout r=pad(row(),0,15);r.setGravity(Gravity.TOP);
            glyph=col();r.addView(glyph,dp(40),dp(40));space(r,12);LinearLayout info=col();
            LinearLayout a=row();agent=text("",13,SUB,true);a.addView(agent);space(a,7);
            owner=trim(text("",12,SUB,false),1);stretch(a,owner);space(a,5);stamp=text("",12,SUB,false);a.addView(stamp);
            info.addView(a);gap(info,7);title=trim(text("",17,INK,true),1);info.addView(title);gap(info,6);
            hint=trim(text("",14,SUB,false),2);hint.setLineSpacing(dp(4),1);info.addView(hint);
            stretch(r,info);addView(r,W,H);line(this);
        }
        void bind(JSONObject p,JSONObject t){
            boolean cd=t.optString("agent").equals("Codex"),dsh=t.optString("agent").equals("DSH");int c=cd?LIME:dsh?0xff8db5ff:VIOLET;
            glyph.removeAllViews();glyph.addView(avatar(cd,dsh,40),W,W);
            String label=actionLabel(t);if(relay.draft(t))label+="  ·  草稿";
            agent.setText(t.optString("agent"));agent.setTextColor(c);
            owner.setText(" /  "+p.optString("name")+(t.has("ref")?"   ·   "+t.optString("ref"):""));stamp.setText(when(t));
            title.setText((relay.changed(t)?"●  ":"")+t.optString("title"));String subtitle=t.optString("hint").replaceAll("[#*\u0060]","").trim();
            if(subtitle.equals(t.optString("title")))subtitle=t.optString("source","最近更新");
            SpannableStringBuilder x=new SpannableStringBuilder(label+"   "+subtitle);
            x.setSpan(new ForegroundColorSpan(label.startsWith("待")||label.equals("需检查")?SALMON:label.equals("只读")?SUB:c),0,label.length(),33);
            hint.setText(x);action(this,()->openChat(p,t),BG,0);
        }
    }
    ListView inbox;
    BaseAdapter listAdapter;
    ArrayList<JSONObject[]> filtered=new ArrayList<>();
    TextView count,inboxHint,discoveryStatus;
    void updateInbox(){
        if(inbox==null)return;
        filtered.clear();String needle=sessionSearch.toLowerCase(Locale.ROOT).trim();
        ArrayList<JSONObject[]> rows=topics();
        relay.update();
        if(relay.only){
            rows=new ArrayList<>(interactive);
            Collections.sort(rows,(x,y)->Integer.compare(relay.rank(x[1]),relay.rank(y[1])));
        }
        for(JSONObject[] z:rows){
            if(relay.only&&relay.rank(z[1])==9)continue;
            JSONObject t=z[1];String provider=t.optString("agent");
            if(filter>0&&!(filter==1?"Codex":filter==2?"Antigravity":"DSH").equals(provider))continue;
            if(!needle.isEmpty()&&!(provider+" "+z[0].optString("name")+" "+t.optString("title")+" "+t.optString("hint")+" "+t.optString("ref")).toLowerCase(Locale.ROOT).contains(needle))continue;
            filtered.add(z);
        }
        if(inboxHint!=null)inboxHint.setText(offline?"暂时连不上电脑\n点这里打开离线收藏":
            !sessionSearch.isEmpty()||filter!=0?"没有匹配的会话，试试其他来源":
            library.loading()?"正在读取电脑上的会话…":"等待本机 Agent 产生会话\n有新消息时会自动显示");
        String summary=library.status();
        discoveryStatus.setText(summary);discoveryStatus.setVisibility(summary.isEmpty()?View.GONE:View.VISIBLE);
        count.setText(filtered.size()==topics().size()?filtered.size()+" 条":filtered.size()+" / "+topics().size());
        listAdapter.notifyDataSetChanged();
    }
    void all(){
        LinearLayout head=pad(row(),20,5);stretch(head,text("会话",29,INK,true));count=text("",14,SUB,false);
        head.addView(count);space(head,8);
        TextView local=pad(text("离线",14,LIME,true),8,12);
        local.setOnClickListener(v->nav(9));head.addView(local);space(head,4);
        TextView search=pad(text(sessionSearch.isEmpty()?"搜索":"清空搜索",14,SALMON,true),6,12);
        head.addView(search);search.setOnClickListener(v->{
            if(!sessionSearch.isEmpty()){sessionSearch="";render();return;}
            discover.choose();
        });
        root.addView(head,W,H);
        LinearLayout tabs=pad(row(),20,9);
        int k=0;for(String s:new String[]{"全部","Codex","Antigravity","DSH"}){
            int i=k++;TextView t=pad(text(s,13,i==filter?BG:SUB,true),1,10);t.setGravity(Gravity.CENTER);
            t.setMinHeight(dp(42));action(t,()->{filter=i;relay.only=false;render();},i==filter?LIME:CARD,14);
            if(i!=0)space(tabs,5);tabs.addView(t,new LinearLayout.LayoutParams(0,H,i==2?1.52f:i==0?.72f:1));
        }
        root.addView(tabs,W,H);
        discoveryStatus=pad(text("",12,SUB,false),20,5);
        discoveryStatus.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("电脑自动发现")
            .setMessage(library.sources()+"\n\n当前 Windows 账户的会话会自动更新。点开会话时才加载正文。").setPositiveButton("知道了",null).show());
        root.addView(discoveryStatus,W,H);
        relay.mount();
        FrameLayout container=new FrameLayout(this);
        inbox=new ListView(this);inbox.setDivider(null);inbox.setSelector(new ColorDrawable(0));inbox.setVerticalScrollBarEnabled(false);
        TextView zero=pad(text("",15,SUB,false),24,30);
        zero.setOnClickListener(v->{if(offline)nav(9);});
        inboxHint=zero;zero.setGravity(Gravity.CENTER);container.addView(zero,W,W);container.addView(inbox,W,W);inbox.setEmptyView(zero);
        listAdapter=new BaseAdapter(){
            public int getCount(){return filtered.size();}
            public Object getItem(int i){return filtered.get(i);}
            public long getItemId(int i){return Relay.id(filtered.get(i)[1]).hashCode();}
            public boolean hasStableIds(){return true;}
            public View getView(int i,View old,ViewGroup root){
                ThreadRow view=old instanceof ThreadRow?(ThreadRow)old:new ThreadRow();
                view.bind(filtered.get(i)[0],filtered.get(i)[1]);return view;
            }
        };
        inbox.setAdapter(listAdapter);updateInbox();
        root.addView(container,new LinearLayout.LayoutParams(W,0,1));
        if(inboxAt>=0){inbox.setSelectionFromTop(inboxAt,inboxOffset);inboxAt=-1;}
    }
    int showLimit=30,projectLimit=24;

    void goApp(String pkg,String fallback){
        try{
            Intent in=pkg==null?null:getPackageManager().getLaunchIntentForPackage(pkg);
            if(in==null&&fallback!=null&&fallback.startsWith("https://"))in=new Intent(Intent.ACTION_VIEW,Uri.parse(fallback));
            if(in==null){toast("请先安装对应的 Android 应用");return;}
            startActivity(in);
        }catch(Exception ex){toast("没有找到对应应用");}
    }
    void original(boolean cd){
        if(cd)goApp("com.openai.chatgpt",null);else goApp(null,"https://antigravity.google.com/");
    }
    void projectPage(){
        JSONObject p=proj();
        if(!p.optBoolean("history")){
            LinearLayout actions=row();
            stretch(actions,button("文件与改动",true,()->{query="";changedOnly=false;nav(5);}));
            space(actions,10);
            stretch(actions,button("询问 Codex",false,()->nav(7)));content.addView(actions);
        }
        if(p.optString("preview").startsWith("https://")){
            gap(content,10);content.addView(button("浏览器打开项目预览  ↗",false,()->goApp(null,p.optString("preview"))),W,H);
        }
        if(!p.optString("status").isEmpty()){
            gap(content,16);LinearLayout result=panel();
            result.addView(text("Codex   /   "+(p.optString("status").equals("running")?"正在分析":"最近一次提问"),13,LIME,true));gap(result,10);
            result.addView(text(p.optString("question"),16,INK,true));gap(result,8);
            TextView a=text(p.optString("result"),15,SUB,false);a.setTextIsSelectable(true);result.addView(a);content.addView(result);
        }
        gap(content,23);content.addView(heading("会话记录","按更新时间"));gap(content,12);
        int shown=0;
        for(JSONObject[] r:topics())if(project.equals(r[0].optString("key"))){if(++shown>showLimit)break;topicRow(r[0],r[1],false);}
        if(shown==0)empty(content,"暂未发现会话。");
        if(shown>showLimit)content.addView(button("显示更多",false,()->{showLimit+=30;render();}));
    }
    void review(){
        JSONObject p=proj();gap(content,6);
        content.addView(text(p.optString("name"),22,INK,true));gap(content,14);
        if(!p.optBoolean("review")){
            empty(content,demo()?"演示模式不会调用模型。配对电脑时为项目开启「Codex 只读提问」即可使用。":"电脑未为本项目开启只读提问。需要时，在 projects.json 将本项目 Review 改为 true，并重启网关。");
            content.addView(button("返回项目",false,()->nav(3)),W,H);return;
        }
        content.addView(text("新建一次独立的 Codex CLI 只读分析，使用电脑账号及额度，不续接已有对话。结果保留到下次提问或网关退出。",14,SUB,false));gap(content,16);
        EditText a=input("想了解项目的哪一部分？");a.setSingleLine(false);a.setMinLines(5);a.setGravity(Gravity.TOP|Gravity.START);content.addView(a,W,H);gap(content,14);
        int rid=renderId;
        TextView send=button("发送到电脑",true,()->{});
        send.setOnClickListener(v->{
            String prompt=a.getText().toString().trim();if(prompt.isEmpty()){toast("请先填写问题");return;}
            send.setEnabled(false);
            request("ask?key="+project,json("text",prompt),(result,err)->{
                if(rid!=renderId)return;
                send.setEnabled(true);if(err!=null){toast(err);return;}
                toast("电脑已接收");nav(3);refresh();
            });
        });content.addView(send,W,H);
    }
    boolean pairing;
    void pair(String url,String code,boolean renew){
        if(pairing)return;
        if(!code.matches("[0-9]{12}")){toast("配对码是 12 位数字");return;}
        if(!pocket.posting.isEmpty()){toast("请等当前操作提交完毕");return;}
        if(renew&&!url.equals(api.base))return;
        pairing=true;
        final AlertDialog pending=new AlertDialog.Builder(this).setTitle("正在配对…").setMessage(url).setCancelable(false).show();
        final int ver=++epoch;syncing=false;pocket.checking.clear();
        if(renew)pocket.flush(null);
        pool.submit(()->{
            try{
                JSONObject reply=api.fetch(url,"","pair",json("code",code),"");
                String token=reply.getString("token");
                if(token.isEmpty())throw new IOException("未能完成配对");
                api.remember(url,token,renew);
                main.post(()->{
                    if(ver!=epoch||isDestroyed())return;
                    pending.dismiss();pairing=false;offline=false;lastSync=0;lastIssue="";project=selected="";
                    library.clear();projectLimit=24;home=json("projects",new JSONArray());scrollY.clear();saved.clear();recent.clear();
                    if(!renew)pocket=Pocket.open(this);discover.clear();
                    relay.only=false;relay.desktop=null;filter=0;sessionSearch="";nav(1);refresh();
                });
            }catch(Exception ex){main.post(()->{
                if(ver!=epoch||isDestroyed())return;
                pending.dismiss();pairing=false;toast(error(ex));
            });}
        });
    }
    void renew(){
        EditText pin=input("电脑上的新 12 位配对码");
        pin.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        String url=api.base;
        new AlertDialog.Builder(this).setTitle("确认是同一台电脑？")
            .setMessage(url+"\n\n仅原地址、原会话可继续使用本机草稿和阅读位置。重启网关后旧回执失效，请先核对待发消息。")
            .setView(pin).setNegativeButton("取消",null)
            .setPositiveButton("保留并重配",(d,i)->pair(url,pin.getText().toString().trim(),true)).show();
    }
    void connect(){
        content.addView(text("连接",28,INK,true));gap(content,18);
        LinearLayout p=panel();
        if(demo()){
            p.addView(text("配对 Windows",18,INK,true));gap(p,8);
            p.addView(text("两台设备连接同一 Tailscale，填入电脑显示的私网 HTTPS 地址与一次性配对码。",14,SUB,false));gap(p,15);
            EditText addr=input("电脑名.网络名.ts.net:8443");
            addr.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
            EditText pin=input("12 位配对码");pin.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            p.addView(addr,W,H);gap(p,10);p.addView(pin,W,H);gap(p,13);
            TextView send=button("安全配对",true,()->{});p.addView(send,W,H);
            send.setOnClickListener(v->{
                String code=pin.getText().toString().replace(" ","");
                if(!code.matches("[0-9]{12}")){toast("配对码是 12 位数字");return;}
                String url;
                try{url=Link.origin(addr.getText().toString());}catch(Exception e){toast("请检查 HTTPS 地址");return;}
                pair(url,code,false);
            });
        }else{
            p.addView(text("Windows  网关",18,INK,true));gap(p,7);p.addView(text(api.base,14,SUB,false));gap(p,17);
            linkStatus=text("",14,LIME,false);showHealth();p.addView(linkStatus,W,H);gap(p,14);
            p.addView(button("立即同步",true,()->{api.etag="";linkStatus.setText("正在同步…");refresh();}),W,H);gap(p,10);
            p.addView(button("同一电脑重新配对 · 保留草稿",false,this::renew),W,H);gap(p,10);
            p.addView(button("解除本机配对",false,()->new AlertDialog.Builder(this).setTitle("清除手机上的配对？").setMessage("这会清除手机上的草稿、阅读位置及待核对消息。若只是重启网关，请返回选择「同一电脑重新配对」。立即撤销旧连接可在电脑按 P 并回车。").setNegativeButton("取消",null).setPositiveButton("清除",(d,i)->{
                pocket.detach();discover.clear();api.forget();library.clear();projectLimit=24;epoch++;syncing=offline=false;home=Sample.home();project=selected="";scrollY.clear();saved.clear();recent.clear();pocket=Pocket.open(this);relay.only=false;relay.desktop=null;nav(2);
            }).show()),W,H);
        }
        content.addView(p);gap(content,24);content.addView(heading("原应用入口",""));gap(content,9);
        String[] names={"ChatGPT  /  Codex","Antigravity Web","RustDesk 桌面","DSH Go · 第三方客户端"};
        for(int i=0;i<names.length;i++){
            int n=i;LinearLayout l=pad(row(),16,17);stretch(l,text(names[i],15,INK,true));l.addView(text("↗",17,SUB,false));
            action(l,()->{if(n==2)goApp("com.carriez.flutter_hbb",null);else if(n==3)goApp("io.github.ccch1mneyyy.dsh_app",null);else original(n==0);},CARD,14);
            content.addView(l,W,H);gap(content,8);
        }
        empty(content,"需在原应用选择电脑和会话。\nAliceIsWatching 1.2  /  Android");
    }

    private void files(){
        int id=renderId;
        LinearLayout top=row();EditText f=input("搜索路径或文件名");f.setText(query);f.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        stretch(top,f);space(top,8);top.addView(button("搜索",true,()->{query=f.getText().toString().trim();sc.scrollTo(0,0);render();}));
        f.setOnEditorActionListener((v,i,e)->{query=f.getText().toString().trim();sc.scrollTo(0,0);render();return true;});
        content.addView(top);gap(content,13);
        TextView summary=text("正在读取文件列表…",13,SUB,false);LinearLayout status=row();stretch(status,summary);
        TextView toggle=pill(changedOnly?"查看全部":"仅改动",SALMON,0xff3a2922);
        toggle.setOnClickListener(v->{query=f.getText().toString().trim();changedOnly=!changedOnly;render();});status.addView(toggle);content.addView(status);gap(content,10);
        LinearLayout body=col();content.addView(body,W,H);
        Answer cb=(obj,err)->{
            if(id!=renderId)return;
            if(err!=null){summary.setText("未载入");empty(body,err);return;}
            JSONArray a=obj.optJSONArray("list");int count=obj.optInt("count");
            summary.setText(count>240?"仅显示前 240 个匹配项":"匹配 "+count+" 个  /  已跟踪 "+obj.optInt("total"));
            for(int i=0;i<a.length();i++){
                JSONObject item=a.optJSONObject(i);
                String name=item.optString("name"),statusCode=item.optString("code");
                if(changedOnly&&statusCode.isEmpty())continue;
                int idx=name.lastIndexOf('/');
                LinearLayout r=pad(row(),4,13),b=col();
                b.addView(trim(text(name.substring(idx+1),16,INK,true),1));
                if(idx>=0){gap(b,4);b.addView(trim(text(name.substring(0,idx),13,SUB,false),1));}
                stretch(r,b);space(r,6);if(!statusCode.isEmpty())r.addView(pill(statusCode,SALMON,0xff3a2922));
                space(r,5);r.addView(icon("go",SUB),dp(18),dp(18));line(body);body.addView(r,W,H);
                action(r,()->{file=name;diff=!statusCode.isEmpty();nav(6);},BG,9);
            }
            if(body.getChildCount()==0)empty(body,"没有符合条件的文件");
        };
        if(demo())cb.done(Sample.files(query),null);else request("files?key="+project+"&q="+Uri.encode(query),null,cb);
    }
    void code(){
        int id=renderId;
        content.addView(text(file,13,SUB,false));gap(content,12);
        TextView body=pad(text("正在载入…",14,INK,false),12,16);body.setTypeface(Typeface.MONOSPACE);
        body.setTextIsSelectable(true);body.setLineSpacing(dp(5),1);body.setBackground(shape(CARD,14));content.addView(body,W,H);
        Answer cb=(o,err)->{
            if(id!=renderId)return;if(err!=null){body.setText(err);return;}
            String s=o.optString("text");if(!diff){body.setText(s.isEmpty()?"空文件":s);return;}
            SpannableStringBuilder out=new SpannableStringBuilder();
            for(String l:s.split("\n")){
                int from=out.length();out.append(l).append("\n");
                int color=l.startsWith("+")?LIME:l.startsWith("-")?0xffff8e93:l.startsWith("@@")?VIOLET:INK;
                if(color!=INK)out.setSpan(new ForegroundColorSpan(color),from,out.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            body.setText(out);
        };
        if(demo())cb.done(json("text",Sample.file(file,diff)),null);else request("file?key="+project+"&name="+Uri.encode(file)+"&diff="+(diff?"1":"0"),null,cb);
    }

}
