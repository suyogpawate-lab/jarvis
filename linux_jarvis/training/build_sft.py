import argparse,json,random
from pathlib import Path

def read_rows(path):
    rows=[]
    for n,line in enumerate(Path(path).read_text(encoding="utf-8").splitlines(),1):
        if not line.strip(): continue
        row=json.loads(line)
        if not isinstance(row.get("messages"),list) or not row["messages"]: raise ValueError(f"{path}:{n}: missing messages")
        if row["messages"][-1].get("role")!="assistant": raise ValueError(f"{path}:{n}: final role must be assistant")
        rows.append(row)
    if not rows: raise ValueError(f"empty source: {path}")
    return rows

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--identity",required=True); p.add_argument("--replay",required=True); p.add_argument("--tools",required=True)
    p.add_argument("--ratios",default="70,20,10"); p.add_argument("--total",type=int,default=20000)
    p.add_argument("--seed",type=int,default=42); p.add_argument("--output",required=True)
    a=p.parse_args(); ratios=[int(x) for x in a.ratios.split(",")]
    if len(ratios)!=3 or sum(ratios)!=100 or min(ratios)<0: raise SystemExit("ratios must be 3 non-negative integers summing to 100")
    pools=[read_rows(a.identity),read_rows(a.replay),read_rows(a.tools)]
    counts=[a.total*r//100 for r in ratios]; counts[-1]=a.total-sum(counts[:-1])
    rng=random.Random(a.seed); rows=[]
    for pool,count in zip(pools,counts): rows.extend(rng.choices(pool,k=count))
    rng.shuffle(rows); out=Path(a.output); out.parent.mkdir(parents=True,exist_ok=True)
    out.write_text("".join(json.dumps(x,ensure_ascii=False)+"\n" for x in rows),encoding="utf-8")
    print(json.dumps({"output":str(out),"examples":len(rows),"category_counts":counts,"ratios":ratios}))

if __name__=="__main__": main()
