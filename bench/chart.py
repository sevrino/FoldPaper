"""Draws docs/performance-{speedup,capacity,mobs,blocks,folia,folia-capacity,skript,kite,kite-folia}-{light,dark}.svg and -ms versions of the last ones with the time per tick from bench/results and prints the numbers. Usage: python3 bench/chart.py"""
import glob, os, re, statistics
root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MOBS = [('주민 2,000마리', '4개 월드에 분산', '', 'spread'), ('주민 2,000마리', '한 월드의 떨어진 4개 지역', 'single-', 'spread'),
        ('여러 종류의 몹', '한 월드의 4개 지역', 'single-', 'mixed mobs without'), ('주민 2,000마리', '한곳에 밀집', 'single-', 'dense')]
BLOCKS = [('호퍼', '16,384개', 'blocks-', 'hoppers'), ('레드스톤 회로', '2,304개', 'blocks-', 'redstone clocks'), ('피스톤', '2,304개', 'blocks-', 'pistons'),
          ('물 흐름', '256곳', 'blocks-', 'water'), ('작물 성장', '무작위 틱', 'blocks-', 'random ticks')]
def values(pattern, phase, stat='avg'):
    return [float(re.search(stat + r'=([\d.]+)', line)[1]) for f in sorted(glob.glob(f'{root}/bench/results/{pattern}-[12].txt'))
            for line in open(f) if line.startswith(phase) and 'mspt' in line]
def load(rows):
    ret = []
    for a, b, p, k in rows:
        old, new, off = (values(f'{p}final-{label}', k) for label in ('original', 'all', 'off'))
        assert len(old) == len(new) == 2, (a, b, old, new)
        ret.append((a, b, statistics.mean(old), statistics.mean(new)))
        show = lambda v: f'{statistics.mean(v):.1f} ({", ".join(f"{x:.1f}" for x in v)})' if v else '-'
        print(f'{a}, {b} | {show(old)} | {show(new)} | {show(off)} | {ret[-1][2] / ret[-1][3]:.2f}x')
    return ret
THEMES = {'light': dict(bg='#ffffff', ink='#191919', muted='#666666', grid='#e7e7e7', base='#c2c2c2', new='#257de0', old='#f47230', folia='#00b894'),
          'dark': dict(bg='#191919', ink='#efefef', muted='#9c9c9c', grid='#303030', base='#474747', new='#338ced', old='#e76624', folia='#00a888')}
W, X0, X1, TOP, ROW, BAR = 760, 215, 690, 112, 66, 18
def draw(file, title, data, note):
    H = TOP + ROW * len(data) + 62
    top = max(max(old, new) for _, _, old, new in data) * 1.12
    step = 10 if top > 25 else 5
    x = lambda v: X0 + (X1 - X0) * v / top
    def bar(y, v, color):
        return f'<path d="M{X0} {y}H{x(v)-4:.1f}a4 4 0 0 1 4 4v{BAR-8}a4 4 0 0 1 -4 4H{X0}z" fill="{color}"/>'
    for name, t in THEMES.items():
        o = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}" role="img" aria-labelledby="t d" font-family="system-ui,-apple-system,\'Apple SD Gothic Neo\',\'Malgun Gothic\',\'Noto Sans KR\',sans-serif" font-size="13">',
             f'<title id="t">{title}</title>', '<desc id="d">' + '; '.join(f'{a} {b}: 원본 {o1:.1f}ms, Foldpaper {n1:.1f}ms' for a, b, o1, n1 in data) + '</desc>',
             f'<rect width="{W}" height="{H}" fill="{t["bg"]}"/>',
             f'<text x="24" y="34" font-size="17" font-weight="600" fill="{t["ink"]}">{title} (ms, 낮을수록 좋음)</text>']
        for lx, c, s in ((24, t['old'], '원본 Paper'), (124, t['new'], 'Foldpaper')):
            o.append(f'<rect x="{lx}" y="55" width="12" height="12" rx="2" fill="{c}"/><text x="{lx+18}" y="66" fill="{t["muted"]}">{s}</text>')
        bottom = TOP + ROW * len(data) - 8
        for v in range(0, int(top) + 1, step):
            o.append(f'<path d="M{x(v):.1f} {TOP-14}V{bottom}" stroke="{t["base"] if v == 0 else t["grid"]}"/><text x="{x(v):.1f}" y="{bottom+18}" text-anchor="middle" font-size="12" fill="{t["muted"]}">{v}</text>')
        for i, (a, b, old, new) in enumerate(data):
            y = TOP + ROW * i
            o.append(f'<text x="{X0-12}" y="{y+15}" text-anchor="end" fill="{t["ink"]}">{a}</text><text x="{X0-12}" y="{y+33}" text-anchor="end" font-size="12" fill="{t["muted"]}">{b}</text>')
            for yy, v, c, w, extra in ((y, old, t['old'], 400, ''), (y + BAR + 2, new, t['new'], 600, f'<tspan font-weight="400" fill="{t["muted"]}" dx="8">{old/new:.1f}배 빠름</tspan>')):
                o.append(bar(yy, v, c) + f'<text x="{x(v)+8:.1f}" y="{yy+13.5}" font-weight="{w}" fill="{t["ink"]}" stroke="{t["bg"]}" stroke-width="4" paint-order="stroke">{v:.1f}{extra}</text>')
        o.append(f'<text x="24" y="{H-14}" font-size="12" fill="{t["muted"]}">{note}</text></svg>')
        open(f'{root}/docs/performance-{file}-{name}.svg', 'w').write('\n'.join(o))
