package studio.prism.deck;
import android.app.*;
import android.net.Uri;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;
import static studio.prism.deck.Main.*;
import static studio.prism.deck.Sample.json;

final class Reader {
    final Main a;
    final String key,agent,id;
    final boolean cd,local;
    final Studio ui;
    final int accent;
    SharedPreferences prefs;
    int font;
    boolean wrap;
    String needle="",pageRev="";
    ArrayList<JSONObject> items=new ArrayList<>();
    ListView feed;
    final ArrayList<JSONObject> rows=new ArrayList<>();
    final Map<Long,Integer> heights=new HashMap<>();
    int turnStart;
    TextView focusButton,planButton;
    LinearLayout dock,docs;
    boolean focus;
    // The final short exchange occupies at least a screen. Android ListView otherwise
    // back-fills from the previous answer and clips its heading on first entry.
    final class PageCard extends LinearLayout {
        int index;
        PageCard(){super(a);setOrientation(VERTICAL);}
        @Override protected void onMeasure(int width,int height){
            super.onMeasure(width,height);
            if(index>=rows.size())return;
            int h=getMeasuredHeight();
            heights.put(rows.get(index).optLong("id"),h);
            if(index!=rows.size()-1||turnStart<0)return;
            int gap=feed.getHeight()-feed.getPaddingTop()-feed.getPaddingBottom();
            for(int i=turnStart;i<index&&gap>h;i++){
                Integer prev=heights.get(rows.get(i).optLong("id"));
                if(prev==null)return;
                gap-=prev;
            }
            if(gap>h)setMeasuredDimension(getMeasuredWidth(),gap);
        }
    }
    void rebuildRows(){
        rows.clear();heights.clear();turnStart=-1;
        for(int i=0;i<items.size();i++){
            JSONObject m=items.get(i);
            if("me".equals(m.optString("role")))turnStart=rows.size();
            if("activity".equals(m.optString("role"))){
                StringBuilder detail=new StringBuilder(m.optString("text"));int start=i;
                while(i+1<items.size()&&"activity".equals(items.get(i+1).optString("role"))){
                    detail.append("\n").append(items.get(++i).optString("text"));
                }
                if(start!=i)m=json("id",m.optLong("id"),"mark",m.optString("mark"),"role","activity","time",m.optString("time"),"text",detail.toString(),"count",1+i-start);
            }
            rows.add(m);
        }
        if(turnStart<0)turnStart=rows.size()-1;
    }
    int top(){return feed.getChildCount()==0?0:feed.getChildAt(0).getTop()-feed.getPaddingTop();}
    void goEnd(){
        if(rows.isEmpty())return;
        tailRequested=true;((Timeline)feed).place(rows.size(),0);
    }
    // A ListView row may contain hundreds of code lines. Jump to the rendered match, not the row header.
    boolean locate(View node,View row,int index){
        if(node instanceof TextView){
            TextView t=(TextView)node;
            if(!(t.getText() instanceof Spanned)||t.getLayout()==null)return false;
            Spanned body=(Spanned)t.getText();
            android.text.style.BackgroundColorSpan[] marks=body.getSpans(0,body.length(),android.text.style.BackgroundColorSpan.class);
            for(android.text.style.BackgroundColorSpan mark:marks){
                if(mark.getBackgroundColor()!=0xff79462c)continue;
                int at=body.getSpanStart(mark);
                Layout layout=t.getLayout();
                int y=t.getTotalPaddingTop()+layout.getLineTop(layout.getLineForOffset(at));
                Rect point=new Rect(0,y,1,y+1);feed.offsetDescendantRectToMyCoords(t,point);
                if(t.getParent() instanceof HorizontalScrollView){
                    ((HorizontalScrollView)t.getParent()).scrollTo(Math.max(0,(int)layout.getPrimaryHorizontal(at)-a.dp(32)),0);
                }
                if(point.top>feed.getHeight()-a.dp(64)||point.top<0){
                    feed.setSelectionFromTop(index,row.getTop()-point.top+a.dp(52));
                    ((Timeline)feed).commitJump();
                }
                return true;
            }
        }else if(node instanceof ViewGroup){
            ViewGroup group=(ViewGroup)node;
            for(int i=0;i<group.getChildCount();i++)if(locate(group.getChildAt(i),row,index))return true;
        }
        return false;
    }
    final class Timeline extends ListView{
        Timeline(){super(a);}
        int destination=-1,displacement;
        void place(int at,int y){
            destination=at;displacement=y;
            setSelectionFromTop(at,y);
        }
        void commitJump(){layoutChildren();}
        @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
            super.onLayout(changed,l,t,r,b);
            // DataSetObserver can restore the old stable ID on the first layout.
            // Apply explicit navigation after that pass, before the first frame.
            if(destination>=0){
                int at=destination;destination=-1;
                if(at<getCount()&&(getFirstVisiblePosition()!=at||top()!=displacement)){
                    setSelectionFromTop(at,displacement);commitJump();
                }
            }
            if(reveal>=0){
                int requested=reveal;reveal=-1;
                if(requested!=getFirstVisiblePosition()){
                    setSelectionFromTop(requested,0);commitJump();
                }
                View row=getChildAt(requested-getFirstVisiblePosition());
                if(row!=null)locate(row,row,requested);
            }else if(tailRequested&&getChildCount()!=0){
                tailRequested=false;
                int distance=getChildAt(getChildCount()-1).getBottom()-getHeight()+getPaddingBottom();
                if(distance>0){setSelectionFromTop(getLastVisiblePosition(),getChildAt(getChildCount()-1).getTop()-distance);commitJump();}
            }
        }
    }
    EditText composer;
    Commands commands;
    BaseAdapter adapter;
    TextView status,prev,send,latest;
    LinearLayout toolRail;
    boolean more=false,waiting=false,busy=false,unseen=false,sending=false;
    long before;
    final Set<Long> opened=new HashSet<>();
    final ArrayList<Integer> matches=new ArrayList<>();
    int match;int reveal=-1;
    boolean tailRequested,later,retryBody;
    JSONObject requestedAnchor;
    long retryAt;
    int tries;
    boolean history(){return !local&&a.topic().optBoolean("history");}
    boolean canResume(){return a.demo()||a.home.optBoolean("continuity");}
    String path(String endpoint){return endpoint+"?key="+Uri.encode(key)+"&identity="+Uri.encode(id);}
    void snapshot(){
        if(!alive()||feed==null||feed.getChildCount()==0||rows.isEmpty())return;
        int at=feed.getFirstVisiblePosition()-1;
        JSONObject row=rows.get(Math.max(0,Math.min(at,rows.size()-1)));
        String mark=row.optString("mark");if(mark.isEmpty())return;
        long off=row.optLong("id");
        if(local){
            a.pocket.put(id,"localOffset",off,"localY",top(),"localMark",mark,"localWidth",feed.getWidth(),"localFont",font);
            a.pocket.schedule();return;
        }
        a.pocket.last=id;
        a.pocket.put(id,"offset",off,"mark",mark,"y",at<0?0:top(),"width",feed.getWidth(),"font",font,"expanded",opened.contains(off));
        if(!later&&!unseen&&atEnd()&&!items.isEmpty())a.pocket.put(id,"seen",items.get(items.size()-1).optString("mark"));
        a.pocket.schedule();
    }
    void recoverBody(){
        if(!retryBody||waiting||a.offline||System.currentTimeMillis()<retryAt)return;
        if(items.isEmpty())load(requestedAnchor==null?"latest":"restore");
        else if(!focus&&needle.isEmpty()&&atEnd()&&!later)load("update");
    }
    static final class Position{int y,at;}
    static final class Cache{
        ArrayList<JSONObject> items;String rev;
        long before;boolean more,unseen,later;Set<Long> expanded;
    }
    Reader(Main main){
        a=main;key=a.selected;local=a.shelf.book!=null;
        id=a.topic().optString("identity",key);
        agent=a.topic().optString("agent");cd=agent.equals("Codex");
        ui=Studio.forSession(this);accent=ui.accent;
        prefs=a.getSharedPreferences("reading",Context.MODE_PRIVATE);
        font=prefs.getInt("size",ui.bodySize());wrap=prefs.getBoolean("wrap",true);
    }
    boolean alive(){return a.reader==this&&a.screen==4&&!a.isDestroyed();}
    Rich rich(){return new Rich(a,font,accent,wrap,needle);}
    void save(boolean leaving){
        if(composer!=null)a.pocket.rememberDraft(id,composer.getText().toString());
        snapshot();a.pocket.schedule();if(local)return;
        if(items.isEmpty())return;
        Position pos=new Position();pos.at=feed.getFirstVisiblePosition();
        pos.y=top();
        a.saved.put(id,pos);
        if(leaving){
            Cache s=new Cache();s.items=items;s.rev=pageRev;s.before=before;s.more=more;
            s.unseen=unseen||waiting;s.later=later;s.expanded=opened;
            a.recent.remove(id);a.recent.put(id,s);
            if(a.recent.size()>5){String old=a.recent.keySet().iterator().next();a.recent.remove(old);a.saved.remove(old);}
        }
    }
    void show(){
        JSONObject topic=a.topic();
        if(local){
            LinearLayout bar=ui.top();
            bar.addView(a.icon(Marks.icon(agent),accent),a.dp(24),a.dp(24));a.space(bar,8);
            a.stretch(bar,a.trim(a.text(topic.optString("title"),16,ui.ink,true),1));
            bar.addView(ui.link("离线收藏",ui.accent,this::format));ui.rule(a.root);
        }else ui.header();
        planButton=a.pad(a.text("",13,accent,true),20,10);
        planButton.setVisibility(View.GONE);planButton.setOnClickListener(v->plan());a.root.addView(planButton,W,H);
        feed=new Timeline();feed.setDivider(null);feed.setSelector(new ColorDrawable(0));feed.setClipToPadding(true);
        feed.setPadding(0,0,0,a.dp(12));feed.setVerticalScrollBarEnabled(true);
        prev=a.pad(a.text("正在读取…",13,ui.muted,true),10,16);prev.setGravity(Gravity.CENTER);
        feed.addHeaderView(prev,null,true);
        prev.setOnClickListener(v->{if(more)load("prev");else if(items.isEmpty())load("latest");});
        adapter=new BaseAdapter(){
            public int getCount(){return rows.size();}
            public Object getItem(int p){return rows.get(p);}
            public long getItemId(int p){return rows.get(p).optLong("id");}
            public boolean hasStableIds(){return true;}
            public boolean isEnabled(int pos){return false;}
            public View getView(int pos,View old,ViewGroup parent){
                JSONObject item=rows.get(pos);long rid=item.optLong("id");
                String sig=(pos==rows.size()-1)+"|"+later+"|"+rid+"|"+focus+"|"+font+"|"+wrap+"|"+needle+"|"+opened.contains(rid)+"|"+item.optString("text").hashCode();
                PageCard card=old==null?new PageCard():(PageCard)old;card.index=pos;
                if(old!=null&&sig.equals(old.getTag()))return old;
                card.removeAllViews();card.setTag(sig);
                message(card,item);
                if(pos==rows.size()-1&&needle.isEmpty()){
                    if(later){
                        TextView more=ui.link("继续往下读  ↓",accent,()->load("next"));
                        card.addView(more,W,H);
                    }else if(!focus&&!local)ui.footer(card);
                }
                return card;
            }
        };
        feed.setAdapter(adapter);a.root.addView(feed,new LinearLayout.LayoutParams(W,0,1));
        toolRail=a.pad(a.row(),13,3);a.root.addView(toolRail,W,H);
        status=a.pad(a.text("",13,SUB,false),19,7);status.setMaxLines(2);status.setEllipsize(TextUtils.TruncateAt.END);
        a.root.addView(status,W,H);

        composer=a.input("");composer.setSingleLine(false);composer.setMaxLines(4);composer.setMinLines(1);
        composer.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        composer.setText(a.pocket.draft(id));composer.setSelection(composer.length());
        composer.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable s){if(alive()){a.pocket.rememberDraft(id,s.toString());a.pocket.schedule();if(commands!=null)commands.changed();}}
        });
        feed.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView v,int state){if(state==SCROLL_STATE_IDLE)snapshot();}
            public void onScroll(AbsListView v,int first,int count,int total){}
        });
        composer.setTextSize(15);composer.setMinHeight(a.dp(46));
        send=a.text("",14,ui.bg,true);
        if(local){
            dock=a.pad(a.col(),12,9);composer.setHint("本机草稿 · 返回原会话后再发送");
            composer.setTextColor(ui.ink);composer.setHintTextColor(ui.muted);composer.setBackground(ui.outline(ui.panel,14));
            dock.addView(composer,W,H);a.root.addView(dock,W,H);ui.shelf=true;
            JSONObject saved=a.shelf.book;JSONArray list=saved.optJSONArray("rows");
            for(int i=0;i<list.length();i++)items.add(list.optJSONObject(i));
            if(saved.optBoolean("expanded"))opened.add(saved.optLong("offset"));
            rebind();syncControls();
            JSONObject history=a.pocket.get(id);
            int pos=1,y=saved.optInt("font")==font?saved.optInt("y"):0;
            for(int i=0;i<rows.size();i++){
                JSONObject row=rows.get(i);
                if(row.optLong("id")==saved.optLong("offset"))pos=i+1;
                if(history.has("localOffset")&&row.optLong("id")==history.optLong("localOffset")&&row.optString("mark").equals(history.optString("localMark"))){
                    pos=i+1;y=history.optInt("localFont")==font?history.optInt("localY"):0;break;
                }
            }
            ((Timeline)feed).place(pos,y);return;
        }
        ui.compose();commands=new Commands(this);rail();syncControls();if(composer.length()>0)commands.changed();
        if(cd&&!history())((Studio.Codex)ui).load(false);
        Cache s=a.recent.remove(id);Position p=a.saved.get(id);
        JSONObject handoff=a.relay.desktop;a.relay.desktop=null;
        if(handoff!=null&&id.equals(handoff.optString("identity"))){requestedAnchor=handoff;load("restore");return;}
        if(s!=null&&p!=null&&topic.optString("rev").equals(s.rev)){
            items=s.items;before=s.before;more=s.more;pageRev=s.rev;later=s.later;opened.addAll(s.expanded);
            unseen=s.unseen||!topic.optString("rev").equals(pageRev);
            rebind();feed.setSelectionFromTop(p.at,p.y);return;
        }
        JSONObject anchor=a.pocket.get(id);
        if(canResume()&&anchor.has("mark")){
            requestedAnchor=anchor;load("restore");
        }else load("latest");
    }
    TextView nav(String title,Runnable task){
        TextView b=a.pad(a.text(title,13,ui.muted,true),5,10);b.setGravity(Gravity.CENTER);b.setMinHeight(a.dp(39));
        a.action(b,task,ui.bg,11);a.stretch(toolRail,b);return b;
    }
    void rail(){
        toolRail.removeAllViews();
        toolRail.setVisibility(!focus&&(ui.shelf||unseen||later||!needle.isEmpty())?View.VISIBLE:View.GONE);
        if(needle.isEmpty()){
            nav("上一问",this::earlier);nav("目录",this::outline);
            nav("查找",this::find);
            nav("Aa",this::format);
            latest=nav(local?"页末 ↓":unseen?"新消息 ↓":"最新 ↓",()->{if(unseen||later)load("latest");else goEnd();});
            latest.setTextColor(unseen?SALMON:accent);
        }else{
            nav("上一个",()->cycle(-1));nav(matches.size()==0?"未找到":(match+1)+" / "+matches.size(),this::find).setTextColor(accent);
            nav("下一个",()->cycle(1));nav("退出",()->search(""));
        }
    }
    void cycle(int step){
        if(matches.isEmpty()){a.toast("当前加载范围内无结果，可先上翻载入更早的内容");return;}
        match=(match+step+matches.size())%matches.size();rail();reveal=matches.get(match)+1;feed.setSelectionFromTop(reveal,0);
    }
    void search(String q){
        needle=q.trim();reveal=-1;rebind();if(!needle.isEmpty())cycle(0);
    }
    void find(){
        EditText field=a.input("输入关键词");field.setText(needle);
        new AlertDialog.Builder(a).setTitle("搜索已载入的消息").setView(field).setNegativeButton("取消",null)
            .setPositiveButton("搜索",(d,i)->search(field.getText().toString())).show();
    }
    void earlier(){
        int at=feed.getFirstVisiblePosition()-1;
        for(int j=Math.min(at-1,rows.size()-1);j>=0;j--)if("me".equals(rows.get(j).optString("role"))){feed.setSelectionFromTop(j+1,0);return;}
        if(more)load("earlier");else feed.setSelection(0);
    }
    void format(){
        String[] opts={"精简  ·  15","标准  ·  17","舒展  ·  19","大字  ·  22",wrap?"代码改为横向滚动":"代码自动换行"};
        new AlertDialog.Builder(a).setTitle("阅读设置").setItems(opts,(d,i)->{
            int index=feed.getFirstVisiblePosition();int top=top();
            if(i==4)wrap=!wrap;else font=new int[]{15,17,19,22}[i];
            prefs.edit().putBoolean("wrap",wrap).putInt("size",font).apply();
            heights.clear();adapter.notifyDataSetChanged();feed.setSelectionFromTop(index,top);
        }).show();
    }
    void rebind(){
        prev.setText(local?"离线节选起点":more?"↑    读取更早的消息":items.isEmpty()?"暂无可显示的正文，点此刷新":"已到会话开头");
        rebuildRows();matches.clear();match=0;
        if(!needle.isEmpty())for(int i=0;i<rows.size();i++){
            if(rows.get(i).optString("text").toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT)))matches.add(i);
        }
        adapter.notifyDataSetChanged();rail();
    }
    boolean atEnd(){
        int n=feed.getChildCount();
        return n==0||feed.getLastVisiblePosition()>=rows.size()&&feed.getChildAt(n-1).getBottom()<=feed.getHeight()+a.dp(48);
    }
    void incoming(){
        if(focus||later||!needle.isEmpty()||!atEnd()||unseen){unseen=true;rail();return;}
        if(waiting){busy=true;return;}load("update");
    }
    void load(String how){
        if(local||waiting)return;waiting=true;
        boolean up=how.equals("prev")||how.equals("earlier");
        boolean update=how.equals("update"),restore=how.equals("restore"),next=how.equals("next");
        JSONObject point=restore?requestedAnchor:next?items.get(items.size()-1):null;
        if(up)prev.setText("正在加载…");
        long cursor=up?before:-1;
        String after="";
        if(update&&!items.isEmpty()){
            JSONObject end=items.get(items.size()-1);
            after="&after="+end.optLong("id")+"&mark="+Uri.encode(end.optString("mark"));
        }
        if(point!=null)after="&at="+point.optLong(restore?"offset":"id")+"&mark="+Uri.encode(point.optString("mark"));
        Main.Answer cb=(obj,err)->{
            waiting=false;if(!alive())return;
            if(err!=null){
                prev.setText("未能读取，点此重试");
                if(!up&&!next){
                    retryBody=true;retryAt=System.currentTimeMillis()+Math.min(30000,1000L<<Math.min(tries++,5));unseen=true;
                }
                rail();if(tries<=1)a.toast(err);return;
            }
            retryBody=false;tries=0;
            if(obj.optBoolean("miss")){
                requestedAnchor=null;unseen=true;rail();
                a.toast("原位置内容已经变化，正在重读最新记录");load("latest");return;
            }
            if(update&&(focus||!atEnd()||!needle.isEmpty())){unseen=true;rail();return;}
            if(update)unseen=false;
            if(!up)pageRev=obj.optString("rev");
            JSONArray arr=obj.optJSONArray("list");
            int current=feed.getFirstVisiblePosition(),top=top();
            long anchor=current>0&&current<=rows.size()?rows.get(current-1).optLong("id"):-1;
            int oldRows=rows.size();
            boolean delta=update&&obj.optBoolean("delta");
            ArrayList<JSONObject> add=new ArrayList<>();for(int j=0;j<arr.length();j++)add.add(arr.optJSONObject(j));
            if(next){
                if(!add.isEmpty()&&add.get(0).optLong("id")==point.optLong("id"))add.remove(0);
                if(add.isEmpty()&&obj.optBoolean("later")){a.toast("此处记录间隔过长，可跳至最新");return;}
                items.addAll(add);later=obj.optBoolean("later");unseen=false;
                if(items.size()>320){items.subList(0,items.size()-320).clear();more=true;before=items.get(0).optLong("id");}
                rebind();
                int ix=-1;for(int j=0;j<rows.size();j++)if(rows.get(j).optLong("id")<=point.optLong("id"))ix=j;
                ((Timeline)feed).place(Math.min(rows.size(),ix+2),0);
            }else if(delta){
                if(!add.isEmpty()){
                    items.addAll(add);
                    if(items.size()>320){items.subList(0,items.size()-320).clear();more=true;before=items.get(0).optLong("id");}
                    rebind();goEnd();
                }else rail();
            }else{
                if(!up){items.clear();unseen=false;needle="";later=obj.optBoolean("later");}
                items.addAll(0,add);more=obj.optBoolean("more");before=obj.optLong("before");
                if(items.size()>320){items.subList(320,items.size()).clear();later=true;}
                if(restore&&point.optBoolean("expanded"))opened.add(point.optLong("offset"));
                rebind();
                if(restore){
                    if(point.has("created")){a.pocket.seenHandoff=point.optString("created");a.pocket.schedule();}
                    int y=point.optInt("font")==font?point.optInt("y"):0;
                    if(feed.getWidth()>0&&point.optInt("width")!=feed.getWidth())y=0;
                    ((Timeline)feed).place(1,y);requestedAnchor=null;
                    if(point.has("query")){
                        String q=point.optString("query");
                        if(point.optBoolean("deep")){
                            TextView exact=a.pad(a.text("",16,INK,false),22,18);
                            SpannableStringBuilder text=new SpannableStringBuilder(point.optString("excerpt"));
                            new Rich(a,16,accent,true,q).mark(text);exact.setText(text);exact.setTextIsSelectable(true);
                            new AlertDialog.Builder(a).setTitle("长消息中的匹配段落").setView(exact).setPositiveButton("回到原文",null).show();
                        }else search(q);
                    }
                }else if(how.equals("earlier")){
                    int i=rows.size()-1;
                    while(i>=0&&(rows.get(i).optLong("id")>=cursor||!"me".equals(rows.get(i).optString("role"))))i--;
                    ((Timeline)feed).place(Math.max(0,i+1),0);
                }else if(up){
                    int target=Math.max(0,current+rows.size()-oldRows);
                    if(anchor>=0)for(int k=0;k<rows.size();k++)if(rows.get(k).optLong("id")==anchor){target=k+1;break;}
                    ((Timeline)feed).place(target,top);
                }else if(items.isEmpty())feed.setSelection(0);
                else if(update)goEnd();
                else ((Timeline)feed).place(Math.max(0,turnStart+1),0);
            }
            if(busy){busy=false;incoming();}
        };
        if(a.demo())cb.done(point!=null?Sample.forward(key,point.optLong(restore?"offset":"id"),point.optString("mark")):Sample.page(key,cursor),null);
        else a.request(path("page")+"&before="+cursor+after,null,cb);
    }
    String clock(JSONObject item){
        String s=item.optString("time","");
        try{if(s.length()>12)return java.time.Instant.parse(s).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"));}
        catch(Exception ignored){}
        return s.length()==5?s:"";
    }
    void message(LinearLayout card,JSONObject item){
        String role=item.optString("role"),body=item.optString("text"),time=clock(item);
        long rid=item.optLong("id");Rich r=rich();
        if("activity".equals(role)){
            card.setPadding(a.dp(19),a.dp(3),a.dp(19),a.dp(3));
            ui.activity(card,item,opened.contains(rid)||!needle.isEmpty(),()->{
                if(!opened.add(rid))opened.remove(rid);adapter.notifyDataSetChanged();
            });return;
        }
        if("me".equals(role)){
            card.setPadding(a.dp(18),a.dp(20),a.dp(18),a.dp(12));
            TextView t=a.pad(r.label(body,Math.max(15,font-1),ui.ink,false),15,13);t.setBackground(a.shape(ui.bubble,19));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(H,H);lp.gravity=Gravity.END;lp.leftMargin=a.dp(31);
            card.addView(t,lp);if(item.optBoolean("long"))fullButton(card,item);return;
        }
        card.setPadding(a.dp(20),a.dp(14),a.dp(20),a.dp(10));
        ui.beforeResponse(card,item);
        boolean fold=body.length()>4800&&needle.isEmpty()&&!focus&&!item.optBoolean("long");
        if((!local&&item.optBoolean("long")&&needle.isEmpty())||(fold&&!opened.contains(rid)))r.build(card,body.substring(0,Math.min(body.length(),1500))+"…");else r.build(card,body);
        if(item.optBoolean("long"))fullButton(card,item);
        if(fold){
            TextView b=a.pad(a.text(opened.contains(rid)?"收起长回复":"展开完整回复  ↓",14,accent,true),0,11);
            b.setOnClickListener(v->{if(!opened.add(rid))opened.remove(rid);adapter.notifyDataSetChanged();});card.addView(b);
        }
        if(!focus)ui.actions(card,item,time);
    }

    String artifactName(String file){return file.equals("task.md")?"任务清单":file.equals("implementation_plan.md")?"实施计划":"验收记录";}
    void artifact(String name){
        Main.Answer callback=(obj,err)->{
            if(!alive())return;
            if(err!=null){a.toast(err);return;}
            String text=obj.optString("text");
            Dialog page=new Dialog(a,android.R.style.Theme_Material_NoActionBar);
            LinearLayout doc=a.col();doc.setBackgroundColor(ui.bg);LinearLayout top=a.pad(a.row(),7,8);
            top.addView(ui.icon("back","返回会话",ui.ink,page::dismiss));a.stretch(top,a.text(artifactName(name),18,ui.ink,true));
            top.addView(ui.icon("copy","复制全文",ui.muted,()->rich().copy(text)));doc.addView(top,W,H);ui.rule(doc);
            LinearLayout body=a.pad(a.col(),20,16);rich().build(body,text);
            ScrollView scroll=new ScrollView(a);scroll.addView(body,W,H);doc.addView(scroll,new LinearLayout.LayoutParams(W,0,1));
            annotate(body,page,name);
            TextView note=ui.link("对这份成果补充要求",ui.accent,()->{
                page.dismiss();if(focus)focus(false);
                composer.append((composer.length()>0?"\n":"")+"针对《"+artifactName(name)+"》：");
                composer.requestFocus();composer.setSelection(composer.length());
            });doc.addView(note,W,H);page.setContentView(doc);doc.setFitsSystemWindows(true);page.show();
        };
        if(a.demo())callback.done(json("text",Sample.artifact(name)),null);
        else a.request(path("artifact")+"&name="+name,null,callback);
    }
    void annotate(View node,Dialog page,String name){
        if(node instanceof TextView&&((TextView)node).isTextSelectable()){
            TextView t=(TextView)node;
            t.setCustomSelectionActionModeCallback(new ActionMode.Callback(){
                public boolean onCreateActionMode(ActionMode m,Menu menu){menu.add(0,981,0,"评注");return true;}
                public boolean onPrepareActionMode(ActionMode m,Menu menu){return false;}
                public void onDestroyActionMode(ActionMode m){}
                public boolean onActionItemClicked(ActionMode m,MenuItem item){
                    if(item.getItemId()!=981)return false;
                    int x=t.getSelectionStart(),y=t.getSelectionEnd();if(x<0||y<0||x==y)return false;
                    String quote=t.getText().subSequence(Math.min(x,y),Math.max(x,y)).toString();
                    m.finish();page.dismiss();if(focus)focus(false);
                    composer.append((composer.length()==0?"":"\n")+"《"+artifactName(name)+"》\n> "+quote.replace("\n","\n> ")+"\n");
                    composer.requestFocus();composer.setSelection(composer.length());return true;
                }
            });
        }else if(node instanceof ViewGroup){
            ViewGroup g=(ViewGroup)node;for(int i=0;i<g.getChildCount();i++)annotate(g.getChildAt(i),page,name);
        }
    }
    void focus(boolean on){
        focus=on;int pos=feed.getFirstVisiblePosition(),y=top();
        focusButton.setText(on?"退出":"专注");int show=on?View.GONE:View.VISIBLE;
        dock.setVisibility(show);rail();

        if(on){
            composer.clearFocus();
            ((android.view.inputmethod.InputMethodManager)a.getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(composer.getWindowToken(),0);
        }
        heights.clear();adapter.notifyDataSetChanged();feed.setSelectionFromTop(pos,y);syncControls();
    }
    void fullButton(LinearLayout card,JSONObject item){
        if(local){card.addView(a.pad(a.text("长消息仅保存节选",13,ui.muted,false),0,9));return;}
        TextView b=a.pad(a.text("读取长消息  ↓",14,accent,true),3,13);
        b.setOnClickListener(v->{
            b.setEnabled(false);b.setText("读取中…");
            a.request(path("message")+"&id="+item.optLong("id")+"&mark="+Uri.encode(item.optString("mark")),null,(obj,err)->{
                if(!alive())return;
                b.setEnabled(true);b.setText("读取长消息  ↓");
                if(err!=null){a.toast(err);return;}
                String body=obj.optString("text");
                if(obj.optLong("id")!=item.optLong("id")||!obj.optString("role").equals(item.optString("role"))||
                    !body.startsWith(item.optString("text"))){a.toast("记录内容有变化，请刷新");return;}
                LinearLayout view=a.pad(a.col(),20,12);rich().build(view,body);
                ScrollView sc=new ScrollView(a);sc.addView(view,W,H);
                new AlertDialog.Builder(a).setTitle("长消息").setView(sc).setPositiveButton("返回",null)
                    .setNeutralButton("复制正文",(d,i)->rich().copy(body)).show();
            });
        });card.addView(b);
    }
    void outline(){
        ArrayList<Integer> anchors=new ArrayList<>();ArrayList<String> names=new ArrayList<>();
        for(int j=rows.size()-1;j>=0;j--){
            JSONObject r=rows.get(j);if(!"me".equals(r.optString("role")))continue;
            String q=r.optString("text").replaceAll("\\s+"," ");
            names.add(clock(r)+"  "+q.substring(0,Math.min(q.length(),52))+(q.length()>52?"…":""));anchors.add(j+1);
        }
        if(more)names.add("↑  载入更早的提问");
        if(names.isEmpty()){a.toast("已加载范围内暂无提问");return;}
        new AlertDialog.Builder(a).setTitle("提问目录  ·  最近在前")
        .setItems(names.toArray(new String[0]),(d,i)->{
            if(i>=anchors.size())load("earlier");else feed.setSelectionFromTop(anchors.get(i),0);
        }).show();
    }
    void switcher(){switcher(null);}
    void switcher(String excerpt){
        ArrayList<String> names=new ArrayList<>();ArrayList<JSONObject> choices=new ArrayList<>();
        for(JSONObject[] z:a.topics()){
            JSONObject t=z[1];
            if(t.optBoolean("invalid")||!z[0].optString("key").equals(a.project)||t.optString("key").equals(key))continue;
            names.add(t.optString("agent")+(t.has("ref")?"  ·  "+t.optString("ref"):"")+"  ·  "+a.actionLabel(t)+"\n"+t.optString("title"));choices.add(t);
        }
        if(choices.isEmpty()){a.toast("此项目只添加了一条会话");return;}
        new AlertDialog.Builder(a).setTitle(excerpt==null?"切换会话 · "+a.proj().optString("name"):"将此回复引用到草稿")
            .setItems(names.toArray(new String[0]),(d,i)->{
                if(excerpt==null)switchTo(choices.get(i),null);
                else new AlertDialog.Builder(a).setTitle("追加到 "+choices.get(i).optString("agent")+" 草稿？")
                    .setMessage("仅带入选中的回复，不带其他历史。切换后可编辑，不会自动发送。")
                    .setNegativeButton("取消",null).setPositiveButton("带入草稿",(v,index)->switchTo(choices.get(i),excerpt)).show();
            }).show();
    }
    void switchTo(JSONObject target,String excerpt){
        if(!alive())return;
        String other=Relay.id(target);
        boolean matches=false;
        for(JSONObject[] row:a.topics()){
            if(a.project.equals(row[0].optString("key"))&&target.optString("key").equals(row[1].optString("key"))
                &&!row[1].optBoolean("invalid")&&other.equals(Relay.id(row[1])))matches=true;
        }
        if(!matches){a.toast("这条会话的来源已变化，请重新选择");return;}
        if(excerpt!=null){
            String draft=a.pocket.draft(other);
            a.pocket.rememberDraft(other,(draft==null||draft.isEmpty()?"":draft+"\n\n")+"引用 "+agent+" 的回复：\n"+excerpt+"\n\n");
        }
        save(true);a.selected=target.optString("key");a.nav(4);
    }
    void plan(){
        new AlertDialog.Builder(a).setTitle("本轮计划 · Codex").setMessage(work().optString("plan"))
            .setPositiveButton("返回",null).show();
    }
    void original(){
        String link=a.topic().optString("sessionLink");
        if(ui instanceof Studio.Harness)((Studio.Harness)ui).handoff();else if(link.isEmpty())a.original(cd);else a.goApp(null,link);
    }
    void tools(){
        boolean preview=a.proj().optString("preview").startsWith("https://");
        ArrayList<String> ops=new ArrayList<>(Arrays.asList("文件与 Git 差异",ui instanceof Studio.Harness?"DSH Web 与第三方入口":a.topic().has("sessionLink")?"打开绑定的 "+agent+" 会话":cd?"打开 ChatGPT · 查看 Codex 远程入口":"打开 Antigravity · 选择原会话","RustDesk · 回到电脑","当前会话的能力","复制会话标题"));
        ops.add("阅读设置");ops.add("查找会话正文");ops.add("提问目录");
        if(preview)ops.add("浏览器预览项目");
        String unsent=a.pocket.get(id).optString("unsent");
        int offlineIndex=ops.size();ops.add("保存本页供离线阅读");
        int saved=ops.size();
        if(!unsent.isEmpty())ops.add("取回上次未确认的原文");
        boolean readOnly=history();
        if(readOnly)ops.remove(0);
        new AlertDialog.Builder(a).setTitle(a.proj().optString("name")+"  /  "+agent).setItems(ops.toArray(new String[0]),(d,index)->{
            int i=index+(readOnly?1:0);
            if(i==0){save(true);a.fromThread=true;a.query="";a.changedOnly=false;a.nav(5);}
            if(i==1)original();
            if(i==2)a.goApp("com.carriez.flutter_hbb",null);
            if(i==3)capabilities();
            if(i==4)rich().copy(a.topic().optString("title"));
            if(i==5)format();if(i==6){if(focus)focus(false);find();}if(i==7)outline();
            if(i==8&&preview)a.goApp(null,a.proj().optString("preview"));
            if(i==offlineIndex)a.shelf.offer(this);
            if(i==saved&&!unsent.isEmpty())new AlertDialog.Builder(a).setTitle("上次未确认的原文").setMessage(unsent)
                .setNeutralButton("复制",(d1,k)->rich().copy(unsent)).setNegativeButton("返回",null)
                .setPositiveButton("追加到草稿",(d1,k)->{if(alive()){
                    composer.append((composer.length()>0?"\n\n":"")+unsent);
                    a.pocket.put(id,"unsent",null);a.pocket.schedule();
                }}).show();
        }).show();
    }
    String mode(){return a.topic().optString("mode","open");}
    void capabilities(){
        JSONObject t=a.topic();
        String info=mode().equals("resume")?"发送会写入选中的 Codex 持久化线程，不会创建独立提问。请确保电脑没有同时运行这一线程。审批只涉及手机发起的这一轮。"
            :mode().equals("queue")?"文本等待本项目 PreInvocation 扩展领取，仅限本会话。不会唤醒空闲会话；10 分钟内可撤回。"
            :"本记录未开通直接交互。可复制草稿，进入原应用手动选择对应会话。";
        if(a.demo())info="当前为本地样例，不会发送消息或调用模型。";
        if(t.has("model"))info+="\n\n历史模型："+t.optString("model")+"  "+t.optString("effort")+"。历史记录与下一轮选择分开显示。";
        new AlertDialog.Builder(a).setTitle(t.optString("source",agent)+"  ·  "+t.optString("ref","本地"))
            .setMessage(info+"\n\n审批和工具由各自的运行环境决定。电脑桌面正在等待的操作，请进入原应用处理。").setPositiveButton("知道了",null).show();
    }
    JSONObject work(){JSONObject w=a.topic().optJSONObject("work");return w==null?new JSONObject():w;}
    void syncControls(){
        if(local){send.setEnabled(false);status.setVisibility(View.VISIBLE);status.setTextColor(ui.muted);
            status.setText("离线节选  ·  "+items.size()+" 条  ·  仅可编辑本机草稿");return;}

        JSONObject w=work();String st=w.optString("state"),note=w.optString("note");
        boolean stop=st.equals("running")&&w.optBoolean("stoppable");
        if(Relay.approval(a.topic())&&focus){focus(false);return;}
        planButton.setVisibility(!focus&&cd&&!w.optString("plan").isEmpty()?View.VISIBLE:View.GONE);
        planButton.setText("查看本轮计划  ›");
        String label=mode().equals("resume")?"发送":mode().equals("queue")?"排队":"转交";
        String help="只读记录 · 复制草稿后到原应用继续";
        if(mode().equals("resume"))help="原线程  ·  "+(a.topic().optString("scope").equals("workspace-write")?"可改项目文件":"只读分析")+"  ·  电脑空闲时发送";
        else if(mode().equals("queue"))help=a.topic().has("hookAt")?"已见 Hook  ·  下一次调用时投递":"未见 Hook 接入  ·  仅等下次调用";
        if(!note.isEmpty())help=note;
        if(st.equals("pending")||st.equals("approval"))help=(st.equals("pending")?"等待 Hook 领取":"等待本人审批")+"  ·  "+Relay.left(w);
        if(st.equals("handed"))help="已交给 Hook，尚未确认模型接收";
        if(st.equals("done"))help="手机上一轮已完成";
        if(st.isEmpty()&&mode().equals("queue")){
            long at=a.topic().optLong("hookAt");
            String recent=at==0?"未见 Hook 接入":"上次接入 "+android.text.format.DateUtils.getRelativeTimeSpanString(at,System.currentTimeMillis(),60000);
            help=recent+" · 不唤醒空闲会话";
        }
        boolean desktop=Relay.desktopOpen(a.topic())||Relay.uncertain(a.topic());
        if(desktop)help=Relay.uncertain(a.topic())?"近期未找到轮次结束记录，请在电脑继续":"电脑最近一轮没有结束记录，先在原应用确认";
        if(a.demo()&&!st.isEmpty())help="演示  ·  "+help;
        if(st.equals("pending"))label="撤回";if(st.equals("approval"))label="审批";if(st.equals("running"))label=stop?"中断":"处理中";if(st.equals("delivering"))label="交接中";
        if((st.equals("error")||st.equals("expired"))&&!w.optString("text").isEmpty())help+="  ·  点此取回原文";
        status.setText(a.offline?"离线  ·  暂停提交，保留草稿":help);
        status.setTextColor(st.equals("error")||st.equals("approval")||a.offline?SALMON:SUB);
        status.setOnClickListener(v->{
            if((st.equals("error")||st.equals("expired"))&&!w.optString("text").isEmpty()){
                if(composer.length()==0)composer.setText(w.optString("text"));else rich().copy(w.optString("text"));
            }else if(st.equals("pending"))new AlertDialog.Builder(a).setTitle("等待投递").setMessage(w.optString("text")).setPositiveButton("返回",null).show();
            else capabilities();
        });

        send.setEnabled(!sending&&(!st.equals("running")||stop)&&!st.equals("delivering")&&!a.offline);send.setAlpha(send.isEnabled()?1f:.55f);
        boolean unchecked=a.pocket.outstanding(id)&&!a.pocket.posting.contains(id);
        boolean inFlight=sending||a.pocket.posting.contains(id);
        boolean stale=Relay.overdue(w)&&(st.equals("approval")||st.equals("pending"));
        if(stale||inFlight||desktop&&mode().equals("resume")&&!unchecked)send.setEnabled(false);
        if(mode().equals("open")&&!inFlight)send.setEnabled(true);
        ui.update(st,inFlight?"提交中":unchecked?"核对":stale?"已到期":desktop&&mode().equals("resume")?"待确认":label,help);
        if(!focus&&(mode().equals("queue")||desktop||unchecked||!a.pocket.healthy||inFlight)){
            status.setVisibility(View.VISIBLE);
            if(!a.offline){
                if(unchecked){status.setText("接收结果待核对 · 不自动重发");send.setEnabled(true);}
                else if(inFlight)status.setText("正在核对电脑接收结果…");
                else if(!a.pocket.healthy)status.setText("本机加密存储暂不可用，草稿只留在内存中");
            }
        }
        if(!inFlight&&a.pocket.verifying(a.topic())){
            send.setEnabled(!a.offline);send.setText("核对");send.setContentDescription("核对操作");
            status.setVisibility(focus?View.GONE:View.VISIBLE);
            status.setText(a.offline?"操作结果未知，重连后核对":"正在等待电脑确认 · 不会重复提交");
            status.setOnClickListener(v->sendPressed());
        }
        send.setAlpha(send.isEnabled()?1f:.55f);
    }
    void sendPressed(){
        if(local)return;
        if(sending||a.pocket.posting.contains(id)||a.offline&&!mode().equals("open"))return;
        if(a.pocket.verifying(a.topic())){a.checkAction(this);return;}
        if(a.pocket.outstanding(id)){a.reconcile(a.topic(),true);return;}
        JSONObject w=work();String state=w.optString("state");
        if(Relay.overdue(w)&&(state.equals("pending")||state.equals("approval"))){a.toast("已到期，正在更新");a.refresh();return;}
        if(state.equals("pending")){post("cancel","",w.optString("nonce"));return;}
        if(state.equals("running")&&w.optBoolean("stoppable")){
            new AlertDialog.Builder(a).setTitle("中断本次 Codex 任务？").setMessage("只针对从爱丽丝在看着你发起的这一轮，已完成的改动会保留。")
                .setNegativeButton("返回",null).setPositiveButton("中断",(d,i)->post("stop","",w.optString("nonce"))).show();return;
        }
        if(state.equals("approval")){
            final String req=w.optString("request");
            TextView command=a.pad(a.text(w.optString("review"),15,INK,false),20,18);command.setTypeface(Typeface.MONOSPACE);command.setTextIsSelectable(true);
            ScrollView sc=new ScrollView(a);sc.addView(command,W,H);
            new AlertDialog.Builder(a).setTitle(a.demo()?"演示 · 不会执行命令":"允许命令在沙箱外执行一次？").setView(sc)
            .setNeutralButton("返回",null).setNegativeButton("拒绝",(d,i)->post("decline","",req))
            .setPositiveButton("允许一次",(d,i)->post("accept","",req)).show();return;
        }
        if(mode().equals("resume")&&(Relay.desktopOpen(a.topic())||Relay.uncertain(a.topic()))){a.toast("请在电脑确认这一轮已结束");return;}
        if(commands!=null&&commands.consume())return;
        String txt=composer.getText().toString().trim();
        if(txt.startsWith("//"))txt=txt.substring(1);
        final String message=txt;
        if(!mode().equals("open")&&txt.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>12000){a.toast("消息超过 12000 字节，请缩短后再发送");return;}
        if(txt.isEmpty()){a.toast("请先输入要发给 "+agent+" 的内容");composer.requestFocus();return;}
        CodexPicker picker=cd?((Studio.Codex)ui).picker:null;
        if(cd&&mode().equals("resume")&&!picker.ready()){a.toast("电脑端可用权限已变，请重新选择");return;}
        if(a.demo()){
            new AlertDialog.Builder(a).setTitle("离线演示 · 发送预览").setMessage((cd?picker.summary():mode().equals("queue")?"等待下一次调用":"转交原应用")+"\n\n"+message+"\n\n不会联网或执行任务。").setPositiveButton("返回",null).show();return;
        }
        if(mode().equals("open")){
            new AlertDialog.Builder(a).setTitle("复制并打开 "+agent).setMessage("在原应用选择「"+a.topic().optString("title")+"」并手动粘贴。不会自动发送。")
            .setNegativeButton("取消",null).setPositiveButton("复制并打开",(d,i)->{rich().copy(message);original();}).show();return;
        }
        if(unseen||later||waiting||pageRev.isEmpty()){a.toast("请先查看最新一轮");return;}
        boolean write=cd&&picker.writable()&&!"read".equals(picker.approval);
        String detail=cd?picker.summary()+"\n"+(write?"本轮允许修改项目文件。":"本轮只读分析。")+("auto".equals(picker.approval)?"自动审查可能允许沙箱外操作。":"")+
            (!picker.model.isEmpty()?"模型与推理覆盖可能影响后续轮次，速度仅本轮。":"")+"请确保电脑同一线程已空闲。"
        :"由指定会话的本机扩展在下一次调用时领取，不会唤醒空闲会话。";
        String expectedRev=pageRev;
        String expectedChoice=cd?picker.confirmation():mode();
        new AlertDialog.Builder(a).setTitle(cd?"继续这个 Codex 线程？":"加入此会话的待发队列？")
          .setMessage(a.proj().optString("name")+"  /  "+a.topic().optString("title")+"\n"+a.topic().optString("source",agent)+"  ·  "+a.topic().optString("ref")+"\n\n"+txt+"\n\n"+detail)
          .setNegativeButton("取消",null).setPositiveButton(cd?"发送":"排队",(d,i)->{
              if(!alive()||!expectedChoice.equals(cd?picker.confirmation():mode())||cd&&!picker.ready()){a.toast("权限或选择已变化，请重新确认");return;}
              if(unseen||later||!expectedRev.equals(pageRev)){a.toast("会话有更新，请先查看");return;}
              post("send",message,UUID.randomUUID().toString());
          }).show();
    }
    void post(String op,String text,String nonce){
        if(local||!alive()||sending||a.offline||a.pocket.posting.contains(id))return;
        if(a.demo()){
            if(op.equals("accept")||op.equals("decline")){
                try{a.topic().put("work",json("state","done","note","本地审批演示结束"));}catch(JSONException ignored){}
                syncControls();a.toast("仅为本地演示，未执行命令");
            }
            return;
        }
        boolean fresh=op.equals("send");
        if(!fresh){
            boolean approve=op.equals("accept")||op.equals("decline");
            String expected=approve?"approval":op.equals("stop")?"running":"pending";
            if(a.pocket.verifying(a.topic())||!expected.equals(Relay.state(a.topic()))||
                !nonce.equals(work().optString(approve?"request":"nonce"))||Relay.overdue(work())){
                a.toast("该操作已变化，请重新核对");return;
            }
        }
        if(fresh&&(a.pocket.outstanding(id)||!a.home.optBoolean("continuity"))){a.toast("请先核对回执并更新电脑网关");return;}
        final Pocket pocket=a.pocket;
        final int epoch=a.epoch;
        final JSONObject b=json("action",op,"text",text,"request",nonce,"nonce",nonce,"rev",pageRev,"identity",id);
        if(fresh&&cd){
            CodexPicker picker=((Studio.Codex)ui).picker;
            if(!picker.ready()){a.toast("请核对电脑权限");return;}
            if(picker.enabled())try{b.put("codex",picker.request());}catch(JSONException ex){throw new IllegalStateException(ex);}
        }
        sending=true;pocket.posting.add(id);
        if(fresh){
            pocket.rememberDraft(id,composer.getText().toString());
            pocket.begin(id,text,nonce);
            if(cd)((Studio.Codex)ui).picker.consumeSpeed();
            if(composer.getText().toString().trim().equals("/"+text)&&text.startsWith("/"))
                pocket.put(id,"digest",Pocket.hash("/"+text));
        }else pocket.put(id,"control",Pocket.operation(a.topic()));
        syncControls();
        Pocket.Saved dispatch=ok->{
            if(a.epoch!=epoch||a.isDestroyed())return;
            if(!ok){
                sending=false;pocket.posting.remove(id);if(fresh)pocket.unconfirmed(id);else pocket.get(id).remove("control");
                if(alive())syncControls();a.toast("发送记录保存失败，本次未提交");return;
            }
            a.request(path("follow"),b,(o,err)->{
                sending=false;pocket.posting.remove(id);
                if(fresh){
                    if(err==null&&o.optBoolean("accepted")&&nonce.equals(o.optString("nonce"))&&id.equals(o.optString("identity")))a.accepted(id,nonce);
                    else if(err!=null&&o!=null&&o.optBoolean("declined")){
                        pocket.unconfirmed(id);pocket.flush(null);
                        if(a.reader!=null&&a.reader.id.equals(id)&&a.reader.composer.length()==0)a.reader.composer.setText(pocket.draft(id));
                    }
                }
                if(!fresh&&err!=null&&o!=null&&o.optBoolean("declined")){
                    pocket.get(id).remove("control");pocket.flush(null);
                }
                if(err!=null)a.toast(err);
                a.api.etag="";
                if(a.reader!=null&&a.reader.id.equals(id))a.reader.syncControls();
                if(a.inbox!=null)a.updateInbox();a.refresh();
            });
        };
        pocket.flush(dispatch);
    }
}
