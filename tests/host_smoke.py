"""Smoke test against the actual Windows console build. No access to any existing project."""
import shutil, os, uuid, json, re, subprocess, sys, time, tempfile, http.client
from pathlib import Path

def req(path, method="GET", obj=None, auth="", etag="", expected=200):
    con=http.client.HTTPConnection("127.0.0.1",47821,timeout=5)
    try:
        headers={"Content-Type":"application/json"}
        if auth:headers["Authorization"]="Bearer "+auth
        if etag:headers["If-None-Match"]=etag
        con.request(method,"/v1/"+path,None if obj is None else json.dumps(obj),headers)
        res=con.getresponse()
        assert res.status==expected,(path,res.status)
        body=res.read()
        return (json.loads(body) if body else None,res.getheader("ETag"))
    finally:con.close()

def read_code(p):
    code=None
    for _ in range(14):
        line=p.stdout.readline()
        if not line:break
        m=re.search(rb'(\d{4}) (\d{4}) (\d{4})',line)
        if m:code=b"".join(m.groups()).decode("ascii");break
    assert code,"No code from fixture process"
    return code

def run(exe):
    root=Path(tempfile.mkdtemp(prefix="prism-smoke-",dir=Path.cwd()))
    log=root/"rollout-demo.jsonl"
    gid=str(uuid.uuid4())
    folder=root/gid
    ag=folder/".system_generated"/"logs"/"transcript.jsonl"
    ag.parent.mkdir(parents=True)
    (folder/"task.md").write_text("## Checklist",encoding="utf8")
    env=os.environ.copy()
    env["LOCALAPPDATA"]=str(root)
    def append(text):
        with log.open("a",encoding="utf8") as out:
            out.write(json.dumps(dict(type="event_msg",payload=dict(type="agent_message",message=text)))+"\n")
    append("真实进程 · 第一条")
    ag.write_text(json.dumps(dict(source="MODEL",type="PLANNER_RESPONSE",status="DONE",content="另一条"))+"\n",encoding="utf8")
    dsh=root/"session.v4.jsonl"
    dsh.write_text(json.dumps(dict(type="session",version=4))+"\n"+json.dumps(
        dict(type="user/message",data=dict(role="user",source=dict(kind="user"),
             content=[dict(type="text",text="DSH 原文")])) )+"\n",encoding="utf8")
    conf=root/"projects.json"
    conf.write_text(json.dumps([dict(Name="本机测试",Root=str(root),Logs=[str(log),str(ag),str(dsh)],Review=False,AntigravityHook=True,Artifacts=True)]),encoding="utf8")
    p=subprocess.Popen([str(exe),str(conf)],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,env=env)
    try:
        code=read_code(p)
        req("home",expected=401)
        auth=req("pair","POST",{"code":code})[0]["token"]
        req("pair","POST",{"code":code},expected=401)
        obj,tag=req("home",auth=auth)
        assert obj["projects"][0]["name"]=="本机测试"
        assert [t["agent"] for t in obj["projects"][0]["threads"]]==["Codex","Antigravity","DSH"]
        assert obj["projects"][0]["threads"][2]["mode"]=="open"
        assert req("page?key=0-2",auth=auth)[0]["list"][0]["text"]=="DSH 原文"
        dsid=obj["projects"][0]["threads"][2]["identity"]
        req("harness?key=0-2&identity="+dsid,expected=401)
        req("harness?key=0-2&identity=wrong",auth=auth,expected=409)
        assert req("harness?key=0-2&identity="+dsid,auth=auth)[0]["turns"]==[]
        req("models?key=0-2&identity="+dsid,auth=auth,expected=409)
        req("models?key=0-0",auth=auth,expected=409)
        print("PASS: board scoped to DSH / model discovery bound to interactive Codex thread")
        assert obj["search"]
        req("search","POST",{"query":"原文"},expected=401)
        req("search","POST",{"query":" "},auth=auth,expected=400)
        matches=req("search","POST",{"query":"原文","agent":"DSH"},auth=auth)[0]["hits"]
        assert len(matches)==1 and matches[0]["key"]=="0-2"
        hit=matches[0]
        remote=req("page?key=0-2&identity="+hit["identity"]+"&at="+str(hit["offset"])+"&mark="+hit["mark"],auth=auth)[0]
        assert remote["list"][0]["text"]=="DSH 原文"
        assert req("search","POST",{"query":"原文","agent":"Codex"},auth=auth)[0]["hits"]==[]
        print("PASS: EXE / scoped search / jump to verified result / filter")
        req("home",auth=auth,etag=tag,expected=304)
        p1,_=req("page?key=0-0",auth=auth)
        assert p1["list"][0]["text"]=="真实进程 · 第一条"
        assert req("page?key=0-1",auth=auth)[0]["list"][0]["text"]=="另一条"
        append("补齐增量")
        req("home",auth=auth,etag=tag)
        pn,_=req("page?key=0-0&after=0",auth=auth)
        assert pn["delta"] and len(pn["list"])==1 and pn["list"][0]["text"]=="补齐增量"
        req("ask?key=0",method="POST",obj={"text":"synthetic only"},auth=auth,expected=400)
        t=obj["projects"][0]["threads"][1]
        assert t["mode"]=="queue" and t["artifacts"]==["task.md"]
        assert req("artifact?key=0-1&name=task.md",auth=auth)[0]["text"]=="## Checklist"
        assert req("message?key=0-1&id=0",auth=auth)[0]["text"]=="另一条"
        b={"identity":t["identity"],"rev":t["rev"],"text":"检查首屏","nonce":str(uuid.uuid4()),"action":"send"}
        req("follow?key=0-1","POST",b,expected=401)
        req("follow?key=0-1","POST",b,auth)
        ev=dict(hookEventName="PreInvocation",workspacePaths=[str(root)],conversationId=gid,transcriptPath=str(ag))
        def hook(event):
            return json.loads(subprocess.check_output([str(exe),"--antigravity-hook"],input=json.dumps(event).encode(),timeout=4,env=env))
        assert hook(dict(ev,workspacePaths=[str(folder)]))=={}
        assert hook(ev)=={"injectSteps":[{"userMessage":"检查首屏"}]}
        assert hook(ev)=={}
        result=req("home",auth=auth)[0]["projects"][0]["threads"][1]
        assert result["work"]["state"]=="handed" and "hookAt" in result
        req("follow?key=0-1","POST",b,auth,expected=409)
        rec=req("receipt?key=0-1&nonce="+b["nonce"]+"&identity="+t["identity"],auth=auth)[0]
        assert rec["accepted"] and rec["nonce"]==b["nonce"]
        with log.open("a",encoding="utf8") as fout:
            fout.write(json.dumps(dict(type="event_msg",payload=dict(type="user_message",message="电脑交接位置")))+"\n")
        p.stdin.write(b"h 1\n");p.stdin.flush()
        for _ in range(40):
            mark=req("home",auth=auth)[0].get("handoff")
            if mark:break
            time.sleep(.05)
        assert mark and mark["summary"]=="电脑交接位置"
        page=req("page?key=0-0&identity="+mark["identity"]+"&at="+str(mark["offset"])+"&mark="+mark["mark"],auth=auth)[0]
        assert page["list"][0]["text"]=="电脑交接位置"
        print("PASS: EXE / explicit PC handoff / verified anchor / receipt")
        print("PASS: EXE / queued follow-up / scoped Hook subprocess / single receipt / artifact / message")
        print("PASS: EXE / pairing / reject reuse / ETag / Codex + Antigravity / incremental update / disabled review")
    finally:
        if p.poll() is None:
            p.stdin.write(b"q\n");p.stdin.flush()
        assert p.wait(timeout=8)==0
    # Real gateway restart with identical fixtures. Old pairing expires; file
    # identities survive appends. Neither handoff nor acceptance is fabricated.
    p=subprocess.Popen([str(exe),str(conf)],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,env=env)
    try:
        code=read_code(p)
        req("home",auth=auth,expected=401)
        fresh=req("pair","POST",{"code":code})[0]["token"]
        home=req("home",auth=fresh)[0]
        assert home.get("handoff") is None
        assert [v["identity"] for v in home["projects"][0]["threads"]]==[v["identity"] for v in obj["projects"][0]["threads"]]
        assert req("receipt?key=0-1&nonce="+b["nonce"]+"&identity="+t["identity"],auth=fresh)[0]["accepted"] is False
        page=req("page?key=0-0&identity="+mark["identity"]+"&at="+str(mark["offset"])+"&mark="+mark["mark"],auth=fresh)[0]
        assert page["list"][0]["text"]=="电脑交接位置"
        print("PASS: EXE restart / new pairing / stable 3-provider identities / previous anchor / no old receipt")
    finally:
        if p.poll() is None:
            p.stdin.write(b"q\n");p.stdin.flush()
        assert p.wait(timeout=8)==0
    print("PASS: local listener exited")
