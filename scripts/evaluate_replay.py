#!/usr/bin/env python3
"""Evaluate labelled replay exports without conflating misses with successful OCR accuracy.
Input JSONL: one row per presentation {kind, expected: string|null, returned: [strings], latencyMs: number|null}.
Synthetic fixtures must not be mixed into the held-out acceptance dataset.
"""
import argparse,json,math,statistics
p=argparse.ArgumentParser();p.add_argument('jsonl');a=p.parse_args()
rows=[json.loads(line) for line in open(a.jsonl) if line.strip()]
def ci(k,n):
 if not n:return None
 z=1.96;phat=k/n;d=1+z*z/n;m=(phat+z*z/(2*n))/d;r=z*math.sqrt(phat*(1-phat)/n+z*z/(4*n*n))/d
 return [m-r,m+r]
def report(data):
 positives=[r for r in data if r.get('expected') is not None];negative=[r for r in data if r.get('expected') is None]
 correct=[r for r in positives if r.get('returned')==[r['expected']]]
 wrong=[r for r in data if any(value!=r.get('expected') for value in r.get('returned',[]))]
 duplicate=[r for r in data if len(r.get('returned',[]))>len(set(r.get('returned',[])))]
 missed=[r for r in positives if not r.get('returned')]
 latency=sorted(float(r['latencyMs']) for r in correct if r.get('latencyMs') is not None)
 def rate(k,n):return k/n if n else None
 return dict(samples=len(data),positive=len(positives),negative=len(negative),exactReturns=len(correct),exactRate=rate(len(correct),len(positives)),exactRate95CI=ci(len(correct),len(positives)),falseReturnPresentations=len(wrong),falseReturnRate=rate(len(wrong),len(data)),falseReturnRate95CI=ci(len(wrong),len(data)),missed=len(missed),missRate=rate(len(missed),len(positives)),duplicatePresentations=len(duplicate),latencyP50Ms=statistics.median(latency) if latency else None,latencyP95Ms=latency[math.ceil(len(latency)*.95)-1] if latency else None)
print(json.dumps({'all':report(rows),'byKind':{kind:report([r for r in rows if r.get('kind')==kind]) for kind in sorted(set(r.get('kind','unknown') for r in rows))}},indent=2,ensure_ascii=False))
