#!/usr/bin/env python3
"""서버 jar의 성능을 재고 비교합니다.

  foldbench.py run paper.jar foldpaper.jar --eula    서버마다 같은 부하를 주고 틱 시간을 비교
  foldbench.py report a.json b.json                  플러그인이 남긴 결과 파일들로 보고서 만들기
  foldbench.py plugin paper.jar                      운영 서버에 넣을 FoldBench.jar 만들기

자세한 설명: tools/foldbench/README.md
"""
import argparse, datetime, hashlib, html, json, os, pathlib, re, shutil, socket, statistics, subprocess, sys, time, unicodedata, zipfile

HERE = pathlib.Path(__file__).resolve().parent
WORK = HERE / 'work'
PLUGIN = HERE / 'FoldBench.jar'
LOADS = ['hoppers', 'redstone', 'pistons', 'water', 'crops', 'villagers', 'mobs', 'crowd']
MAX_SERVERS = 6
PROPERTIES = """server-ip=127.0.0.1
online-mode=false
level-type=minecraft\\:flat
generate-structures=false
spawn-monsters=false
view-distance=4
simulation-distance=4
pause-when-empty-seconds=-1
max-tick-time=-1
"""


def fail(message):
    sys.exit(f'오류: {message}')


def find_java(given):
    name = 'java.exe' if os.name == 'nt' else 'java'
    homes = [HERE.parent.parent / '.tools/jdk25/Contents/Home', *([pathlib.Path(os.environ['JAVA_HOME'])] if os.environ.get('JAVA_HOME') else [])]
    found = given or next((str(home / 'bin' / name) for home in homes if (home / 'bin' / name).exists()), None) or shutil.which('java')
    if not found:
        fail('Java를 찾지 못했습니다. Java 25를 설치하거나 --java로 위치를 알려 주세요.')
    try:
        text = subprocess.run([found, '-version'], capture_output=True, text=True).stderr
    except OSError as ex:
        fail(f'{found}를 실행하지 못했습니다: {ex}')
    version = re.search(r'version "(\d+)', text)
    if not version or int(version[1]) < 25:
        fail(f'Java 25 이상이 필요합니다. 지금 것: {found} ({version[1] if version else "알 수 없음"})')
    return pathlib.Path(found)


def prepare(jar, java):
    """Unpacks the server into a folder of its own, which is kept so that it starts faster the next time."""
    digest = hashlib.sha256(jar.read_bytes()).hexdigest()[:12]
    folder = WORK / 'servers' / digest
    folder.mkdir(parents=True, exist_ok=True)
    if not (folder / 'libraries').exists():
        print(f'{jar.name}: 처음 쓰는 서버라 파일을 준비합니다 (원본 서버를 내려받을 수 있음)', flush=True)
        done = subprocess.run([java, '-Dpaperclip.patchonly=true', '-jar', jar], cwd=folder, capture_output=True, text=True)
        if done.returncode or not (folder / 'libraries').exists():
            fail(f'{jar.name}을 준비하지 못했습니다. Paper 계열 서버의 jar인지 확인하세요.\n{(done.stdout + done.stderr)[-1500:]}')
    (folder / 'server.properties').write_text(PROPERTIES)
    (folder / 'plugins/bStats').mkdir(parents=True, exist_ok=True)
    (folder / 'plugins/bStats/config.yml').write_text('enabled: false\n')
    return folder


def build_plugin(java, server):
    """Compiled on the first use and after a change of the sources."""
    sources = sorted((HERE / 'plugin/src').rglob('*.*'))
    if PLUGIN.exists() and PLUGIN.stat().st_mtime > max(f.stat().st_mtime for f in sources):
        return
    javac = java.with_name(java.name.replace('java', 'javac'))
    if not javac.exists():
        javac = pathlib.Path(shutil.which('javac') or fail('플러그인을 만들려면 javac가 있는 JDK 25가 필요합니다.'))
    out = WORK / 'classes'
    shutil.rmtree(out, ignore_errors=True)
    out.mkdir(parents=True)
    libraries = os.pathsep.join(str(f) for f in (server / 'libraries').rglob('*.jar'))
    done = subprocess.run([javac, '-nowarn', '-proc:none', '-encoding', 'UTF-8', '--release', '25', '-cp', libraries, '-d', out, *(f for f in sources if f.suffix == '.java')], capture_output=True, text=True)
    if done.returncode:
        fail(f'플러그인을 만들지 못했습니다.\n{done.stderr[-3000:]}')
    with zipfile.ZipFile(PLUGIN, 'w', zipfile.ZIP_DEFLATED) as z:
        z.write(HERE / 'plugin/src/plugin.yml', 'plugin.yml')
        for f in sorted(out.rglob('*.class')):
            z.write(f, f.relative_to(out).as_posix())