def head(title, w, h, t, desc):
    return [f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" viewBox="0 0 {w} {h}" role="img" aria-labelledby="t d" font-family="system-ui,-apple-system,\'Apple SD Gothic Neo\',\'Malgun Gothic\',\'Noto Sans KR\',sans-serif" font-size="13">',
            f'<title id="t">{title}</title><desc id="d">{desc}</desc><rect width="{w}" height="{h}" fill="{t["bg"]}"/>',
            f'<text x="24" y="34" font-size="17" font-weight="600" fill="{t["ink"]}">{title}</text>']
def speedup(groups):
    """one bar per item, how many times as fast as the original"""
    rows = sum(len(d) for _, d in groups)
    H = 76 + 32 * rows + 34 * len(groups) + 46
    top = max(o / n for _, d in groups for _, _, o, n in d) * 1.12
    left = 290
    x = lambda v: left + (X1 - left) * v / top
    for name, t in THEMES.items():
        o = head('항목별 성능 향상 (원본 Paper = 1배)', W, H, t, '; '.join(f'{a} {b}: {old/new:.1f}배' for _, d in groups for a, b, old, new in d))
        y, bars = 62, []
        for title, data in groups:
            bars.append(f'<text x="24" y="{y+20}" font-weight="600" fill="{t["ink"]}">{title}</text>'); y += 34
            for a, b, old, new in data:
                r = old / new
                bars.append(f'<text x="{left-12}" y="{y+14}" text-anchor="end" fill="{t["ink"]}">{a} <tspan font-size="12" fill="{t["muted"]}">{b}</tspan></text>'
                            f'<path d="M{left} {y}H{x(r)-4:.1f}a4 4 0 0 1 4 4v{BAR-8}a4 4 0 0 1 -4 4H{left}z" fill="{t["new"]}"/>'
                            f'<text x="{x(r)+8:.1f}" y="{y+13.5}" font-weight="600" fill="{t["ink"]}">{r:.1f}배</text>'); y += 32
        o.append(f'<path d="M{left} 66V{y-6}" stroke="{t["base"]}"/>'); o += bars
        o.append(f'<path d="M{x(1):.1f} 66V{y-6}" stroke="{t["ink"]}" stroke-dasharray="4 3"/><text x="{x(1):.1f}" y="{y+10}" text-anchor="middle" font-size="12" fill="{t["muted"]}">원본 (1배)</text>')
        o.append(f'<text x="24" y="{H-12}" font-size="12" fill="{t["muted"]}">평균 틱 시간 기준. 설정마다 2회 평균, 플레이어 없이 측정.</text></svg>')
        open(f'{root}/docs/performance-speedup-{name}.svg', 'w').write('\n'.join(o))
