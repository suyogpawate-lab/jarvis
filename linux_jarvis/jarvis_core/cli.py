import argparse, json
from .runtime import JarvisRuntime

def main():
    p=argparse.ArgumentParser(prog="jarvis-linux"); p.add_argument("--check",action="store_true")
    a=p.parse_args(); app=JarvisRuntime()
    try:
        if a.check: print(json.dumps(app.check(),indent=2)); return 0
        print("J.A.R.V.I.S. Linux core. Type /quit to exit.")
        while True:
            try: prompt=input("\nYou> ").strip()
            except (EOFError,KeyboardInterrupt): print("\nJ.A.R.V.I.S. offline."); break
            if prompt.lower() in {"/quit","/exit"}: break
            print("\nJ.A.R.V.I.S.> "+app.handle(prompt))
    finally: app.close()
    return 0
if __name__=="__main__": raise SystemExit(main())
