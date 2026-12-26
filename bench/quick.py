#!/usr/bin/env python3
"""Compares builds of the server in minutes instead of tens of minutes.

  quick.py save <name>                       keeps the server jar built last (./build.sh dev) as <name>
  quick.py run <name>[@option...] ...        measures them in turn and compares each with the first
      -s blocks|kite|skript|mobs   blocks alone or with a script listening to all their events, or villagers   (default blocks)
      -p pistons,water,...    only these phases                                          (default all)
      -n 2                    servers started per build, use 4 or more before deciding on a few percent
      -r 3                    rounds in each, of which the first only warms up

Ticks follow each other without the usual pause up to 50 ms. That makes the time per tick differ from the one at 20 ticks
per second, so use this to compare builds and run-*.sh for the numbers in the README.
"""
import argparse, itertools, os, pathlib, random, re, shutil, statistics, subprocess, sys, time
BENCH = pathlib.Path(__file__).resolve().parent; ROOT = BENCH.parent; HOME = BENCH / 'quick'
JAVA = ROOT / '.tools/jdk25/Contents/Home/bin/java'; BUILT = ROOT / 'Paper-mt/paper-server/build/libs/paper-server-26.4.1.local-SNAPSHOT.jar'

def prepare(scenario, slot):
    d = HOME / scenario / slot
    if not (d / 'libraries').exists():
        d.mkdir(parents=True, exist_ok=True); src = BENCH / 'blocks-mt'
        for f in ('eula.txt', 'bukkit.yml', 'spigot.yml', 'server.properties', 'commands.yml'): shutil.copy(src / f, d / f)
        shutil.copytree(src / 'config', d / 'config', dirs_exist_ok=True); os.symlink(src / 'libraries', d / 'libraries')
        (d / 'plugins/bStats').mkdir(parents=True); (d / 'plugins/bStats/config.yml').write_text('enabled: false\n')
        (d / 'plugins/faststats').mkdir(); (d / 'plugins/faststats/config.properties').write_text('enabled=false\n')
    p = d / 'plugins'; shutil.copy(BENCH / ('plugin-single/SingleBench.jar' if scenario == 'mobs' else 'plugin-blocks/BlockBench.jar'), p)
    if scenario == 'kite':
        (p / 'Kite/scripts').mkdir(parents=True, exist_ok=True); shutil.copy(BENCH / 'kite/download/Kite.jar', p)
        for f in (BENCH / 'kite-compare/scripts/events').glob('*.kts'): shutil.copy(f, p / 'Kite/scripts')
    if scenario == 'skript':
        (p / 'Skript/scripts').mkdir(parents=True, exist_ok=True); shutil.copy(BENCH / 'skript/download/Skript-2.17.2.jar', p / 'Skript.jar')
        shutil.copy(BENCH / 'skript/config.sk', p / 'Skript'); shutil.copy(BENCH / 'skript/scripts/blocks.sk', p / 'Skript/scripts')
    return d

def start(variant, a, n):
    name, *opts = variant.split('@'); jar = HOME / 'jars' / f'{name}.jar'
    if not jar.exists(): sys.exit(f'{jar} does not exist, use "save"')
    d = prepare(a.scenario, 'server'); res = d / 'result.txt'; res.unlink(missing_ok=True)
    cp = ':'.join([str(jar), *map(str, sorted((BENCH / 'blocks-mt/libraries').rglob('*.jar')))])
    cmd = [str(JAVA), '-Xms3G', '-Xmx3G', '--enable-native-access=ALL-UNNAMED', '-Dbench.quick=true', f'-Dbench.rounds={a.rounds}', f'-Dbench.only={a.phases}',
           '-Dfaststats.enabled=false', *opts, *a.java, '-cp', cp, 'org.bukkit.craftbukkit.Main', '--nogui', '--port', '25599']
    if any((d / 'world').glob('dimensions/minecraft/bench_*/region/*.mca')):  # a finished run does not save this world, one which was interrupted leaves its blocks behind
        left = d / f'world-interrupted-{time.time():.0f}'; (d / 'world').rename(left); print(f'  moved the world of an interrupted run to {left.name}')
    log = d / f'{re.sub("[^A-Za-z0-9.=-]", "_", variant)}-{n}.log'; t = time.time()
    with open(log, 'w') as f:
        try: subprocess.run(cmd, cwd=d, stdout=f, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, timeout=300)
        except subprocess.TimeoutExpired: pass
    if not res.exists(): sys.exit(f'no result, see {log}')
    text = res.read_text(); times, hashes = {}, {}
    if 'FAILED' in text: sys.exit(f'failed, see {log}')
    for m in re.finditer(r'^([^:\n]*): mspt avg=([\d.]+)', text, re.M): times.setdefault(m[1].split(' ')[0], []).append(float(m[2]))
    for m in re.finditer(r'^([^:\n]*): items=(\d+) .*? hash=(\w+) .*? history=(\w+)', text, re.M): hashes.setdefault(m[1].split(' ')[0], set()).add((m[3], m[4]))
    for m in re.finditer(r'overlapping=(\d+) off primary=(\d+)', text):
        if m[1] != '0' or m[2] != '0': sys.exit(f'events overlapped, see {log}')
    print(f'  {variant} #{n}: {time.time() - t:.0f} s  ' + '  '.join(f'{k} {statistics.mean(v[1:] or v):.2f}' for k, v in times.items()), flush=True)
    return {k: statistics.mean(v[1:] or v) for k, v in times.items()}, hashes

def main():
    if sys.argv[1:2] == ['save'] and len(sys.argv) == 3:
        (HOME / 'jars').mkdir(parents=True, exist_ok=True); shutil.copy(BUILT, HOME / 'jars' / f'{sys.argv[2]}.jar'); return
    if sys.argv[1:2] != ['run']: sys.exit(__doc__)
    q = argparse.ArgumentParser(); q.add_argument('variants', nargs='+'); q.add_argument('-s', dest='scenario', default='blocks', choices=['blocks', 'kite', 'skript', 'mobs']); q.add_argument('-p', dest='phases', default='')
    q.add_argument('-n', dest='servers', type=int, default=2); q.add_argument('-r', dest='rounds', type=int, default=3); q.add_argument('-J', dest='java', action='append', default=[]); a = q.parse_args(sys.argv[2:])
    t = time.time(); got = {v: [] for v in a.variants}; hashes = {}
    for n in range(1, a.servers + 1):
        for v in (a.variants if n % 2 else a.variants[::-1]):  # so that a slowly changing machine affects all the same
            r, h = start(v, a, n); got[v].append(r)
            for k, s in h.items(): hashes.setdefault(k, set()).update(s)
    first = a.variants[0]; print(f'\nms per tick, mean of {a.servers} servers; change against {first} with the range of single pairs')
    for k in got[first][0]:
        line = f'{k:10}'
        for v in a.variants:
            x = [r[k] for r in got[v]]; line += f' | {v} {statistics.mean(x):.2f}'
            if v != first:
                c = sorted((y / z[k] - 1) * 100 for y, z in zip(x, got[first])); mean = statistics.mean(c)
                line += f' {mean:+.1f}% ({c[0]:+.1f} to {c[-1]:+.1f})' + ('' if c[0] * c[-1] > 0 else ' unclear')
        print(line + ('' if len(hashes.get(k, ())) < 2 else '   RESULTS DIFFER'))
    print((f'results equal: {all(len(s) == 1 for s in hashes.values())} {({k: sorted(s)[0][0] for k, s in hashes.items()})}' if hashes else 'results not compared, mobs move at random') + f'; took {time.time() - t:.0f} s')
main()