def automatic(exe):
    root=Path(tempfile.mkdtemp(prefix="alice-auto-",dir=Path.cwd()))
    host=root/exe.name
    shutil.copyfile(exe,host)
    env=dict(os.environ,HOME=str(root),USERPROFILE=str(root),LOCALAPPDATA=str(root),
             CODEX_HOME=str(root/"custom"),DSH_HOME=str(root/"harness"))
    log=root/".codex/sessions/2026/12/14/rollout-first.jsonl"
    ag=root/".gemini/antigravity/brain"/str(uuid.uuid4())/".system_generated/logs/transcript.jsonl"
    ds=root/"harness/sessions/bucket/example/session.v4.jsonl"
    def record(path,*entries):
        path.parent.mkdir(exist_ok=True,parents=True)
        with path.open("a",encoding="utf8") as f:
            for item in entries:f.write(json.dumps(item)+"\n")
    def msg(text):return dict(type="event_msg",payload=dict(type="user_message",message=text))
    record(log,dict(type="session_meta",payload=dict(id=str(uuid.uuid4()),cwd=str(root))),msg("自动发现"))
    record(ag,dict(source="MODEL",type="PLANNER_RESPONSE",status="DONE",content="成果"))
    record(ds,dict(type="session",version=4,cwd=str(root)),dict(type="user/message",data=dict(
        role="user",source=dict(kind="user"),content=[dict(type="text",text="交付物")])))
    result=subprocess.check_output([str(host),"--inventory"],cwd=root,env=env,timeout=6).decode("utf8")
    assert "合计 3 条" in result and "自动发现\n" not in result and "配对码" not in result,result
    p=subprocess.Popen([str(host)],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,cwd=root,env=env)
    try:
        code=read_code(p)
        req("home",expected=401)
        auth=req("pair","POST",{"code":code})[0]["token"]
        def wait(route,count):
            end=time.monotonic()+14
            while time.monotonic()<end:
                obj=req(route,auth=auth)[0]
                assert obj["projects"]==[]
                batch=obj["library"]
                if not batch["loading"] and len(batch["rows"])==count:return batch
                time.sleep(.08)
            raise AssertionError("automatic discovery did not converge")
        def after(batch):return "home?library="+batch["epoch"]+"&cursor="+str(batch["cursor"])
        first=wait("home",3)
        assert first["reset"] and first["counts"]==dict(Codex=1,Antigravity=1,DSH=1)
        for r in first["rows"]:
            t=r["thread"];key="?key="+t["key"]+"&identity="+t["identity"]
            assert t["history"] and t["mode"]=="open"
            assert req("page"+key,auth=auth)[0]["list"][0]["text"]==dict(Codex="自动发现",Antigravity="成果",DSH="交付物")[t["agent"]]
            req("files"+key,auth=auth,expected=403)
            req("follow"+key,"POST",{},auth,expected=403)
            if t["agent"]=="Codex":identity=t["identity"]
        idle,tag=req(after(first),auth=auth)
        assert not idle["library"]["rows"]
        req(after(first),auth=auth,etag=tag,expected=304)
        record(root/"custom/archived_sessions/rollout-next.jsonl",msg("归档新增"))
        second=wait(after(first),1) # no button, config edit or restart
        assert second["total"]==4 and second["rows"][0]["thread"]["title"]=="归档新增"
        record(log,msg("追加"))
        p.stdin.write(b"r\n");p.stdin.flush()
        third=wait(after(second),1)
        t=third["rows"][0]["thread"]
        assert t["identity"]==identity and t["title"]=="追加"
        assert not (root/"projects.json").exists()
        print("PASS: EXE / no arguments or config / pairing / 3 auto providers / read / idle 304 / new archive via timer / R append / stable identity")
    finally:
        if p.poll() is None:
            p.stdin.write(b"q\n");p.stdin.flush()
        assert p.wait(timeout=8)==0

if __name__=="__main__":
    exe=Path(sys.argv[1]).resolve()
    automatic(exe)
    run(exe)