def capacity():
    """tick time against the number of mobs, up to the 50 ms after which the server lags"""
    series, limits = {}, {}
    for label in ('original', 'all'):
        points, limits[label] = {}, []
        for f in sorted(glob.glob(f'{root}/bench/results/capacity-final-{label}-[0-9].txt')):
            text = open(f).read()
            for n, v in re.findall(r'players=(\d+) .*avg=([\d.]+)', text): points.setdefault(int(n), []).append(float(v))
            limits[label] += [int(v) for v in re.findall(r'limit=(\d+)', text)]
        runs = len(limits[label]); assert runs, label
        series[label] = sorted((n, statistics.mean(v)) for n, v in points.items() if len(v) == runs)
    print('capacity', series, limits)
    H, L, B, T = 400, 70, 330, 90
    xmax = max(n for s in series.values() for n, _ in s); ymax = max(60, max(v for s in series.values() for _, v in s) * 1.08)
    x = lambda n: L + (X1 - 60 - L) * n / xmax
    y = lambda v: B - (B - T) * v / ymax
    lim = {k: statistics.mean(v) for k, v in limits.items()}
    for name, t in THEMES.items():
        o = head('플레이어 1명당 몹 100마리일 때 평균 틱 시간 (ms)', W, H, t, f'50ms를 넘는 지점: 원본 약 {lim["original"]:.0f}명분, Foldpaper 약 {lim["all"]:.0f}명분')
        for lx, c, s in ((24, t['old'], '원본 Paper'), (124, t['new'], 'Foldpaper')):
            o.append(f'<rect x="{lx}" y="52" width="12" height="12" rx="2" fill="{c}"/><text x="{lx+18}" y="63" fill="{t["muted"]}">{s}</text>')
        for v in range(0, int(ymax) + 1, 10):
            o.append(f'<path d="M{L} {y(v):.1f}H{X1}" stroke="{t["base"] if v == 0 else t["grid"]}"/><text x="{L-8}" y="{y(v)+4:.1f}" text-anchor="end" font-size="12" fill="{t["muted"]}">{v}</text>')
        for n in range(0, xmax + 1, 20 if xmax <= 160 else 40):
            o.append(f'<text x="{x(n):.1f}" y="{B+20}" text-anchor="middle" font-size="12" fill="{t["muted"]}">{n}명분</text>')
        o.append(f'<path d="M{L} {y(50):.1f}H{X1}" stroke="{t["ink"]}" stroke-dasharray="5 4"/><text x="{L+8}" y="{y(50)-7:.1f}" font-size="12" fill="{t["ink"]}">50ms: 이 선을 넘으면 렉</text>')
        for label, c in (('original', t['old']), ('all', t['new'])):
            s = series[label]
            o.append('<path d="M' + 'L'.join(f'{x(n):.1f} {y(v):.1f}' for n, v in s) + f'" fill="none" stroke="{c}" stroke-width="2" stroke-linejoin="round"/>')
            o += [f'<circle cx="{x(n):.1f}" cy="{y(v):.1f}" r="4" fill="{c}" stroke="{t["bg"]}" stroke-width="2"/>' for n, v in s]
            o.append(f'<text x="{x(s[-1][0])+10:.1f}" y="{y(s[-1][1])+4:.1f}" font-size="12" fill="{t["ink"]}">{s[-1][1]:.0f}</text>')
        o.append(f'<text x="24" y="{H-14}" font-size="12" fill="{t["muted"]}">실제 접속 없이 몹만 배치. 묶음끼리 384블록 떨어져 있고 모든 몹이 항상 활동. 원본 1회, Foldpaper 3회 측정.</text></svg>')
        open(f'{root}/docs/performance-capacity-{name}.svg', 'w').write('\n'.join(o))
SERVERS = [('base', '원본 Paper', 'old'), ('mt', 'Foldpaper', 'new'), ('folia', '폴리아', 'folia')]
def ratios(vs):
    """how many times as fast as the original the others are, from the time per tick of each"""
    return [vs[0] / v for v in vs[1:]]
def original(x, y1, y2, t):
    """the line which the original would reach"""
    return (f'<path d="M{x(1):.1f} {y1}V{y2}" stroke="{t["ink"]}" stroke-dasharray="4 3"/>'
            f'<text x="{x(1):.1f}" y="{y2+15}" text-anchor="middle" font-size="12" fill="{t["muted"]}">원본 (1배)</text>')