def free_port():
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


def measure(a, java, jar, folder, results, name, number):
    shutil.copy(PLUGIN, folder / 'plugins')
    (folder / 'eula.txt').write_text('eula=true\n')  # only after --eula
    file, log = results / f'{name}-{number}.json', results / f'{name}-{number}.log'
    command = [java, f'-Xms{a.memory}', f'-Xmx{a.memory}', *a.jvm, f'-Dfoldbench.auto={",".join(a.only or LOADS)}', f'-Dfoldbench.ticks={a.ticks}',
               f'-Dfoldbench.capacity={str(a.capacity).lower()}', f'-Dfoldbench.out={file}', '-jar', jar, '--nogui', '--port', str(free_port())]
    began = time.time()
    limit = 300 + len(a.only or LOADS) * (a.ticks + 400) * 0.2 + (1200 if a.capacity else 0)
    with open(log, 'w') as f:
        try:
            subprocess.run(command, cwd=folder, stdout=f, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, timeout=limit)
        except subprocess.TimeoutExpired:
            fail(f'{name}이 {limit:.0f}초 안에 끝나지 않았습니다. 기록: {log}')
    if not file.exists():
        fail(f'{name}이 결과를 남기지 않았습니다. 기록: {log}\n{log.read_text(errors="replace")[-1500:]}')
    print(f'  {name} {number}회차 끝 ({time.time() - began:.0f}초)', flush=True)
    return json.loads(file.read_text())


# ---- comparing

def combine(runs):
    """{name: [result of each run]} -> rows for the table and the chart"""
    names, rows = list(runs), {}
    for name, all_runs in runs.items():
        for run in all_runs:
            for r in run['results']:
                rows.setdefault(r['id'], {'label': r['label'], 'runs': {}})['runs'].setdefault(name, []).append(r)
    ret = []
    for id_, row in rows.items():
        first = row['runs'].get(names[0])
        cells = {}
        for name, rs in row['runs'].items():
            mean = lambda key: statistics.mean(r[key] for r in rs)
            cell = cells[name] = {key: mean(key) for key in ('avg', 'median', 'p95', 'max', 'tps')}
            cell['all'] = [r['avg'] for r in rs]
            if name != names[0] and first and cell['avg'] > 0:
                cell['ratio'] = statistics.mean(r['avg'] for r in first) / cell['avg']
                before = [r['avg'] for r in first]
                cell['clear'] = len(rs) > 1 and len(before) > 1 and (max(cell['all']) < min(before) or min(cell['all']) > max(before))
        hashes = {r['blocks'] for rs in row['runs'].values() for r in rs if 'blocks' in r}
        ret.append({'id': id_, 'label': row['label'], 'cells': cells, 'same': None if not hashes or sum(map(len, row['runs'].values())) < 2 else len(hashes) == 1})
    return names, ret


def capacities(runs):
    ret = {}
    for name, all_runs in runs.items():
        found = [run['capacity'] for run in all_runs if 'capacity' in run]
        if found:
            ret[name] = (statistics.mean(c['mobs'] for c in found), all(c['reached'] for c in found))
            if any(c['memory'] for c in found):
                print(f'\n{name}: 렉이 생기기 전에 메모리가 부족해졌습니다. --memory를 늘리면 끝까지 잴 수 있습니다.')
    return ret


def width(text):
    return sum(2 if unicodedata.east_asian_width(c) in 'WF' else 1 for c in text)


def ms(value):
    return f'{value:.2f}' if value < 9.995 else f'{value:.1f}'


def ratio_text(cell):
    if 'ratio' not in cell:
        return ''
    r = cell['ratio']
    return f'{r:.2f}배 빠름' if r >= 1.005 else f'{1 / r:.2f}배 느림' if r <= 0.995 else '같음'


def show(names, rows, capacity, paused):
    table = [['항목 (틱당 평균 ms)', *names]]
    for row in rows:
        line = [row['label']]
        for name in names:
            cell = row['cells'].get(name)
            line.append('-' if not cell else ms(cell['avg']) + (f' ({ratio_text(cell)})' if 'ratio' in cell else ''))
        table.append(line)
    if capacity:
        table.append(['렉 없이 버티는 몹 수', *((f'{capacity[n][0]:,.0f}' + ('' if capacity[n][1] else ' 이상')) if n in capacity else '-' for n in names)])
    widths = [max(width(line[i]) for line in table) for i in range(len(table[0]))]
    print()
    for i, line in enumerate(table):
        print('  '.join(cell + ' ' * (w - width(cell)) for cell, w in zip(line, widths)).rstrip())
        if i == 0:
            print('  '.join('-' * w for w in widths))
    print()
    for note in notes(names, rows, paused):
        print('*', note)


