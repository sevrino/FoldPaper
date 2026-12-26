import json,re,sys,collections,datetime as D
ev=json.load(open('single-mt/p.json'))['recording']['events']
t={}
for l in open('results/single-profile.log'):
    m=re.match(r'\[(\d+):(\d+):(\d+) .*RESULT (spread|dense)',l)
    if m: t[m[4]]=int(m[1])*3600+int(m[2])*60+int(m[3])
def sec(s): d=D.datetime.fromisoformat(re.sub(r'(\.\d{6})\d*',r'\1',s)); return d.hour*3600+d.minute*60+d.second
for ph,dur in(('spread',14),('dense',9)):
    self_=collections.Counter();incl=collections.Counter();thr=collections.Counter();n=0
    for e in ev:
        v=e['values']
        if e['type']!='jdk.ExecutionSample' or not(t[ph]-dur<=sec(v['startTime'])<t[ph]): continue
        if not v.get('stackTrace'): continue
        fr=[f['method']['type']['name'].replace('/','.').split('.')[-1]+'.'+f['method']['name'] for f in v['stackTrace']['frames']]
        th=v['sampledThread']['javaName'] or '?'
        if 'Tick' not in th and th!='Server thread': continue
        n+=1; thr[th]+=1; self_[fr[0]]+=1
        for f in set(fr): incl[f]+=1
    print('==',ph,n,dict(thr))
    print(' self',[(k,round(100*c/n,1)) for k,c in self_.most_common(28)])
    print(' incl',[(k,round(100*c/n,1)) for k,c in incl.most_common(75)])
