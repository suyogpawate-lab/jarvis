import json, os, urllib.request
from .config import Config
from .memory import MemoryStore
from .security import ApprovalGate, AuditLog
from .resources import ResourceGovernor

class LocalModels:
    def __init__(self,cfg,governor=None):
        self.cfg=cfg; self.governor=governor or ResourceGovernor()
    def chat(self,model,messages,max_tokens=512):
        self.governor.require("local_llm")
        body=json.dumps({"model":model,"messages":messages,"stream":False,"keep_alive":0,
                         "options":{"num_predict":max_tokens,"temperature":0.35}}).encode()
        req=urllib.request.Request(self.cfg.ollama_url+"/api/chat",data=body,headers={"Content-Type":"application/json"})
        with urllib.request.urlopen(req,timeout=self.cfg.model_timeout) as r: data=json.loads(r.read())
        return str(data.get("message",{}).get("content","")).strip()
    def orchestrate(self,prompt,evidence=None):
        system=("You are J.A.R.V.I.S., a precise, composed local-first assistant. Be concise; "
                "never claim an action without tool evidence. Distinguish facts, inference and uncertainty. /no_think")
        user=prompt+(("\n\nVerified local tool results:\n"+json.dumps(evidence,ensure_ascii=False)) if evidence is not None else "")
        return self.chat(self.cfg.orchestrator_model,[{"role":"system","content":system},{"role":"user","content":user}])
    def code_assist(self,task):
        return self.chat(self.cfg.coder_model,[
          {"role":"system","content":"You are J.A.R.V.I.S.'s local engineering specialist. Propose code, tests and diffs; do not execute code or claim tests passed without results."},
          {"role":"user","content":task}],900)

class OmniRoute:
    def __init__(self,cfg): self.cfg=cfg
    def complete(self,task):
        if not self.cfg.allow_omniroute or not self.cfg.omniroute_api_key: raise PermissionError("OmniRoute disabled or key missing")
        body=json.dumps({"model":self.cfg.omniroute_model,"stream":False,"messages":[
          {"role":"system","content":"Answer only the approved task. You have no implicit access to user files or devices."},
          {"role":"user","content":task}]}).encode()
        req=urllib.request.Request(self.cfg.omniroute_base_url+"/chat/completions",data=body,
          headers={"Content-Type":"application/json","Authorization":"Bearer "+self.cfg.omniroute_api_key})
        with urllib.request.urlopen(req,timeout=self.cfg.model_timeout) as r: data=json.loads(r.read())
        return str(data["choices"][0]["message"]["content"]).strip()