def three(file, title, rows, unit, digits, note, servers=SERVERS, best=max):
    """one group per row with a bar for each server; the best of each group is bold. Without the original, the values are ratios to it"""
    bar, group = 16, 18 * len(servers) + 18; relative = len(servers) < len(SERVERS)
    H = TOP + group * len(rows) + (46 if relative else 30)
    top = max(v for _, _, vs in rows for v in vs) * 1.12
    x = lambda v: X0 + (X1 - X0) * v / top
    show = lambda v: f'{v + 1e-9:.{digits}f}{unit}'  # rounds 7.35 up
    for name, t in THEMES.items():
        o = head(title, W, H, t, '; '.join(f'{a} {b}: ' + ', '.join(f'{s} {show(v)}' for (_, s, _), v in zip(servers, vs)) for a, b, vs in rows))
        for lx, (_, s, c) in zip((24, 124, 222), servers):
            o.append(f'<rect x="{lx}" y="55" width="12" height="12" rx="2" fill="{t[c]}"/><text x="{lx+18}" y="66" fill="{t["muted"]}">{s}</text>')
        o.append(f'<path d="M{X0} {TOP-14}V{TOP + group * len(rows) - 12}" stroke="{t["base"]}"/>')
        for i, (a, b, vs) in enumerate(rows):
            y = TOP - 6 + group * i
            o.append(f'<text x="{X0-12}" y="{y+9*len(servers)-5}" text-anchor="end" fill="{t["ink"]}">{a}</text><text x="{X0-12}" y="{y+9*len(servers)+13}" text-anchor="end" font-size="12" fill="{t["muted"]}">{b}</text>')
            for k, v in enumerate(vs):
                yy = y + 18 * k
                o.append(f'<path d="M{X0} {yy}H{x(v)-4:.1f}a4 4 0 0 1 4 4v{bar-8}a4 4 0 0 1 -4 4H{X0}z" fill="{t[servers[k][2]]}"/>'
                         f'<text x="{x(v)+8:.1f}" y="{yy+12.5}" font-size="12" font-weight="{700 if v == best(vs) else 400}" fill="{t["ink"]}" stroke="{t["bg"]}" stroke-width="4" paint-order="stroke">{show(v)}</text>')
        if relative: o.append(original(x, TOP-14, TOP + group * len(rows) - 12, t))
        o.append(f'<text x="24" y="{H-12}" font-size="12" fill="{t["muted"]}">{note}</text></svg>')
        open(f'{root}/docs/performance-{file}-{name}.svg', 'w').write('\n'.join(o))
def scripts(file, plugin):
    """the original and Foldpaper with a script plugin; rows are grouped by what the script listens to"""
    def tick(kind, label, item):
        return float(re.search(rf'^{item}.*?avg=([\d.]+)', open(f'{root}/bench/results/{file}-{kind}-{label}.txt').read(), re.M)[1])
    groups = [(title, [(a, [tick(kind, l, k) for l in ('original', 'threaded')]) for a, _, _, k in BLOCKS])
              for title, kind in (('평범한 스크립트 (처치, 데미지, 명령어, 1초 반복)', 'typical'), ('모든 블록 이벤트를 받는 스크립트', 'blocks'))]
    grouped(file, plugin, groups, '원본과 Foldpaper 모두 같은 플러그인과 스크립트를 넣고 비교. 평균 틱 시간 기준, 플레이어 없이 1회 측정.')
    print(file, groups)
def kite_folia():
    """Kite on all three servers, with scripts changed to run on Folia too; the mean of two rounds"""
    def tick(kind, k, item):  # as in folia(): the region with the mobs if all are in one
        stat = 'slowest region' if k == 'folia' and item.endswith('dense') else 'avg'
        v = [float(re.search(rf'^{item}: .*?{stat}=([\d.]+)', open(f'{root}/bench/results/kite-compare-{kind}-{k}-{n}.txt').read(), re.M)[1]) for n in (1, 2)]
        return statistics.mean(v)
    mobs = [('주민, 흩어짐', 'villagers spread'), ('주민, 한곳', 'villagers dense'), ('여러 종류의 몹', 'mixed')]
    blocks = [('호퍼', 'hoppers'), ('레드스톤 회로', 'redstone'), ('피스톤', 'pistons'), ('물 흐름', 'water'), ('작물 성장', 'crops')]
    groups = [(title, [(a, [tick(kind, k, i) for k, _, _ in SERVERS]) for a, i in items])
              for title, kind, items in (('평범한 스크립트 (처치, 데미지, 명령어, 1초 반복)', 'typical', mobs + blocks), ('모든 블록 이벤트를 받는 스크립트', 'events', blocks))]
    grouped('kite-folia', 'Kite 1.7.2', groups, '2,048블록씩 떨어진 4개 지역. 평균 틱 시간 기준(폴리아는 지역별 틱의 평균, 한곳은 몹이 있는 지역). 2회 평균.')
    print('kite-folia', groups)
