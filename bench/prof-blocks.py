"""usage: prof-blocks.py <jfr print output> <server log>   where the time of each phase of the block benchmark goes"""
import re,sys,collections
t=[]
for l in open(sys.argv[2]):
    m=re.match(r'\[(\d+):(\d+):(\d+) .*RESULT (.*?): mspt',l)
    if m: t.append((m[4],int(m[1])*3600+int(m[2])*60+int(m[3])))
ev=[]
for b in open(sys.argv[1]).read().split('jdk.ExecutionSample')[1:]:
    m=re.search(r'startTime = (\d+):(\d+):(\d+)',b); th=re.search(r'sampledThread = "([^"]*)"',b)
    fr=[re.sub(r'\(.*','',x.strip()).split('.') for x in re.findall(r'^    (\S.*?)line:',b,re.M)]
    if m and th: ev.append((int(m[1])*3600+int(m[2])*60+int(m[3]),th[1],['.'.join(f[-2:]) for f in fr]))
for ph,end in t:
    s=[e for e in ev if end-14<=e[0]<end and ('Tick' in e[1] or e[1]=='Server thread')]; n=max(1,len(s))
    self_=collections.Counter(e[2][0] for e in s if e[2]); incl=collections.Counter(f for e in s for f in set(e[2]))
    print('==',ph,len(s),dict(collections.Counter(e[1] for e in s)))
    print('  self',[(k,round(100*c/n)) for k,c in self_.most_common(12)]); print('  incl',[(k,round(100*c/n)) for k,c in incl.most_common(45)])