def notes(names, rows, paused):
    ret = ['틱당 50ms를 넘으면 서버가 느려집니다(20 TPS 미만). 숫자가 작을수록 좋습니다.']
    if paused is False:
        ret.append('틱 사이에 쉬지 않고 연달아 실행해 쟀습니다. 평소 속도로 도는 서버의 값과 다를 수 있으니 서버끼리 비교하는 데 쓰세요.')
    elif paused is None:
        ret.append('경고: 스크립트로 잰 결과와 플러그인 명령으로 잰 결과가 섞여 있어 서로 비교할 수 없습니다.')
    counts = {len(c['all']) for row in rows for c in row['cells'].values()}
    if len(names) > 1:
        ret.append(f'배수는 {names[0]} 기준입니다.')
        if counts and min(counts) < 2:
            ret.append('한 번만 잰 값은 우연히 달라질 수 있습니다. 작은 차이를 보려면 --rounds 3 이상으로 재세요.')
        else:
            unclear = [f'{row["label"]} ({name})' for row in rows for name, c in row['cells'].items() if c.get('clear') is False]
            if unclear:
                ret.append('회차끼리 값이 겹쳐 차이가 확실하지 않은 항목: ' + '; '.join(unclear))
    different = [row['label'] for row in rows if row['same'] is False]
    if different:
        ret.append('경고: 서버마다 블록 결과가 다릅니다: ' + ', '.join(different) + '. 마인크래프트 버전이나 서버 설정이 다르면 그럴 수 있습니다.')
    elif any(row['same'] for row in rows):
        ret.append('블록 결과(호퍼, 레드스톤, 피스톤, 물 중 잰 항목)는 모든 측정에서 같습니다.')
    return ret


CSS = """
:root{color-scheme:light;--page:#f9f9f9;--surface:#fff;--ink:#191919;--muted:#666;--grid:#e7e7e7;--base:#c2c2c2;--s1:#257de0;--s2:#f47230;--s3:#00b894;--s4:#f2a600;--s5:#ee7fac;--s6:#008a17}
@media(prefers-color-scheme:dark){:root{color-scheme:dark;--page:#0b0b0b;--surface:#191919;--ink:#efefef;--muted:#9c9c9c;--grid:#303030;--base:#474747;--s1:#338ced;--s2:#e76624;--s3:#00a888;--s4:#d28e05;--s5:#e24d8b;--s6:#0aac23}}
*{box-sizing:border-box}body{margin:0;background:var(--page);color:var(--ink);font:15px/1.6 system-ui,-apple-system,"Apple SD Gothic Neo","Malgun Gothic","Noto Sans KR",sans-serif}
main{max-width:960px;margin:0 auto;padding:32px 16px}h1{font-size:24px;margin:0 0 4px}h2{font-size:17px;margin:0 0 12px}p{margin:0;color:var(--muted)}
section{background:var(--surface);border-radius:10px;padding:20px;margin-top:20px}.legend{display:flex;flex-wrap:wrap;gap:4px 18px;margin-bottom:16px;color:var(--muted)}
.legend i{display:inline-block;width:12px;height:12px;border-radius:2px;margin-right:6px;vertical-align:-1px}
.row{display:grid;grid-template-columns:220px 1fr;gap:12px;align-items:center;padding:8px 0}.plot{position:relative;padding-right:56px}
.track{position:relative}.bar{position:relative;height:18px;margin-bottom:2px;border-radius:0 4px 4px 0;min-width:2px}.bar:hover,.bar:focus{filter:brightness(1.12);outline:2px solid var(--ink);outline-offset:1px}
.bar b{position:absolute;left:100%;top:0;margin-left:6px;line-height:18px;font-size:13px;font-weight:500;white-space:nowrap;color:var(--ink);font-variant-numeric:tabular-nums}
.bar span{display:none;position:absolute;z-index:2;left:0;top:24px;background:var(--surface);color:var(--muted);border:1px solid var(--base);border-radius:6px;padding:8px 10px;font-size:13px;line-height:1.5;white-space:pre}
.bar:hover span,.bar:focus span{display:block}.bar span strong{color:var(--ink)}
.scroll{overflow-x:auto}table{border-collapse:collapse;width:100%;font-size:14px}th,td{text-align:right;padding:7px 10px;border-bottom:1px solid var(--grid);font-variant-numeric:tabular-nums;white-space:nowrap}
th:first-child,td:first-child{text-align:left}th{color:var(--muted);font-weight:500}ul{margin:0;padding-left:20px}
@media(max-width:640px){.row{grid-template-columns:1fr;gap:4px}}
"""