def grouped(file, title_, groups, note, ms=False):
    """rows of bars for Foldpaper and maybe Folia, how many times as fast as the original, grouped under headings; the best of each row is bold. With ms, the time per tick of all servers"""
    if not ms:
        grouped(file + '-ms', title_ + ': 평균 틱 시간 (ms, 낮을수록 좋음)', groups, note, True)
        title_ += ': 항목별 속도 (원본 Paper = 1배, 클수록 빠름)'; groups = [(title, [(a, ratios(vs)) for a, vs in d]) for title, d in groups]
    servers = SERVERS[0 if ms else 1:][:len(groups[0][1][0][1])]
    best, show = (min, lambda v: f'{v + 1e-9:.1f}') if ms else (max, lambda v: f'{v:.1f}배')
    row = 12 + 18 * len(servers)
    H = 84 + sum(54 + row * len(d) for _, d in groups) + 34
    left = 130
    top = max(v for _, d in groups for _, vs in d for v in vs) * 1.12
    x = lambda v: left + (X1 - left) * v / top
    for name, t in THEMES.items():
        o = head(title_, W, H, t, '; '.join(f'{title}, {a}: ' + ', '.join(f'{s} {show(v)}' for (_, s, _), v in zip(servers, vs)) for title, d in groups for a, vs in d))
        for lx, (_, s, c) in zip((24, 124, 222), servers):
            o.append(f'<rect x="{lx}" y="55" width="12" height="12" rx="2" fill="{t[c]}"/><text x="{lx+18}" y="66" fill="{t["muted"]}">{s}</text>')
        y = 84
        for title, d in groups:
            o.append(f'<text x="24" y="{y+18}" font-weight="600" fill="{t["ink"]}">{title}</text>'); y += 34
            o.append(f'<path d="M{left} {y-4}V{y + row * len(d) - 8}" stroke="{t["base"]}"/>')
            for a, vs in d:
                o.append(f'<text x="{left-12}" y="{y+4+9*len(servers)}" text-anchor="end" fill="{t["ink"]}">{a}</text>')
                for k, v in enumerate(vs):
                    yy = y + 18 * k
                    o.append(f'<path d="M{left} {yy}H{x(v)-4:.1f}a4 4 0 0 1 4 4v8a4 4 0 0 1 -4 4H{left}z" fill="{t[servers[k][2]]}"/>'
                             f'<text x="{x(1 if not ms and .85 < v < 1 else v)+8:.1f}" y="{yy+12.5}" font-size="12" font-weight="{700 if v == best(vs) and len(vs) > 1 else 400}" fill="{t["ink"]}" stroke="{t["bg"]}" stroke-width="4" paint-order="stroke">{show(v)}</text>')
                y += row
            if not ms: o.append(original(x, y - row * len(d) - 4, y - 8, t))
            y += 20
        o.append(f'<text x="24" y="{H-12}" font-size="12" fill="{t["muted"]}">{note}</text></svg>')
        open(f'{root}/docs/performance-{file}-{name}.svg', 'w').write('\n'.join(o))
