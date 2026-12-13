package studio.prism.deck;

import java.util.*;
import org.json.*;

final class Sample{
    static JSONObject json(Object... kv){
        JSONObject a=new JSONObject();
        try{for(int i=0;i<kv.length;i+=2)a.put((String)kv[i],kv[i+1]);}catch(Exception e){throw new IllegalArgumentException(e);}
        return a;
    }
    static final String[] names={"潮汐阅读器","Orbit 设计系统","北斗同步服务"};
    static final String[] titles={"优化长文阅读时的滚动体验","梳理离线书架的同步逻辑","统一暗色模式的字体和图标","整理组件库的发布清单","断网重试与队列恢复","汇总阅读器性能检查"};
    static final String[] outputs={"滚动位置已经保留。插图加载完成后，当前段落不会再跳到屏幕外。","离线时先写本地队列，网络恢复后按条目补齐更新。","正文对比度已调整，图标保持原有笔画粗细。","已核对主题变量和基础组件，剩下两项需要真机确认。","请求间隔已增加随机抖动，避免重连时集中重试。","检查完成，已整理两项需要在真机确认的结果。"};
    static final String[] files={"app/Reader.java","app/Theme.java","docs/notes.md","README.md"};
    static JSONObject home(){
        JSONArray a=new JSONArray();
        for(int i=0;i<3;i++){
            JSONArray b=new JSONArray();
            for(int j=i*2;j<Math.min(5,i*2+2);j++)
                b.put(json("key","d"+j,"title",titles[j],"hint",outputs[j],"agent",j==1||j==2?"Antigravity":"Codex","stamp",System.currentTimeMillis()-new long[]{120000,1260000,3600000,7600000,14200000}[j],"rev","s","turn","closed","source",j==1||j==2?"Antigravity App":"Codex","mode",j==1||j==2?"queue":"resume","identity","demo"+j,"ref",new String[]{"01a26e90…be31","e9124e7b…f542","75ab3e25…1e46","01a204cb…2901","01a23d56…c812"}[j],"artifacts",j==1||j==2?new JSONArray(Arrays.asList("task.md","implementation_plan.md","walkthrough.md")):new JSONArray()));
            if(i==0){
                try{
                    b.getJSONObject(0).put("model","gpt-6.3-astra").put("effort","high").put("controls",true).put("autoReview",true).put("scope","workspace-write");
                    b.getJSONObject(1).put("model","Gemini").put("hookAt",System.currentTimeMillis()-120000);
                }catch(JSONException e){throw new AssertionError(e);}
                b.put(json("key","d5","title",titles[5],"hint",outputs[5],"agent","DSH","stamp",System.currentTimeMillis()-1650000,"rev","s","source","DeepSeek Harness","mode","open","identity","demo5","ref","本地 37b4c9","model","DeepSeek"));
            }
            if(i==1)try{
                b.getJSONObject(1).put("work",json("state","approval","request","demo","deadline",System.currentTimeMillis()+120000,"note","示例审批","review","工作目录：Orbit 设计系统\n申请原因：核对组件测试\n\ngo test ./..."));
            }catch(JSONException e){throw new AssertionError(e);}
            a.put(json("key",""+i,"name",names[i],"threads",b,"review",false));
        }
        return json("projects",a,"continuity",true,"handoff",json("key","d0","identity","demo0","offset",46L,
            "mark","d0-46","created",1L,"summary","潮汐阅读器 · 第 24 轮边界检查"));
    }
    static JSONObject page(String key,long before){
        int n=Integer.parseInt(key.substring(1));JSONArray a=new JSONArray();
        long stop=before<0?96:before,start=Math.max(0,stop-32);
        String[] content={titles[n],"我会先检查现有路径，保留原来的交互。","优先照顾小屏，切到后台再回来也要能继续。","已把界面状态和数据更新分开。数据变化时只刷新有改动的部分。","最后再确认弱网和恢复场景。",outputs[n]};
        for(long i=start;i<stop;i++){
            String txt=i>=90?content[(int)(i-90)]:"第 "+(i/2+1)+" 轮  ·  "+(i%2==0?"检查这一轮的边界。":"已检查输入和状态变更，保留已有结果。");
            String role=i%2==0?"me":"agent";
            if(i==92){
                txt=n==1?"离线阅读时如何保证进度不丢失？":n==5?"帮我汇总阅读器的性能检查结果。":"修复插图加载后阅读位置跳动的问题。";
            }else if(i==93||i==94){
                role="activity";txt=n==5?(i==93?"read_file":"run_tests"):n==1?(i==93?"分析同步队列":"更新实施计划"):(i==93?"检查 Reader.java 和 Theme.java":"执行滚动恢复测试  ·  退出码 0");
            }else if(i==95)txt=n==1?
            "我把离线同步拆成了两步。先在本地保存阅读位置，网络恢复后，再按书籍和章节合并。\n\n### 冲突处理\n| 场景 | 保留的位置 |\n| --- | --- |\n| 同一章节 | 最近一次手动定位 |\n| 跨章节 | 当前设备的选择 |":
            n==5?"## 阅读器性能检查\n已核对滚动位置和历史记录的加载逻辑。还有两项需要在安卓真机上确认。\n\n### 待验证\n- [ ] 长图加载时的滚动帧率\n- [ ] 弱网恢复后的首屏耗时\n\n> 优先测试包含长图和代码块的章节。":
            "已修复。现在用**首个可见段落**做锚点，不再按页面总高度计算阅读位置。\n\n```java\nint top = anchor.getTop();\nlist.setSelectionFromTop(index, top);\n```\n插图加载和章节切换的恢复测试都已通过。";
            a.put(json("id",i,"mark",key+"-"+i,"text",txt,"role",role,"time","16:42"));
        }
        return json("list",a,"before",start,"more",start>0,"rev","s");
    }
    static JSONObject forward(String key,long at,String mark){
        if(!mark.equals(key+"-"+at)||at<0||at>=96)return json("miss",true);
        long end=Math.min(96,at+32);
        JSONArray slice=page(key,end).optJSONArray("list"),out=new JSONArray();
        for(int i=0;i<slice.length();i++)if(slice.optJSONObject(i).optLong("id")>=at)out.put(slice.optJSONObject(i));
        return json("list",out,"before",at,"more",at>0,"later",end<96,"rev","s");
    }
    static JSONObject catalog(){
        JSONArray models=new JSONArray();
        for(String id:new String[]{"gpt-6.3-astra","gpt-6.2-sol","gpt-6-luna"}){
            JSONArray levels=new JSONArray(Arrays.asList("low","medium","high","xhigh","max"));
            if(!id.endsWith("luna"))levels.put("ultra");
            if(id.equals("gpt-6.3-astra"))levels.put("persistent");
            JSONArray tiers=new JSONArray().put(json("id","priority","name","Fast"));
            if(id.endsWith("sol"))tiers.put(json("id","ultrafast","name","Ultrafast"));
            models.put(json("name",CodexPicker.shortModel(id),"model",id,"efforts",levels,"default",id.endsWith("sol")?"low":"medium","speeds",tiers));
        }
        return json("models",models);
    }
    static JSONObject board(){
        return json("rev","s","title",titles[5],"hasTodos",true,
            "todos",new JSONArray().put(json("content","核对滚动位置与加载逻辑","status","completed"))
                .put(json("content","长图加载时的滚动帧率","status","in_progress"))
                .put(json("content","弱网恢复后的首屏耗时","status","pending")),
            "files",new JSONArray().put(json("name","performance.md","turn",46,"description","长文与弱网性能检查记录")),
            "turns",new JSONArray().put(json("turn",46,"offset",92,"mark","d5-92","title","汇总阅读器性能检查结果","steps",3,"calls",2,"errors",0,"metered",true,"input",1540,"output",385,"status","completed")));
    }
    static JSONObject changes(){
        JSONArray files=new JSONArray().put(json("name","app/Reader.java","plus",1,"minus",1)).put(json("name","app/Theme.java","plus",1,"minus",1));
        return json("branch","main","unstaged",json("files",files,"plus",2,"minus",2,"count",2),
            "staged",json("files",new JSONArray(),"plus",0,"minus",0,"count",0));
    }
    static String artifact(String file){
        if("task.md".equals(file))return "## 同步任务\n- [x] 落盘阅读位置\n- [x] 离线重试\n- [/] 双设备冲突时提示选择\n- [ ] 断网重试与回放";
        if("implementation_plan.md".equals(file))return "## 实施计划\n1. 先把章节编号、锚点和偏移量写入本地数据库。\n2. 排队发送进度，成功后才标记为已同步。\n3. 保留在其他设备上的上一次阅读快照。";
        return "## 验收记录\n**已完成**：离线阅读和重新打开。\n\n**待验证**：两台设备同时上线。";
    }
    static JSONObject files(String q){
        JSONArray list=new JSONArray();int k=0;
        for(String f:files){if(f.toLowerCase(Locale.ROOT).contains(q.toLowerCase(Locale.ROOT)))list.put(json("name",f,"code",k<2?"M":""));k++;}
        return json("list",list,"count",list.length(),"total",files.length);
    }
    static String file(String f,boolean diff){
        if(f.endsWith(".md"))return "# "+f+"\n\n这是爱丽丝在看着你的本地示例，不会访问电脑或模型服务。";
        String cl=f.contains("Reader")?"Reader":"Theme";
        if(diff)return "工作区\ndiff --git a/"+f+" b/"+f+"\n@@ -1,3 +1,3 @@\n class "+cl+" {\n-   int lineHeight = 22;\n+   int lineHeight = 26;\n }";
        return "class "+cl+" {\n    int lineHeight = 26;\n}";
    }
}
