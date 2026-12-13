#!/usr/bin/env python3
"""在隔离的无头Chrome测试共用领奖脚本；不是Android WebView验收。"""
import argparse
import datetime as dt
import hashlib
import http.server
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import threading
import uuid
from html.parser import HTMLParser

ROOT = Path(__file__).resolve().parent.parent
SCENARIOS = ("green-dot", "empty", "delayed-entry", "delayed-claim", "loading", "missing-entry", "stalled-claim", "nested-action")
SCRIPT = ROOT / "app/src/main/java/com/local/sgplaykeeper/CompletedTaskPageScript.java"
FIXTURE = ROOT / "app/src/devLocal/assets/fixtures/completed-tasks.html"


def production_script():
    text = SCRIPT.read_text().split("static final String SCRIPT =", 1)[1].rsplit(";", 1)[0]
    return "".join(json.loads(value) for value in re.findall(r'"(?:\\.|[^"\\])*"', text))


def harness():
    js = json.dumps(production_script(), ensure_ascii=False)
    return """<script>
const probeScript=__SCRIPT__;
let found=new Set(),completed=0,empty=0,probes=[];
function finish(status){
 const result={scenario,status,found:found.size,completed,remainingGreen:document.querySelectorAll('.status-dot.ready').length,
   grayStillPresent:Array.from(document.querySelectorAll('.task-item')).some(e=>e.textContent.includes('灰点')),probes};
 const report=document.createElement('pre');report.id='pk-test-result';report.textContent=JSON.stringify(result);document.body.append(report);
}
function tick(){
 const r=eval(probeScript);probes.push(r);
 if(r.startsWith('task_selected|'))found.add(r.slice('task_selected|'.length));
 if(r.startsWith('completed_verified|'))completed++;
 empty=r==='done'?empty+1:0;
 if(empty>=2){finish('verified');return;}
 if(probes.length>=150){finish('timed_out');return;}
 setTimeout(tick,150);
}
setTimeout(tick,100);
</script>""".replace("__SCRIPT__", js)


class ReportParser(HTMLParser):
    def __init__(self):
        super().__init__(); self.active=False; self.parts=[]

    def handle_starttag(self, tag, attrs):
        if tag == "pre" and dict(attrs).get("id") == "pk-test-result": self.active=True

    def handle_endtag(self, tag):
        if tag == "pre": self.active=False

    def handle_data(self, data):
        if self.active: self.parts.append(data)


def passed(result):
    s=result["scenario"]
    if s in ("green-dot","delayed-entry","delayed-claim"):
        return result["status"]=="verified" and result["found"]==1 and result["completed"]==1 and result["remainingGreen"]==0 and result["grayStillPresent"]
    if s=="empty": return result["status"]=="verified" and result["found"]==0 and result["completed"]==0
    return result["status"]=="timed_out" and result["completed"]==0


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scenario", choices=SCENARIOS)
    args=parser.parse_args()
    candidates=[Path("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome")]
    browser=next((str(p) for p in candidates if p.exists()), None) or shutil.which("google-chrome") or shutil.which("chromium")
    if not browser: raise SystemExit("未找到Chrome/Chromium，请先安装或使用Android模拟器测试")
    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path.startswith("/AFK.html"):
                body=FIXTURE.read_text().replace("</html>", harness()+"</html>").encode()
                self.send_response(200);self.send_header("Content-Type","text/html; charset=utf-8")
                self.send_header("Content-Length",str(len(body)));self.end_headers();self.wfile.write(body)
            else:self.send_response(404);self.end_headers()
        def log_message(self, *args):pass
    server=http.server.ThreadingHTTPServer(("127.0.0.1",0),Handler)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    reports=[]
    try:
        for scenario in ([args.scenario] if args.scenario else SCENARIOS):
            with tempfile.TemporaryDirectory(prefix="pk-fixture-chrome-") as profile:
                argv=[browser,"--headless=new","--disable-background-networking","--disable-component-update",
                      "--no-first-run","--no-default-browser-check","--disable-sync","--no-proxy-server",
                      "--user-data-dir="+profile,"--host-resolver-rules=MAP sgplay.cc 127.0.0.1",
                      "--virtual-time-budget=30000","--dump-dom",
                      f"http://sgplay.cc:{server.server_port}/AFK.html?scenario={scenario}#/hang"]
                output=subprocess.run(argv,capture_output=True,timeout=70)
                parsed=ReportParser();parsed.feed(output.stdout.decode(errors="replace"))
                result=json.loads("".join(parsed.parts)) if parsed.parts else {"scenario":scenario,"status":"browser_error","found":-1,"completed":-1}
                result["passed"]=passed(result) if result["status"]!="browser_error" else False
                result["expectedStatus"]="verified" if scenario in SCENARIOS[:4] else "timed_out"
                if scenario=="nested-action":result["knownIssue"]="外层容器与按钮同文时可能误点容器；本轮不修改正式脚本"
                reports.append(result)
                print(scenario+": "+("PASS" if result["passed"] else "FAIL")+" / "+result["status"],flush=True)
    finally:server.shutdown();server.server_close()
    target=ROOT/"local-debug/web-fixtures";target.mkdir(parents=True,exist_ok=True)
    (target/"results.json").write_text(json.dumps(reports,indent=2,ensure_ascii=False))
    success=all(r["passed"] for r in reports)
    run_id="dev-web-"+dt.datetime.now().strftime("%Y%m%d-%H%M%S")+"-"+uuid.uuid4().hex[:8]
    run=ROOT/"local-debug/runs"/run_id;run.mkdir(parents=True)
    (run/"page-evidence.json").write_text(json.dumps(reports,indent=2,ensure_ascii=False))
    (run/"result.json").write_text(json.dumps({"runId":run_id,"mode":"web-fixture","status":"ok" if success else "error"}))
    (run/"host-build-info.json").write_text(json.dumps({"scriptSha256":hashlib.sha256(production_script().encode()).hexdigest(),"engine":"isolated-headless-chrome"},indent=2))
    (run/"summary.md").write_text("# 本地网页回放结果\n\n运行："+run_id+"\n\n"
        +"\n".join("- "+r["scenario"]+"："+("符合预期" if r["passed"] else "异常")+" / "+r["status"] for r in reports)
        +"\n\n预期超时被捕获也算场景验证通过，不代表领奖成功。nested-action保留了误点外层容器的已知问题。"
        +"\n\n这是Chrome页面脚本测试，尚不能代表Android WebView或实号验收。\n")
    (run/"codex-input.md").write_text("请读取summary.md和page-evidence.json，分析实际探测序列与预期结果。"
        +"区分预期超时与新异常，勿将网页测试写成Android实测。\n")
    (ROOT/"local-debug/latest.json").write_text(json.dumps({"runId":run_id,"kind":"web-fixture","directory":str(run)},ensure_ascii=False))
    print("Codex可直接读取："+str(run),flush=True)
    return 0 if success else 1


if __name__=="__main__":raise SystemExit(main())