def folia():
    text = {(m, l): open(f'{root}/bench/results/compare-{m}-{l}.txt').read() for m, ls in (('areas', [k for k, _, _ in SERVERS]), ('capacity', [f'{d}-{k}' for d in ('far', 'near') for k, _, _ in SERVERS])) for l in ls}
    def kept(l):  # the last step with 20 ticks a second
        return max(int(n) for n, tps in re.findall(r'players=(\d+): tps=([\d.]+)', text['capacity', l]) if float(tps) >= 19.45)
    def tick(k, item):  # the region with the mobs if all are in one, as Folia's average includes the empty ones
        return float(re.search(rf'^{item}: .*?{"slowest region" if k == "folia" and item.endswith("dense") else "avg"}=([\d.]+)', text['areas', k], re.M)[1])
    three('folia-capacity', '렉 없이(초당 20틱) 버틴 몹 수 (많을수록 좋음)', [(a, b, [kept(f'{d}-{k}') for k, _, _ in SERVERS]) for a, b, d in (('멀리 흩어짐', '2,048블록 간격', 'far'), ('가까이 모임', '384블록 간격', 'near'))],
          '명분', 0, '1명분은 몹 100마리. 실제 접속 없이 40명분씩 늘려 측정. 틱 스레드 4개, 1회 측정.')
    rows = [(a, b, [tick(k, i) for k, _, _ in SERVERS]) for a, b, i in (('주민 2,000마리', '4개 지역에 흩어짐', 'villagers spread'), ('주민 2,000마리', '한곳에 밀집', 'villagers dense'), ('여러 종류의 몹', '4개 지역', 'mixed'),
            ('호퍼', '16,384개', 'hoppers'), ('레드스톤 회로', '2,304개', 'redstone'), ('피스톤', '2,304개', 'pistons'), ('물 흐름', '256곳', 'water'), ('작물 성장', '무작위 틱', 'crops'))]
    three('folia', '항목별 속도 (원본 Paper = 1배, 클수록 빠름)', [(a, b, ratios(vs)) for a, b, vs in rows], '배', 1, '한 월드에서 2,048블록씩 떨어진 4개 지역. 평균 틱 시간 기준(폴리아는 지역별 틱의 평균). 틱 스레드 4개, 1회 측정.', SERVERS[1:])
    three('folia-ms', '항목별 평균 틱 시간 (ms, 낮을수록 좋음)', rows, '', 1, '한 월드에서 2,048블록씩 떨어진 4개 지역. 폴리아는 지역별 틱의 평균. 틱 스레드 4개, 1회 측정.', best=min)
    print('folia', rows)
ENGLISH = {  # every Korean text in the pictures of README.en.md
    '항목별 성능 향상 (원본 Paper = 1배)': 'Speedup by workload (original Paper = 1x)', '항목별 속도 (원본 Paper = 1배, 클수록 빠름)': 'Speed by workload (original Paper = 1x, higher is better)',
    ': 항목별 속도 (원본 Paper = 1배, 클수록 빠름)': ': speed by workload (original Paper = 1x, higher is better)',
    '항목별 평균 틱 시간 (ms, 낮을수록 좋음)': 'Average tick time by workload (ms, lower is better)', '평균 틱 시간 (ms, 낮을수록 좋음)': 'average tick time (ms, lower is better)', '평균 틱 시간': 'average tick time',
    '플레이어 1명당 몹 100마리일 때 평균 틱 시간 (ms)': 'Average tick time (ms) with 100 mobs per simulated player', '렉 없이(초당 20틱) 버틴 몹 수 (많을수록 좋음)': 'Mobs handled without lag (at 20 TPS, higher is better)',
    '50ms: 이 선을 넘으면 렉': '50 ms: the server lags above this line', '50ms를 넘는 지점: 원본 약': 'Crosses 50 ms at: original about', 'Foldpaper 약': 'Foldpaper about',
    '실제 접속 없이 몹만 배치. 묶음끼리 384블록 떨어져 있고 모든 몹이 항상 활동. 원본 1회, Foldpaper 3회 측정.': 'Mobs only, no real players. Groups are 384 blocks apart and all mobs are always active. Original: 1 run, Foldpaper: 3 runs.',
    '1명분은 몹 100마리. 실제 접속 없이 40명분씩 늘려 측정. 틱 스레드 4개, 1회 측정.': '1 player stands for 100 mobs; nobody really joined. Raised in steps of 40. 4 tick threads, 1 run.',
    '한 월드에서 2,048블록씩 떨어진 4개 지역. 평균 틱 시간 기준(폴리아는 지역별 틱의 평균). 틱 스레드 4개, 1회 측정.': '4 areas of one world, 2,048 blocks apart. From average tick times (Folia: mean over its regions). 4 tick threads, 1 run.',
    '한 월드에서 2,048블록씩 떨어진 4개 지역. 폴리아는 지역별 틱의 평균. 틱 스레드 4개, 1회 측정.': '4 areas of one world, 2,048 blocks apart. Folia: mean over its regions. 4 tick threads, 1 run.',
    '2,048블록씩 떨어진 4개 지역. 평균 틱 시간 기준(폴리아는 지역별 틱의 평균, 한곳은 몹이 있는 지역). 2회 평균.': '4 areas, 2,048 blocks apart. Folia: mean over its regions (crowded: the region with the mobs). Mean of 2 runs.',
    '원본과 Foldpaper 모두 같은 플러그인과 스크립트를 넣고 비교. 평균 틱 시간 기준, 플레이어 없이 1회 측정.': 'Both servers run the same plugin and scripts. From average tick times, no players, 1 run.',
    '한 월드의 떨어진 4개 지역. 설정마다 2회 평균, 플레이어와 플러그인 이벤트 없이 측정.': '4 distant areas of one world. Mean of 2 runs each, no players or plugin events.',
    '평균 틱 시간 기준. 설정마다 2회 평균, 플레이어 없이 측정.': 'From average tick times. Mean of 2 runs each, no players.', '설정마다 2회 평균, 플레이어 없이 측정.': 'Mean of 2 runs each, no players.',
    '평범한 스크립트 (처치, 데미지, 명령어, 1초 반복)': 'Ordinary scripts (kills, damage, commands, a 1-second loop)', '모든 블록 이벤트를 받는 스크립트': 'Scripts that listen to every block event',
    '블록 (한 월드의 4개 지역)': 'Blocks (4 areas of one world)', '블록: ': 'Blocks: ', '몹: ': 'Mobs: ', '>몹<': '>Mobs<', '주민 2,000마리': '2,000 villagers', '주민, 흩어짐': 'Villagers, spread', '주민, 한곳': 'Villagers, crowded', '여러 종류의 몹': 'Mixed mobs',
    '한 월드의 떨어진 4개 지역': '4 areas of one world', '한 월드의 4개 지역': '4 areas of one world', '4개 지역에 흩어짐': 'spread over 4 areas', '4개 월드에 분산': 'spread over 4 worlds', '4개 지역': '4 areas', '한곳에 밀집': 'crowded in one place',
    '레드스톤 회로': 'Redstone clocks', '호퍼': 'Hoppers', '피스톤': 'Pistons', '물 흐름': 'Water flow', '작물 성장': 'Crop growth', '무작위 틱': 'random ticks', '256곳': '256 places', '16,384개': '16,384', '2,304개': '2,304',
    '멀리 흩어짐': 'Far apart', '가까이 모임': 'Close together', '2,048블록 간격': '2,048 blocks between', '384블록 간격': '384 blocks between', '원본 (1배)': 'original (1x)', '원본 Paper': 'Paper', '원본': 'Paper', '폴리아': 'Folia', '배 빠름': 'x as fast', '배': 'x', '명분': ' players'}