def chart(title, names, rows, unit):
    """rows: [(label, {name: (value, text, details)})]"""
    top = max(v[0] for _, cells in rows for v in cells.values()) or 1
    e = html.escape
    out = [f'<section><h2>{e(title)}</h2>']
    if len(names) > 1:
        out.append('<div class="legend">' + ''.join(f'<span><i style="background:var(--s{i + 1})"></i>{e(n)}</span>' for i, n in enumerate(names)) + '</div>')
    for label, cells in rows:
        bars = ''.join(f'<div class="bar" tabindex="0" aria-label="{e(f"{label}, {n}: {cells[n][1]}{unit}")}" style="width:{cells[n][0] / top * 100:.2f}%;background:var(--s{i + 1})"><b>{e(cells[n][1])}</b>'
                       f'<span><strong>{e(cells[n][1] + unit)}</strong> {e(n)}{e(cells[n][2])}</span></div>' for i, n in enumerate(names) if n in cells)
        out.append(f'<div class="row"><div>{e(label)}</div><div class="plot"><div class="track">{bars}</div></div></div>')
    return ''.join(out) + '</section>'


def write_report(path, names, rows, capacity, runs, paused):
    e = html.escape
    parts = [f'<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>서버 성능 측정</title><style>{CSS}</style></head><body><main>',
             f'<h1>서버 성능 측정</h1><p>{datetime.datetime.now():%Y-%m-%d %H:%M}</p>']
    if rows:
        parts.append(chart('틱당 평균 시간 (ms, 짧을수록 좋음)', names, [(row['label'], {n: (c['avg'], ms(c['avg']), f'\n중앙값 {ms(c["median"])}ms, 느린 5% {ms(c["p95"])}ms\nTPS {c["tps"]:.1f}' + (f'\n{ratio_text(c)}' if 'ratio' in c else ''))
                           for n, c in row['cells'].items()}) for row in rows], 'ms'))
    if capacity:
        parts.append(chart('렉 없이 버티는 몹 수 (많을수록 좋음)', names, [('여러 종류의 몹', {n: (v, f'{v:,.0f}' + ('' if reached else ' 이상'), '\n틱당 평균 50ms가 되는 수') for n, (v, reached) in capacity.items()})], '마리'))
    if rows:
        parts.append('<section><h2>모든 값</h2><div class="scroll"><table><tr><th>항목</th><th>서버</th><th>평균</th><th>중앙값</th><th>느린 5%</th><th>최대</th><th>TPS</th><th>비교</th></tr>')
        for row in rows:
            for n, c in row['cells'].items():
                parts.append(f'<tr><td>{e(row["label"])}</td><td>{e(n)}</td>' + ''.join(f'<td>{ms(c[k])}</td>' for k in ('avg', 'median', 'p95', 'max', 'tps')) + f'<td>{e(ratio_text(c)) or "-"}</td></tr>')
        parts.append('</table></div></section>')
    parts.append('<section><h2>읽는 법</h2><ul>' + ''.join(f'<li>{e(n)}</li>' for n in notes(names, rows, paused)) + '</ul></section><section><h2>측정한 서버</h2><div class="scroll"><table><tr><th>이름</th><th>버전</th><th>Java</th><th>메모리</th><th>코어</th><th>환경</th><th>횟수</th></tr>')
    for n, all_runs in runs.items():
        s = all_runs[0]['server']
        parts.append(f'<tr><td>{e(n)}</td><td>{e(s["version"])}</td><td>{e(s["java"])}</td><td>{s["heapMb"]:,}MB</td><td>{s["cpus"]}</td><td>{e(s["os"])}</td><td>{len(all_runs)}</td></tr>')
    parts.append('</table></div></section></main></body></html>')
    path.write_text(''.join(parts), encoding='utf-8')


def finish(runs, report):
    names, rows = combine(runs)
    capacity = capacities(runs)
    kinds = {bool(run.get('withoutPause')) for all_runs in runs.values() for run in all_runs}
    paused = None if len(kinds) > 1 else kinds == {False}
    show(names, rows, capacity, paused)
    write_report(report, names, rows, capacity, runs, paused)
    print(f'\n보고서: {report}')


