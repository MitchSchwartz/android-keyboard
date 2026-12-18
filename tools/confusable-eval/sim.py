import re, subprocess, sys
SETS = [["your","you're"],["its","it's"],["their","there","they're"],["then","than"],
        ["to","too"],["lose","loose"],["affect","effect"],["whose","who's"],["weather","whether"],["quiet","quite"]]
ALT = {}
for s in SETS:
    for w in s: ALT[w]=[x for x in s if x!=w]
def variants(sent):
    toks = re.findall(r"[A-Za-z]+(?:'[A-Za-z]+)?|[^A-Za-z\s]|\s+", sent)
    out=[]
    for i,t in enumerate(toks):
        k=t.lower()
        if k in ALT:
            for a in ALT[k]:
                if t[0].isupper(): a=a[0].upper()+a[1:]
                out.append((i,t,a,''.join(toks[:i]+[a]+toks[i+1:])))
    return out
good=[l.strip() for l in open('good.txt') if l.strip()]
bad=[l.strip() for l in open('bad.txt') if l.strip()]
lines=[];meta=[]
for kind,L in (('good',good),('bad',bad)):
    for s in L:
        lines.append(s);meta.append((kind,s,None))
        for v in variants(s):
            lines.append(v[3]);meta.append((kind,s,v))
p=subprocess.run(['./build/lmtest','/home/mitch/Documents/GitHub/android-keyboard/java/res-large/raw/ml4_q6_k.gguf'],input='\n'.join(lines)+'\n',capture_output=True,text=True)
sc=[float(m.group(1)) for l in p.stdout.splitlines() if (m:=re.match(r'\s*(-?\d+\.\d+)\s',l))]
assert len(sc)==len(lines),(len(sc),len(lines))
base={};rows=[]
for (kind,s,v),x in zip(meta,sc):
    if v is None: base[s]=x
    else: rows.append((kind,s,v,x-base[s]))
import collections
for margin in (2,3,4,5):
    fp=sum(1 for k,s,v,d in rows if k=='good' and d>=margin)
    tp=sum(1 for k,s,v,d in rows if k=='bad' and d>=margin)
    print(f"margin {margin}: false flags on good={fp}/{len(good)} sentences, bad-sentence flags={tp}/{len(bad)}")
print("\n-- good sentences that a variant beats by >=2 --")
for k,s,v,d in rows:
    if k=='good' and d>=2: print(f"{d:5.1f} {v[1]}->{v[2]} | {s}")
print("\n-- bad sentences: best variant margin --")
best={}
for k,s,v,d in rows:
    if k=='bad' and (s not in best or d>best[s][0]): best[s]=(d,v)
for s in bad: print(f"{best[s][0] if s in best else float('nan'):5.1f} {s}")