def english():
    """the pictures again as docs/performance-*-en-{light,dark}.svg"""
    for f in ('speedup', 'capacity', 'mobs', 'blocks', 'folia-capacity', 'folia', 'folia-ms', 'skript', 'skript-ms', 'kite-folia', 'kite-folia-ms'):
        for name in THEMES:
            text = open(f'{root}/docs/performance-{f}-{name}.svg').read().replace(",\'Apple SD Gothic Neo\',\'Malgun Gothic\',\'Noto Sans KR\'", '')
            for a in sorted(ENGLISH, key=len, reverse=True): text = text.replace(a, ENGLISH[a])
            left = re.findall('[^<>]*[가-힣][^<>]*', text); assert not left, (f, left)
            open(f'{root}/docs/performance-{f}-en-{name}.svg', 'w').write(text)
if __name__ == '__main__':
    folia()
    scripts('skript', 'Skript 2.17.2'); scripts('kite', 'Kite 1.7.2'); kite_folia()
    mobs, blocks = load(MOBS), load(BLOCKS)
    speedup([('몹', mobs), ('블록 (한 월드의 4개 지역)', blocks)])
    capacity()
    draw('mobs', '몹: 평균 틱 시간', mobs, '설정마다 2회 평균, 플레이어 없이 측정.')
    draw('blocks', '블록: 평균 틱 시간', blocks, '한 월드의 떨어진 4개 지역. 설정마다 2회 평균, 플레이어와 플러그인 이벤트 없이 측정.')
    english()
    print('\nplugins listening to every event: original | api only | internals')
    for a, _, _, k in BLOCKS:
        print(a, '|', ' | '.join(f'{statistics.mean(v):.1f} ({", ".join(f"{x:.1f}" for x in v)})' for l in ('original', 'api', 'internal') if (v := values(f'blocks-events-{l}', k))))
    for p, k in (('', 'events'), ('single-', 'mixed mobs with events')):
        print(p or 'worlds', k, '|', ' | '.join(f'{statistics.mean(v):.1f} ({", ".join(f"{x:.1f}" for x in v)}) p95 {values(f"{p}final-{l}", k, "p95")}' for l in ('original', 'api', 'all') if (v := values(f'{p}final-{l}', k))))