def unique_names(files, given):
    names = given or [f.stem for f in files]
    if len(names) != len(files):
        fail(f'이름은 파일 수({len(files)})만큼 적어 주세요.')
    names = [re.sub(r'[^\w.+-]', '_', n) for n in names]
    if len(set(names)) != len(names):
        names = [f'{i}-{n}' for i, n in enumerate(names, 1)]
    if len(names) > MAX_SERVERS:
        fail(f'한 번에 {MAX_SERVERS}개까지 비교할 수 있습니다.')
    return names


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest='action', required=True)
    run = sub.add_parser('run', help='서버 jar를 실행해 측정')
    run.add_argument('jars', nargs='+', type=pathlib.Path)
    run.add_argument('--eula', action='store_true', help='마인크래프트 EULA(https://aka.ms/MinecraftEULA)에 동의함')
    run.add_argument('--names', nargs='+', help='표에 쓸 이름 (jar 순서대로)')
    run.add_argument('--only', nargs='+', choices=LOADS, help='이 항목만 측정')
    run.add_argument('--capacity', action='store_true', help='렉 없이 버티는 몹 수도 측정 (서버마다 몇 분 더)')
    run.add_argument('--ticks', type=int, default=400, help='항목마다 재는 틱 수 (기본 400)')
    run.add_argument('--rounds', type=int, default=1, help='서버마다 처음부터 다시 재는 횟수 (기본 1)')
    run.add_argument('--memory', help='서버 메모리 (기본 4G, --capacity면 6G)')
    run.add_argument('--jvm', action='append', default=[], help='더할 JVM 옵션. 예: --jvm=-XX:+UseZGC')
    run.add_argument('--java', help='java 실행 파일 위치')
    rep = sub.add_parser('report', help='결과 파일로 보고서 만들기')
    rep.add_argument('files', nargs='+', type=pathlib.Path)
    rep.add_argument('--names', nargs='+')
    rep.add_argument('-o', '--output', type=pathlib.Path, default=pathlib.Path('foldbench-report.html'))
    plug = sub.add_parser('plugin', help='FoldBench.jar만 만들기')
    plug.add_argument('jar', type=pathlib.Path, help='Paper 또는 Foldpaper 서버 jar')
    plug.add_argument('--java')
    a = p.parse_args()

    for f in a.jars if a.action == 'run' else a.files if a.action == 'report' else [a.jar]:
        if not f.is_file():
            fail(f'파일이 없습니다: {f}')
    if a.action == 'report':
        names = unique_names(a.files, a.names)
        try:
            runs = {n: [json.loads(f.read_text())] for n, f in zip(names, a.files)}
            finish(runs, a.output.resolve())
        except (json.JSONDecodeError, KeyError) as ex:
            fail(f'FoldBench 결과 파일이 아닙니다: {ex!r}')
        return
    java = find_java(a.java)
    if a.action == 'plugin':
        build_plugin(java, prepare(a.jar.resolve(), java))
        print(f'{PLUGIN}\n이 파일을 서버의 plugins 폴더에 넣고 다시 시작한 뒤 /foldbench 를 입력하세요.')
        return
    if not a.eula:
        fail('서버를 실행하려면 마인크래프트 EULA에 동의해야 합니다. https://aka.ms/MinecraftEULA 를 읽고 동의하면 --eula 를 붙이세요.')
    if a.ticks < 100 or a.rounds < 1:
        fail('--ticks는 100 이상, --rounds는 1 이상이어야 합니다.')
    a.memory = a.memory or ('6G' if a.capacity else '4G')
    jars = [j.resolve() for j in a.jars]
    names = unique_names(jars, a.names)
    folders = [prepare(j, java) for j in jars]
    build_plugin(java, folders[0])
    results = WORK / 'results' / f'{datetime.datetime.now():%Y-%m-%d_%H-%M-%S}'
    results.mkdir(parents=True)
    each = 25 + len(a.only or LOADS) * (a.ticks + 400) * 0.006 + (90 if a.capacity else 0)
    print(f'서버 {len(jars)}개를 {a.rounds}번씩 측정합니다. 약 {max(1, round(each * len(jars) * a.rounds / 60))}분 걸립니다. 그동안 다른 무거운 작업은 피하세요.', flush=True)
    runs = {n: [] for n in names}
    for number in range(1, a.rounds + 1):
        order = list(zip(names, jars, folders))
        for name, jar, folder in order if number % 2 else order[::-1]:  # a machine which slowly gets warm affects all the same
            runs[name].append(measure(a, java, jar, folder, results, name, number))
    finish(runs, results / 'report.html')


if __name__ == '__main__':
    try:
        main()
    except KeyboardInterrupt:
        sys.exit('\n중단했습니다.')
