package studio.prism.deck;

import static org.junit.Assert.*;
import org.junit.Test;
import org.robolectric.shadows.ShadowDialog;
import android.app.Dialog;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.android.controller.ActivityController;
import android.content.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import android.os.Looper;
import java.io.*;
import java.util.*;
import org.json.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest=Config.NONE,sdk=35,qualifiers="zh-rCN-w412dp-h892dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MobileTest {
  @org.junit.Before public void loadApkImages()throws IOException{
    // Config.NONE has no packaged AssetManager. Use the very same PNGs aapt2 links.
    String base="AliceIsWatching/android/";
    String[] files={"res/drawable-nodpi/alice.png","assets/codex.png","assets/anti.png","assets/dsh.png"};
    String[] names={"logo","cd","ag","whale"};
    for(int i=0;i<files.length;i++){
      byte[] raw=java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(base+files[i]));Bitmap b=BitmapFactory.decodeByteArray(raw,0,raw.length);assertNotNull(files[i],b);assertTrue(b.getWidth()>=192);
      Marks.images.put(names[i],b);
    }
  }
  Bitmap board;
  Main a;
  View find(View v,String q){
    if(v instanceof TextView && ((TextView)v).getText().toString().contains(q))return v;
    if(v instanceof ViewGroup) {
      ViewGroup g=(ViewGroup)v;
      for(int i=0;i<g.getChildCount();i++){View ret=find(g.getChildAt(i),q);if(ret!=null)return ret;}
    }
    return null;
  }
  void click(String x){
    View v=find(a.root,x);assertNotNull(x,v);
    while(v!=null&&!v.isClickable()){ViewParent p=v.getParent();v=p instanceof View?(View)p:null;}
    assertNotNull(x,v);v.performClick();
  }
  void tapDialog(String s){
    Dialog d=ShadowDialog.getLatestDialog();assertTrue(d.isShowing());
    View v=find(d.getWindow().getDecorView(),s);assertNotNull(s,v);
    while(v!=null&&!v.isClickable()){ViewParent p=v.getParent();v=p instanceof View?(View)p:null;}
    assertNotNull(s,v);v.performClick();
  }
  void overlay(int column){
    Dialog d=ShadowDialog.getLatestDialog();assertTrue(d.isShowing());
    View content=d.findViewById(android.R.id.content);
    int w=a.dp(412),h=a.dp(844);
    content.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.AT_MOST));
    content.layout(0,0,w,content.getMeasuredHeight());
    Canvas shot=new Canvas(board);shot.save();shot.translate(16+column*428,16);shot.scale(412f/w,844f/h);
    a.root.draw(shot);shot.clipRect(0,0,w,h);shot.drawColor(0x80000000);
    shot.translate(0,h-content.getMeasuredHeight());content.draw(shot);shot.restore();
  }
  void draw(String name)throws Exception{
    draw(name,412,844);
  }
  void draw(String name,int width,int height)throws Exception{
    int w=a.dp(width),h=a.dp(height);
    a.root.setPadding(0,0,0,0);
    a.root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
    a.root.layout(0,0,w,h);
    Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
    a.root.draw(new Canvas(b));
    assertEquals(a.reader==null?Main.BG:a.reader.ui.bg,b.getPixel(3,3));
    try(FileOutputStream out=new FileOutputStream(name+".png")){b.compress(Bitmap.CompressFormat.PNG,100,out);}
    Bitmap mini=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
    Canvas canvas=new Canvas(mini);canvas.scale((float)width/w,(float)height/h);a.root.draw(canvas);
    try(FileOutputStream out=new FileOutputStream(name+"-mini.png")){mini.compress(Bitmap.CompressFormat.PNG,100,out);}
    int ix=Arrays.asList("chat","gravity","harness").indexOf(name);
    if(ix<0)ix=Arrays.asList("attention","resume-window","restored-window").indexOf(name);
    if(ix<0)ix=Arrays.asList("commands","ag-tasks","harness-turns").indexOf(name);
    if(ix>=0) {
       Canvas shot=new Canvas(board);shot.save();shot.translate(16+ix*428,16);shot.scale(412f/w,844f/h);a.root.draw(shot);shot.restore();
    }
    mini.recycle();b.recycle();
  }
  static JSONObject autoRow(int i){
    String agent=new String[]{"Codex","Antigravity","DSH"}[i%3];
    JSONObject thread=Sample.json("key","a-"+i,"identity","session-"+i,"history",true,"title",Sample.titles[i%6],
        "agent",agent,"hint",Sample.outputs[i%6],"rev","s","mode","open","stamp",System.currentTimeMillis()-i*60000L);
    return Sample.json("group","g-"+(i%127),"name",Sample.names[i%3],"thread",thread);
  }
  static JSONObject batch(String epoch,int cursor,boolean more,JSONArray changes){
    return Sample.json("projects",new JSONArray(),"search",true,"continuity",true,"library",
        Sample.json("epoch",epoch,"cursor",cursor,"more",more,"total",2025,"rows",changes));
  }
  public static class AutoHost extends Main {
    int polls,pages;
    @Override void request(String path,JSONObject body,Answer reply){
      if(path.equals("home")){
        if(++polls==1){
          assertEquals("home?library=desk&cursor=1",library.path());
          reply.done(batch("desk",3,false,new JSONArray().put(autoRow(1)).put(autoRow(2))),null);
        }else reply.done(null,null);
      }else if(path.startsWith("page?")){
        assertTrue(path.contains("identity=session-0"));
        if(++pages==1)reply.done(Sample.json("rev","s","list",new JSONArray(),"before",178,"more",true),null);
        else{
          assertTrue(path.contains("&before=178"));reply.done(Sample.page("d0",-1),null);
        }
      }else fail(path);
    }
  }
  @Test public void autoLibrary() throws Exception{
    try(ActivityController<AutoHost> ctrl=Robolectric.buildActivity(AutoHost.class)){
      AutoHost host=ctrl.create().start().resume().get();a=host;
      a.api.base="https://fixture.invalid";
      a.pocket=new Pocket(a.getSharedPreferences("library-"+UUID.randomUUID(),0),new javax.crypto.spec.SecretKeySpec(new byte[32],"AES"),"test");
      a.received(batch("desk",1,true,new JSONArray().put(autoRow(0))));
      assertEquals(1,a.filtered.size());assertNotNull(find(a.root,"正在同步"));
      Shadows.shadowOf(Looper.getMainLooper()).idleFor(80,java.util.concurrent.TimeUnit.MILLISECONDS);
      assertEquals(1,host.polls);assertEquals(3,a.filtered.size());
      for(int i=3;i<2025;i+=192){
        JSONArray rows=new JSONArray();
        for(int n=i;n<Math.min(2025,i+192);n++)rows.put(autoRow(n));
        a.received(batch("desk",Math.min(2025,i+192),i+192<2025,rows));
      }
      assertEquals(2025,a.filtered.size());assertEquals(127,a.projects().length());
      assertEquals("home?library=desk&cursor=2025",a.library.path());
      assertEquals("session-0",Relay.id(a.filtered.get(0)[1]));
      draw("library");draw("library-small",340,688);
      click("DSH");assertEquals(675,a.filtered.size());
      a.sessionSearch=Sample.titles[2];a.updateInbox();assertEquals(338,a.filtered.size());
      a.sessionSearch="";a.filter=0;a.nav(0);draw("library-projects");
      assertNotNull(find(a.root,"更多项目"));a.project="g-0";a.nav(3);
      assertNull(find(a.root,"文件与改动"));assertNull(find(a.root,"询问 Codex"));
      JSONObject[] target=a.discover.resolve("session-0");assertNotNull(target);a.openChat(target[0],target[1]);
      Reader r=a.reader;assertTrue(r.history());assertTrue(r.more);r.prev.performClick();assertFalse(r.items.isEmpty());
      r.composer.setText("/");r.commands.changed();
      for(Commands.Entry item:r.commands.all)assertFalse(Arrays.asList("/files","/diff","/mention").contains(item.key));
      r.commands.close();r.composer.setText("手机草稿");draw("library-codex",340,688);
      a.received(null);assertSame(r,a.reader);
      a.received(batch("desk",2026,false,new JSONArray().put(autoRow(1))));
      assertSame(r,a.reader);assertEquals(2025,a.topics().size());assertEquals(2,host.pages);
      a.received(batch("desk",2027,false,new JSONArray().put(Sample.json("gone","a-0"))));
      assertNull(a.reader);assertNull(a.discover.resolve("session-0"));assertEquals(2024,a.filtered.size());
      assertEquals("手机草稿",a.pocket.draft("session-0"));
      a.received(batch("other",1,false,new JSONArray().put(autoRow(5))));
      assertEquals(1,a.filtered.size());assertNull(a.discover.resolve("session-1"));
      a.received(batch("other",0,false,new JSONArray()).put("library",Sample.json("epoch","other","rows",new JSONArray(),"reset",true)));
      assertEquals(0,a.filtered.size());assertNotNull(find(a.root,"等待本机"));
      a.library.clear();assertEquals("home",a.library.path());
    }
  }
  @Test public void commandDispatch()throws Exception{
    try(ActivityController<Main> ctrl=Robolectric.buildActivity(Main.class)){
      board=Bitmap.createBitmap(1300,876,Bitmap.Config.ARGB_8888);board.eraseColor(0xff292a34);
      a=ctrl.create().start().resume().get();
      a.openChat(a.filtered.get(0)[0],a.filtered.get(0)[1]);
      Reader r=a.reader;CodexPicker picker=((Studio.Codex)r.ui).picker;
      r.composer.setText("/mo");assertTrue(r.commands.visible());assertEquals(1,r.commands.hits.size());
      click("/model");assertEquals("",r.composer.getText().toString());
      draw("codex-model");tapDialog("GPT-6.3 Astra");overlay(0);tapDialog("Ultra");assertEquals("ultra",picker.effort);
      picker.permissions();overlay(1);tapDialog("完成");
      picker.open("speed");overlay(2);tapDialog("完成");
      try(FileOutputStream out=new FileOutputStream("Controls.png")){board.compress(Bitmap.CompressFormat.PNG,100,out);}
      board.eraseColor(0xff292a34);
      r.composer.setText("/");draw("commands");assertNotNull(find(a.root,"/permissions"));
      click("/permissions");tapDialog("严格审批");assertEquals("strict",picker.approval);
      r.composer.setText("/speed");r.sendPressed();
      assertNull(find(ShadowDialog.getLatestDialog().getWindow().getDecorView(),"Ultrafast"));tapDialog("Fast");
      assertEquals("priority",picker.speed);assertEquals("ultra",picker.effort);
      r.composer.setText("/model");click("/model");tapDialog("GPT-6.2 Sol");tapDialog("Ultra");
      assertEquals("",picker.speed);
      r.composer.setText("/speed");click("/speed");tapDialog("Ultrafast");
      JSONObject request=picker.request();
      assertEquals("ultrafast",request.getString("speed"));assertEquals("ultra",request.getString("effort"));
      assertEquals("gpt-6.2-sol",request.getString("model"));assertEquals("strict",request.getString("approval"));
      r.composer.setText("保留草稿 @Rea");assertNotNull(find(r.commands.menu,"app/Reader.java"));r.commands.rows.getChildAt(0).performClick();
      assertEquals("保留草稿 @app/Reader.java ",r.composer.getText().toString());
      r.composer.setText("/per");draw("commands-small",340,605);a.onBackPressed();
      assertEquals(4,a.screen);assertFalse(r.commands.visible());
      r.composer.setText("/status");r.sendPressed();tapDialog("完成");
      r.composer.setText("保留草稿");r.commands.toggle();click("/model");tapDialog("完成");
      assertEquals("保留草稿",r.composer.getText().toString());
      r.switchTo(a.filtered.get(1)[1],null);r=a.reader;
      assertEquals("",r.composer.getText().toString());r.composer.setText("/");assertNull(find(a.root,"/permissions"));
      click("/tasks");draw("ag-tasks");overlay(1);tapDialog("双设备冲突时提示选择");
      assertTrue(r.composer.getText().toString().contains("进行中"));
      r.composer.setText("参考 @impl");click("@implementation_plan.md");assertTrue(r.composer.getText().toString().contains("实施计划"));
      r.switchTo(a.filtered.get(2)[1],null);r=a.reader;
      draw("harness-ready");assertNotNull(find(a.root,"任务 1/3"));
      click("任务 1/3");tapDialog("长图加载时");assertTrue(r.composer.getText().toString().contains("长图加载"));
      click("交付 1");tapDialog("performance.md");assertTrue(r.composer.getText().toString().contains("performance.md"));
      r.composer.setText("/tu");click("/turns");draw("harness-turns");overlay(2);
      assertNotNull(find(ShadowDialog.getLatestDialog().getWindow().getDecorView(),"1540 / 385"));
      tapDialog("第 46 轮");assertEquals(92,r.items.get(0).getLong("id"));
      r.switchTo(a.filtered.get(0)[1],null);
      assertEquals("ultrafast",((Studio.Codex)a.reader.ui).picker.speed);
      try(FileOutputStream out=new FileOutputStream("Commands.png")){board.compress(Bitmap.CompressFormat.PNG,100,out);}
    }
  }
  @Test public void phone()throws Exception{
    try(ActivityController<Main> ctrl=Robolectric.buildActivity(Main.class)){
      board=Bitmap.createBitmap(1300,876,Bitmap.Config.ARGB_8888);board.eraseColor(0xff292a34);
      a=ctrl.create().start().resume().get();
      assertTrue(a.demo());assertEquals(3,a.projects().length());
      draw("sessions");assertEquals(6,a.filtered.size());assertNotNull(find(a.root,"01a26e90…be31"));
      a.openChat(a.filtered.get(0)[0],a.filtered.get(0)[1]);assertEquals(4,a.screen);
      assertEquals(32,a.reader.items.size());
      ((Studio.Codex)a.reader.ui).picker.open("model");tapDialog("GPT-6.3 Astra");tapDialog("Ultra");draw("chat");
      assertEquals(a.reader.turnStart+1,a.reader.feed.getFirstVisiblePosition());
      assertEquals(0,a.reader.top());assertNotNull(find(a.root,"审查"));assertEquals("resume",a.reader.mode());
      assertEquals("让文字留在原来的位置",a.reader.rich().inline("**让文字留在原来的位置**").toString());
      assertTrue(a.reader.ui instanceof Studio.Codex);
      click("审查");
      Dialog changes=ShadowDialog.getLatestDialog();
      assertNotNull(find(changes.getWindow().getDecorView(),"未暂存"));changes.dismiss();
      click("app/Reader.java");
      Dialog diff=ShadowDialog.getLatestDialog();
      assertNotNull(find(diff.getWindow().getDecorView(),"+   int lineHeight"));diff.dismiss();
      assertTrue(Studio.Codex.numbered("@@ -4 +6 @@\n-one\n+two").toString().contains("  6  +two"));
      a.reader.composer.setText("我的草稿");
      a.reader.prev.performClick();assertEquals(64,a.reader.items.size());
      a.reader.prev.performClick();assertEquals(96,a.reader.items.size());assertFalse(a.reader.more);
      for(int i=0;i<96;i++)assertEquals(i,a.reader.items.get(i).getInt("id"));
      a.reader.search("锚点");assertTrue(a.reader.matches.size()>0);a.reader.search("");
      a.onBackPressed();assertEquals(1,a.screen);a.openChat(a.filtered.get(1)[0],a.filtered.get(1)[1]);
      assertEquals("queue",a.reader.mode());assertEquals("",a.reader.composer.getText().toString());
      draw("gravity");assertNotNull(find(a.root,"实施计划"));
      click("实施计划");Dialog plan=ShadowDialog.getLatestDialog();
      View note=find(plan.getWindow().getDecorView(),"对这份成果补充要求");assertNotNull(note);note.performClick();
      assertTrue(a.reader.composer.getText().toString().contains("实施计划"));
      assertFalse(plan.isShowing());
      a.onBackPressed();a.openChat(a.filtered.get(0)[0],a.filtered.get(0)[1]);
      assertEquals(96,a.reader.items.size());assertEquals("我的草稿",a.reader.composer.getText().toString());
      a.reader.switchTo(a.filtered.get(2)[1],null);draw("harness");
      assertTrue(a.reader.ui instanceof Studio.Harness);assertEquals("open",a.reader.mode());assertNotNull(find(a.root,"轨迹"));
      assertEquals("",a.reader.composer.getText().toString());assertNotNull(find(a.root,"性能检查"));
      click("轨迹");Dialog tr=ShadowDialog.getLatestDialog();
      assertNotNull(find(tr.getWindow().getDecorView(),"已载入的执行轨迹"));tr.dismiss();
      a.onBackPressed();a.nav(0);draw("home");click("Orbit");assertEquals(3,a.screen);draw("project");
      click("文件与改动");assertEquals(5,a.screen);draw("files");
      click("Reader.java");assertEquals(6,a.screen);assertTrue(a.diff);
      draw("diff");click("查看原文");assertFalse(a.diff);
      a.onBackPressed();a.onBackPressed();a.onBackPressed();
      a.nav(1);click("Antigravity");assertEquals(2,a.filter);assertEquals(2,a.filtered.size());
      click("DSH");assertEquals(3,a.filter);assertEquals(1,a.filtered.size());a.nav(2);draw("connect");assertNotNull(find(a.root,"安全配对"));
      assertEquals("https://my-pc.example.ts.net:8443",Link.origin("my-pc.example.ts.net:8443/"));
      try{Link.origin("http://localhost:47821");fail("cleartext");}catch(IOException ok){}
      try(FileOutputStream out=new FileOutputStream("AliceIsWatching.png")){board.compress(Bitmap.CompressFormat.PNG,100,out);}
    }
  }

  @Test public void compactReadingAndHandoff() throws Exception {
    try(ActivityController<Main> ctrl=Robolectric.buildActivity(Main.class)){
      a=ctrl.create().start().resume().get();
      JSONObject cd=a.filtered.get(0)[1],ag=a.filtered.get(1)[1];
      a.openChat(a.filtered.get(0)[0],cd);
      draw("compact",340,688);
      Reader r=a.reader;
      r.composer.setText("Codex 草稿");
      assertTrue(r.wrap);
      assertEquals("行内代码",r.rich().inline("`行内代码`").toString());
      int before=r.feed.getHeight();
      click("专注");draw("focus",340,688);
      assertTrue(r.focus);assertEquals(View.GONE,r.dock.getVisibility());assertTrue(r.feed.getHeight()>before);
      r.incoming();assertTrue(r.unseen);a.onBackPressed();assertFalse(r.focus);
      r.unseen=false;r.rail();draw("compact-return",340,688);r.earlier();draw("history",340,688);
      int pos=r.feed.getFirstVisiblePosition(),offset=r.top();assertTrue(pos<=r.turnStart-1);
      r.switchTo(ag,"只引用这一句");draw("compact-gravity",340,688);
      assertEquals("queue",a.reader.mode());assertTrue(a.reader.composer.getText().toString().contains("只引用这一句"));
      assertFalse(a.reader.composer.getText().toString().contains("Codex 草稿"));
      assertTrue(a.reader.ui instanceof Studio.GravityApp);
      a.reader.switchTo(cd,null);draw("returned",340,688);
      assertEquals(pos,a.reader.feed.getFirstVisiblePosition());assertEquals(offset,a.reader.top());
      assertEquals("Codex 草稿",a.reader.composer.getText().toString());
      r=a.reader;
      r.items.clear();r.needle="";r.font=22;
      r.items.add(Sample.json("role","me","text","核对所有变化","id",1));
      for(int i=0;i<64;i++) r.items.add(Sample.json("role","activity","id",i+2,"text","查看文件"));
      StringBuilder code=new StringBuilder("```java\n");
      for(int i=0;i<160;i++)code.append("final int x").append(i).append(" = ").append(i).append(";\n");
      code.append("```\n| 问题 | 结果 |\n|---|---|\n| 中文 | 正常 |");
      r.items.add(Sample.json("role","agent","id",70,"text",code.toString()));
      r.rebind();r.feed.setSelection(1);draw("folded",340,688);
      assertEquals(3,r.rows.size());assertEquals(64,r.rows.get(1).optInt("count"));
      click("64 项操作");assertTrue(r.opened.contains(2L));
      r.search("x158");assertEquals(1,r.matches.size());draw("longcode",340,688);
      assertTrue("find scrolls to highlighted code line",r.top() < -a.dp(2000));
      cd.put("work",Sample.json("state","running","stoppable",true,"plan","检查字号"));
      r.syncControls();assertEquals("中断",r.send.getText().toString());assertEquals(View.VISIBLE,r.planButton.getVisibility());
      r.focus(true);cd.put("work",Sample.json("state","approval","request","1","review","go test ."));
      r.syncControls();assertFalse(r.focus);assertEquals("审批",r.send.getText().toString());
      cd.getJSONObject("work").put("deadline",System.currentTimeMillis()-1000);
      r.syncControls();assertFalse(r.send.isEnabled());assertEquals(9,a.relay.rank(cd));
    }
  }

  @Test public void resumeAfterRestartAndReceipt()throws Exception{
    javax.crypto.SecretKey key=new javax.crypto.spec.SecretKeySpec(new byte[32],"AES");
    board=Bitmap.createBitmap(1300,876,Bitmap.Config.ARGB_8888);board.eraseColor(0xff292a34);
    SharedPreferences prefs;String file="test-"+UUID.randomUUID();
    try(ActivityController<Main> ctrl=Robolectric.buildActivity(Main.class)){
      a=ctrl.create().start().resume().get();prefs=a.getSharedPreferences(file,0);
      a.pocket=new Pocket(prefs,key,"device-A");
      draw("attention");assertNotNull(find(a.root,"等你审批"));assertNotNull(find(a.root,"电脑交接"));
      click("电脑交接");draw("resume-window");
      assertEquals(46L,a.reader.items.get(0).getLong("id"));assertTrue(a.reader.later);
      a.reader.load("next");draw("next-window");
      assertFalse(a.reader.later);assertEquals(50,a.reader.items.size());
      assertEquals("page must visibly advance",78L,a.reader.rows.get(a.reader.feed.getFirstVisiblePosition()-1).getLong("id"));
      assertNotNull(find(a.root,"第 40 轮"));
      a.reader.feed.setSelectionFromTop(5,-a.dp(6));draw("before-restart");
      a.reader.composer.setText("仅保留本条草稿");
      a.reader.save(false);assertEquals(50L,a.pocket.get("demo0").getLong("offset"));
      a.pocket.flush(null);
      Pocket.disk.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
      assertFalse(prefs.getAll().toString().contains("仅保留本条草稿"));
      assertEquals("",new Pocket(prefs,key,"device-B").draft("demo0"));
      try{Pocket.unseal(key,"different",prefs.getString(a.pocket.tag,""));fail("wrong binding");}catch(java.security.GeneralSecurityException expected){}
    }
    Pocket.disk.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
    try(ActivityController<Main> ctrl=Robolectric.buildActivity(Main.class)){
      a=ctrl.create().start().resume().get();a.pocket=new Pocket(prefs,key,"device-A");a.render();draw("restored-inbox");
      click("继续阅读");draw("restored-window");
      try(FileOutputStream out=new FileOutputStream("Continuity.png")){board.compress(Bitmap.CompressFormat.PNG,100,out);}
      assertEquals(50L,a.reader.items.get(0).getLong("id"));assertEquals(-a.dp(6),a.reader.top());
      assertEquals("仅保留本条草稿",a.reader.composer.getText().toString());
      a.pocket.begin("demo0","仅保留本条草稿","one");a.reader.syncControls();
      assertEquals("核对",a.reader.send.getText().toString());
      a.reader.composer.setText("发送后新写的内容");a.accepted("demo0","other");assertTrue(a.pocket.outstanding("demo0"));
      a.accepted("demo0","one");assertFalse(a.pocket.outstanding("demo0"));assertEquals("发送后新写的内容",a.reader.composer.getText().toString());
      a.pocket.begin("demo0","发送后新写的内容","two");a.accepted("demo0","two");assertEquals("",a.reader.composer.getText().toString());
      a.onBackPressed();a.openChat(a.filtered.get(1)[0],a.filtered.get(1)[1]);draw("independent");
      assertEquals("",a.reader.composer.getText().toString());assertEquals("排队",a.reader.send.getText().toString());
    }
  }
  @Test public void reconnectAndPriorities()throws Exception{
    try(ActivityController<Main> ctrl=Robolectric.buildActivity(Main.class)){
      a=ctrl.create().start().resume().get();draw("priority");
      click("待处理");assertTrue(a.relay.only);assertEquals(1,a.filtered.size());assertEquals("demo3",Relay.id(a.filtered.get(0)[1]));
      draw("priority-filter");click("显示全部");assertEquals(6,a.filtered.size());
      JSONObject cd=a.filtered.get(0)[1];a.openChat(a.filtered.get(0)[0],cd);draw("pc-active");
      Reader r=a.reader;cd.put("work",Sample.json("state","done"));cd.put("turn","open");
      a.received(null);assertFalse(r.send.isEnabled());assertEquals("电脑轮次未结束",a.actionLabel(cd));draw("desktop-busy",340,688);
      cd.put("turn","unknown");a.received(null);assertFalse(r.send.isEnabled());assertEquals("电脑状态待确认",a.actionLabel(cd));
      cd.put("turn","closed");a.received(null);assertTrue(r.send.isEnabled());
      r.retryBody=true;r.unseen=true;a.offline=true;r.pageRev="old";r.goEnd();draw("before-reconnect");
      assertTrue(r.atEnd());a.received(null);assertFalse(r.retryBody);assertEquals("s",r.pageRev);
      r.focus(true);r.retryBody=true;r.pageRev="old";a.received(null);assertTrue(r.retryBody);assertEquals("old",r.pageRev);
      r.focus(false);JSONObject replacement=Sample.home();
      replacement.getJSONArray("projects").getJSONObject(0).getJSONArray("threads").getJSONObject(0).put("identity","another");
      a.received(replacement);assertNull(a.reader);assertEquals(1,a.screen);
    }
  }

  @Test public void rapidRestartAndRenewal()throws Exception{
    try(ActivityController<Main> ctrl=Robolectric.buildActivity(Main.class)){
      a=ctrl.create().start().resume().get();
      SharedPreferences prefs=a.getSharedPreferences("immediate-"+UUID.randomUUID(),0);
      javax.crypto.SecretKey key=new javax.crypto.spec.SecretKeySpec(new byte[32],"AES");
      Link link=new Link(a);link.base="https://fixture.invalid";link.localId="local-binding";
      Pocket old=new Pocket(prefs,key,link.binding());
      old.begin("A","第一条待发","nonce");old.rememberDraft("A","第二条草稿");old.put("A","offset",93);
      java.util.concurrent.CountDownLatch blocker=new java.util.concurrent.CountDownLatch(1);
      Pocket.disk.submit(()->{blocker.await(10,java.util.concurrent.TimeUnit.SECONDS);return null;});
      try{
        old.flush(null);assertTrue(prefs.getAll().isEmpty());
        Pocket current=new Pocket(prefs,key,link.binding());
        assertTrue(current.outstanding("A"));assertEquals("第二条草稿",current.draft("A"));assertEquals(93,current.get("A").optInt("offset"));
        assertEquals("",current.draft("B"));assertEquals("",new Pocket(prefs,key,"another").draft("A"));
        assertEquals(link.localId,link.nextId(link.base,"fresh",true));
        assertNotEquals(link.localId,link.nextId(link.base,"fresh",false));
        try{link.nextId("https://different.invalid","fresh",true);fail("cross-host renewal");}catch(IOException expected){}
        current.unconfirmed("A");current.flush(null);
      }finally{blocker.countDown();}
      Pocket.disk.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
      Pocket saved=new Pocket(prefs,key,link.binding());
      assertFalse(saved.outstanding("A"));assertEquals("第一条待发",saved.get("A").optString("unsent"));
      assertEquals("第二条草稿",saved.draft("A"));assertFalse(prefs.getAll().toString().contains("第一条待发"));
      assertFalse(prefs.getAll().toString().contains("第二条草稿"));
    }
  }

  // Exercise the production callbacks and persisted nonce, without a network or a model.
  public static class FlakyHost extends Main {
    int pages,sends,lookups;
    JSONObject posted;
    boolean offlineHome,receiptReady;
    @Override void request(String path,JSONObject body,Answer reply){
      if(path.equals("home")){reply.done(null,offlineHome?"断网":null);return;}
      if(path.startsWith("page?")){
        if(pages++==0){reply.done(null,"正文超时");return;}
        reply.done(Sample.page(android.net.Uri.parse(path).getQueryParameter("key"),-1),null);return;
      }
      if(path.startsWith("follow?")){
        sends++;posted=body;assertTrue(pocket.outstanding("demo1"));offlineHome=true;
        reply.done(null,"电脑收到了请求，但响应丢失");return;
      }
      if(path.startsWith("receipt?")){
        lookups++;
        String nonce=posted.optString("nonce");
        assertTrue(path.contains("nonce="+nonce));assertTrue(path.contains("identity=demo1"));
        reply.done(Sample.json("nonce",nonce,"accepted",receiptReady,"identity","demo1"),null);return;
      }
      if(path.startsWith("changes?")){reply.done(Sample.changes(),null);return;}
      fail(path);
    }
  }
  public static class ControlHost extends Main {
    int sends,lookups;
    JSONObject posted;
    @Override void request(String path,JSONObject body,Answer reply){
      if(path.equals("home")){reply.done(null,null);return;}
      if(path.startsWith("changes?")){reply.done(Sample.changes(),null);return;}
      if(path.startsWith("page?")){reply.done(Sample.page("d0",-1),null);return;}
      if(path.startsWith("models?")){
        assertTrue(path.contains("identity=demo0"));lookups++;reply.done(Sample.catalog(),null);return;
      }
      if(path.startsWith("follow?")){
        sends++;posted=body;
        reply.done(Sample.json("accepted",true,"nonce",body.optString("nonce"),"identity","demo0"),null);return;
      }
      fail(path);
    }
  }
  @Test public void confirmExactCodexControls()throws Exception{
    try(ActivityController<ControlHost> ctrl=Robolectric.buildActivity(ControlHost.class)){
      ControlHost host=ctrl.create().start().resume().get();a=host;
      a.api.base="https://fixture.invalid";
      a.pocket=new Pocket(a.getSharedPreferences("control-"+UUID.randomUUID(),0),new javax.crypto.spec.SecretKeySpec(new byte[32],"AES"),"test");
      a.openChat(a.filtered.get(0)[0],a.filtered.get(0)[1]);Reader r=a.reader;
      CodexPicker picker=((Studio.Codex)r.ui).picker;
      r.composer.setText("/model");r.sendPressed();tapDialog("GPT-6.3 Astra");tapDialog("Ultra");
      r.composer.setText("/speed");r.sendPressed();tapDialog("Fast");
      assertEquals(1,host.lookups);
      r.composer.setText("核对设计");a.topic().put("scope","read-only");
      assertEquals("read",picker.request().optString("approval"));r.sendPressed();
      a.topic().put("scope","workspace-write");
      ((android.app.AlertDialog)ShadowDialog.getLatestDialog()).getButton(-1).performClick();drainWrites();
      assertEquals(0,host.sends);
      picker.permissions();tapDialog("严格审批");
      r.sendPressed();((android.app.AlertDialog)ShadowDialog.getLatestDialog()).getButton(-1).performClick();drainWrites();
      assertEquals(1,host.sends);assertEquals("核对设计",host.posted.getString("text"));
      JSONObject c=host.posted.getJSONObject("codex");
      assertEquals("ultra",c.getString("effort"));assertEquals("gpt-6.3-astra",c.getString("model"));
      assertEquals("priority",c.getString("speed"));assertEquals("strict",c.getString("approval"));
      assertEquals("",picker.speed);assertEquals("",a.pocket.get(r.id).getJSONObject("codex").getString("speed"));
      assertEquals("",r.composer.getText().toString());
      a.topic().put("mode","open");r.composer.setText("转交给原应用");r.sendPressed();
      assertNotNull(find(ShadowDialog.getLatestDialog().getWindow().getDecorView(),"复制并打开"));
      ShadowDialog.getLatestDialog().dismiss();
    }
  }
  @Test public void lostResponseWhileSwitching()throws Exception{
    try(ActivityController<FlakyHost> ctrl=Robolectric.buildActivity(FlakyHost.class)){
      FlakyHost host=ctrl.create().start().resume().get();a=host;
      a.api.base="https://fixture.invalid";
      SharedPreferences prefs=a.getSharedPreferences("network-"+UUID.randomUUID(),0);
      a.pocket=new Pocket(prefs,new javax.crypto.spec.SecretKeySpec(new byte[32],"AES"),"test");
      JSONObject ag=a.filtered.get(1)[1],cd=a.filtered.get(0)[1];
      a.openChat(a.filtered.get(1)[0],ag);
      assertTrue(a.reader.retryBody);assertTrue(a.reader.items.isEmpty());
      a.reader.retryAt=0;a.refresh();draw("retry-success");
      assertEquals(2,host.pages);assertEquals(32,a.reader.items.size());assertFalse(a.reader.retryBody);
      a.reader.composer.setText("交给电脑的内容");
      a.reader.post("send","交给电脑的内容",UUID.randomUUID().toString());
      a.reader.composer.setText("刚写的新段落");
      a.reader.switchTo(cd,null);a.reader.composer.setText("另一条会话");
      Pocket.disk.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      assertEquals(1,host.sends);assertTrue(a.offline);assertTrue(a.pocket.outstanding("demo1"));
      assertEquals("另一条会话",a.reader.composer.getText().toString());
      host.offlineHome=false;a.refresh();
      assertEquals(1,host.lookups);assertTrue(a.pocket.outstanding("demo1"));
      a.reader.switchTo(ag,null);draw("pending-receipt");
      assertEquals("核对",a.reader.send.getText().toString());assertEquals("刚写的新段落",a.reader.composer.getText().toString());
      host.receiptReady=true;a.reader.sendPressed();
      assertEquals(2,host.lookups);assertEquals(1,host.sends);assertFalse(a.pocket.outstanding("demo1"));
      assertEquals("刚写的新段落",a.reader.composer.getText().toString());assertEquals("另一条会话",a.pocket.draft("demo0"));
      a.onBackPressed();a.nav(2);a.refresh();draw("link-health",340,688);
      assertNotNull(find(a.root,"最近同步"));assertNotNull(find(a.root,"同一电脑重新配对"));
      host.offlineHome=true;a.refresh();assertNotNull(find(a.root,"连接中断"));
    }
  }

  void drainWrites()throws Exception{
    for(int k=0;k<3;k++){
      Pocket.disk.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
      Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
  }
  @Test public void searchAcrossAndReturn()throws Exception{
    try(ActivityController<Main> ctrl=Robolectric.buildActivity(Main.class)){
      a=ctrl.create().start().resume().get();
      a.discover.start("位置");draw("discovery");
      assertEquals(8,a.screen);
      assertTrue(a.discover.hits.size()>=3);
      JSONObject match=a.discover.hits.get(0);a.discover.jump(match);draw("found");
      assertEquals(match.optString("identity"),a.reader.id);
      assertEquals(match.optLong("offset"),a.reader.items.get(0).optLong("id"));
      assertEquals("位置",a.reader.needle);
      a.onBackPressed();assertEquals(8,a.screen);assertEquals("位置",a.discover.query);
      a.filter=2;a.discover.start("同步");draw("search-narrow",340,688);
      assertFalse(a.discover.hits.isEmpty());
      for(JSONObject hit:a.discover.hits)assertEquals("Antigravity",a.discover.resolve(hit.optString("identity"))[1].optString("agent"));
      JSONObject invalid=Sample.json("identity","unknown","offset",0,"mark","x");
      a.discover.jump(invalid);assertEquals(8,a.screen);
    }
  }
  @Test public void offlineWindowAfterRestart()throws Exception{
    javax.crypto.SecretKey key=new javax.crypto.spec.SecretKeySpec(new byte[32],"AES");
    SharedPreferences prefs;
    try(ActivityController<Main> ctrl=Robolectric.buildActivity(Main.class)){
      a=ctrl.create().start().resume().get();
      prefs=a.getSharedPreferences("shelf-"+UUID.randomUUID(),0);
      a.pocket=new Pocket(prefs,key,"account");
      a.openChat(a.filtered.get(0)[0],a.filtered.get(0)[1]);draw("prepare-offline");
      a.reader.composer.setText("存好本地草稿");a.shelf.save(a.reader);drainWrites();
      assertEquals(1,a.shelf.books().size());
      String id=a.reader.id;String store=a.shelf.tag(a.pocket,id);
      assertFalse(prefs.getAll().toString().contains("阅读位置"));
      String raw=Pocket.unseal(key,store,prefs.getString(store,""));
      assertTrue(raw.contains("阅读位置"));
      assertFalse(raw.contains("workspace-write"));assertFalse(raw.contains("review"));assertFalse(raw.contains("hookAt"));
      a.reader.save(false);a.pocket.flush(null);drainWrites();
    }
    Pocket.disk.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
    try(ActivityController<Main> ctrl=Robolectric.buildActivity(Main.class)){
      a=ctrl.create().start().resume().get();a.home=Sample.json("projects",new JSONArray());a.offline=true;
      a.pocket=new Pocket(prefs,key,"account");a.nav(9);draw("saved-list");
      assertTrue(new Pocket(prefs,key,"other").records.length()==0);
      a.shelf.read(a.shelf.books().get(0));drainWrites();draw("offline-reader");
      assertTrue(a.reader.local);assertEquals(32,a.reader.items.size());assertFalse(a.reader.send.isEnabled());
      assertEquals("存好本地草稿",a.reader.composer.getText().toString());
      assertNull(find(a.root,"审查"));assertNotNull(find(a.root,"阅读位置"));
      a.reader.search("锚点");assertEquals(1,a.reader.matches.size());
      a.received(Sample.home());assertTrue(a.reader.local);assertFalse(a.reader.send.isEnabled());
      a.reader.composer.setText("离线时继续写");a.onBackPressed();assertEquals(9,a.screen);assertNull(a.shelf.book);
      a.nav(1);a.openChat(a.filtered.get(0)[0],a.filtered.get(0)[1]);
      assertEquals("离线时继续写",a.reader.composer.getText().toString());assertFalse(a.reader.local);
    }
  }
  @Test public void controlsAreBoundToOneRequest()throws Exception{
    try(ActivityController<Main> ctrl=Robolectric.buildActivity(Main.class)){
      a=ctrl.create().start().resume().get();
      JSONObject t=a.filtered.get(0)[1];String id=Relay.id(t);
      JSONObject check=Sample.json("state","approval","request","one","review","synthetic");
      t.put("work",check);a.openChat(a.filtered.get(0)[0],t);
      a.pocket.put(id,"control",Pocket.operation(t));a.reader.syncControls();
      assertTrue(a.pocket.verifying(t));assertEquals("核对",a.reader.send.getText().toString());
      assertEquals("操作待核对",a.relay.category(t));
      check.put("request","two");a.received(a.home);assertFalse(a.pocket.verifying(t));
      assertEquals("审批",a.reader.send.getText().toString());
      for(String state:new String[]{"pending","running"}){
        t.put("work",Sample.json("state",state,"nonce","123","stoppable",true));
        a.pocket.put(id,"control",Pocket.operation(t));a.reader.syncControls();assertTrue(a.pocket.verifying(t));
        t.getJSONObject("work").put("state","done");a.received(a.home);assertFalse(a.pocket.get(id).has("control"));
      }
    }
  }
}