class JarvisRuntime:
    def __init__(self,cfg=None):
        self.cfg=cfg or Config.from_env(); self.cfg.home.mkdir(parents=True,exist_ok=True); os.chmod(self.cfg.home,0o700)
        self.audit=AuditLog(self.cfg.audit_path); self.approval=ApprovalGate(self.audit)
        self.memory=MemoryStore(self.cfg.db_path); self.governor=ResourceGovernor()
        self.models=LocalModels(self.cfg,self.governor); self.omni=OmniRoute(self.cfg)
        self.needle=None; self.tools={}
    def _build_needle(self):
        if self.needle is not None: return self.needle
        os.environ.setdefault("CACTUS_TELEMETRY","0"); os.environ.setdefault("DO_NOT_TRACK","1")
        import cactus
        @cactus.tool
        def system_status()->dict:
            """Read CPU, RAM and root disk status from this Linux host."""
            import psutil
            m=psutil.virtual_memory(); d=psutil.disk_usage("/")
            return {"cpu_percent":psutil.cpu_percent(interval=0.1),"ram_percent":m.percent,
                    "ram_available_mb":round(m.available/1048576),"disk_percent":d.percent}
        @cactus.tool
        def remember_fact(content:str,category:str="general")->dict:
            """Store a fact the user explicitly asked JARVIS to remember."""
            return self.memory.remember(content,category)
        @cactus.tool
        def search_memory(query:str)->list:
            """Search JARVIS local SQLite full-text memory."""
            return self.memory.search(query)
        @cactus.tool
        def local_code_assist(task:str)->dict:
            """Ask the local Qwen2.5-Coder-0.5B-Instruct specialist for code help. This does not execute code."""
            return {"model":self.cfg.coder_model,"answer":self.models.code_assist(task),"executed":False}
        @cactus.tool
        def complex_task(task:str,reason:str="Complex reasoning or research")->dict:
            """Send a complex task to OmniRoute only after explicit interactive user approval."""
            if not self.approval.confirm("OmniRoute network submission",reason+"\n"+task[:1000]):
                return {"status":"denied","sent":False}
            answer=self.omni.complete(task); self.audit.write("omniroute_completed",{"task_chars":len(task)})
            return {"status":"completed","sent":True,"answer":answer}
        self.tools={"system_status":system_status,"remember_fact":remember_fact,"search_memory":search_memory,
                    "local_code_assist":local_code_assist,"complex_task":complex_task}
        self.needle=cactus.Cactus(tools=list(self.tools.values()),
          system="assistant: J.A.R.V.I.S.; device: Debian Linux x86-64; network: offline-first")
        return self.needle
    def _fallback(self,prompt):
        self.audit.write("needle_unknown_fallback",{"prompt_chars":len(prompt)})
        try: return self.models.orchestrate(prompt)
        except Exception as exc: return f"Local Qwen3 fallback unavailable ({type(exc).__name__}); no cloud provider was contacted."
    def handle(self,prompt):
        prompt=prompt.strip()
        if not prompt: return "I didn't receive a request."
        self.audit.write("request_received",{"chars":len(prompt)})
        try:
            agent=self._build_needle()
            response=agent.complete(prompt)
            # This implementation executes the validated calls itself so it can put
            # AEGIS approval between proposal and any external action. Reset to avoid
            # leaving a pending Needle tool-call turn in its conversational state.
            agent.reset()
        except Exception as exc:
            self.audit.write("needle_error",{"error":type(exc).__name__}); return self._fallback(prompt)
        conf=response.get("confidence")
        if response.get("suppressed_calls") or (isinstance(conf,(int,float)) and conf<self.cfg.min_needle_confidence):
            self.audit.write("needle_untrusted_call",{"confidence":conf}); return self._fallback(prompt)
        calls=response.get("function_calls") or []
        if response.get("type")!="call" or not calls: return self._fallback(prompt)
        outputs=[]; used_omni=False
        for call in calls:
            name=call.get("name"); fn=self.tools.get(name); args=call.get("arguments") or {}
            if fn is None:
                self.audit.write("needle_unknown_tool",{"tool":str(name)}); return self._fallback(prompt)
            try:
                result=fn(**args); outputs.append({"name":name,"result":result})
                used_omni=used_omni or name=="complex_task"; self.audit.write("tool_executed",{"tool":name})
            except Exception as exc:
                self.audit.write("tool_error",{"tool":str(name),"error":type(exc).__name__})
                outputs.append({"name":name,"error":type(exc).__name__})
        if used_omni:
            answers=[x["result"].get("answer") for x in outputs if isinstance(x.get("result"),dict) and x["result"].get("answer")]
            return "\n\n".join(answers) if answers else "The external task was not submitted or did not complete."
        try: return self.models.orchestrate(prompt,outputs)
        except Exception: return json.dumps(outputs,ensure_ascii=False,indent=2)
    def check(self):
        import importlib.util, shutil, psutil, sys
        s=self.governor.snapshot()
        return {"python":sys.version.split()[0],"ollama":bool(shutil.which("ollama")),
          "needle_package":importlib.util.find_spec("cactus") is not None,"ptts":bool(shutil.which("ptts")),
          "obscura":bool(shutil.which(self.cfg.browser_bin)),
          "ram_total_mb":round(psutil.virtual_memory().total/1048576),
          "ram_available_mb":s.ram_available_mb,
          "models":{"orchestrator":self.cfg.orchestrator_model,"coder":self.cfg.coder_model},
          "note":"Presence checks are not inference tests; verify tags and native runtimes separately."}
    def close(self): self.memory.close()
