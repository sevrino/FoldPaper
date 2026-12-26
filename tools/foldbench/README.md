# FoldBench - 서버 성능 측정 도구

Paper 계열 서버가 틱 하나를 처리하는 데 걸리는 시간을 잽니다. 마인크래프트 서버는 1초에 20틱을 처리해야 하므로, 틱당 **50ms**를 넘으면 렉이 생깁니다.

| 하고 싶은 일 | 방법 |
|---|---|
| 서버 jar 여러 개를 비교 | [스크립트](#서버-jar-비교하기) |
| 운영 중인 서버가 얼마나 바쁜지 확인 | [플러그인](#운영-중인-서버에서-재기)의 `/foldbench watch` |

**필요한 것:** JDK 25, Python 3.9 이상, 마인크래프트 26.3 이상의 Paper 또는 Foldpaper. 폴리아에서는 쓸 수 없습니다.

## 서버 jar 비교하기

```bash
python3 tools/foldbench/foldbench.py run paper.jar foldpaper.jar --eula
```

서버마다 임시 폴더에서 같은 부하를 주고, 표와 그래프가 든 `report.html`을 만듭니다. 기존 서버 폴더와 월드는 건드리지 않습니다. 서버당 1분 안팎 걸립니다. 처음 쓰는 jar는 원본 서버 파일을 내려받느라 더 걸릴 수 있습니다. `--eula`는 [마인크래프트 EULA](https://aka.ms/MinecraftEULA)에 동의한다는 뜻입니다.

| 옵션 | 뜻 |
|---|---|
| `--names Paper Foldpaper` | 표에 쓸 이름 |
| `--only pistons water` | 이 항목만 측정 |
| `--capacity` | 렉 없이 버티는 몹 수도 측정 (서버당 1분 남짓 더) |
| `--rounds 3` | 서버마다 처음부터 3번 재서 평균 |
| `--ticks 1000` | 항목마다 재는 틱 수 (기본 400) |
| `--memory 8G` | 서버 메모리 (기본 4G, `--capacity`면 6G) |
| `--jvm=-XX:+UseZGC` | JVM 옵션 더하기 |

결과는 `tools/foldbench/work/results/`에 쌓입니다. `work` 폴더는 지워도 됩니다.

### 측정 항목

| 이름 | 부하 |
|---|---|
| `hoppers` | 아이템을 돌리는 호퍼 16,384개 |
| `redstone` | 계속 켜지고 꺼지는 레드스톤 회로 2,304개 |
| `pistons` | 계속 움직이는 피스톤 2,304개 |
| `water` | 256곳에서 퍼지고 마르는 물 |
| `crops` | 무작위 틱을 많이 받는 밭 |
| `villagers` | 주민 1,200마리, 떨어진 4곳 |
| `mobs` | 여러 종류의 몹 2,000마리, 떨어진 20곳 |
| `crowd` | 여러 종류의 몹 600마리, 한곳. 지역을 나눌 수 없는 경우 |

호퍼, 레드스톤, 피스톤, 물은 끝났을 때의 블록과 아이템도 비교해서, 서버마다 결과가 다르면 경고합니다.

## 운영 중인 서버에서 재기

```bash
python3 tools/foldbench/foldbench.py plugin paper.jar
```

만들어진 `tools/foldbench/FoldBench.jar`를 서버의 `plugins` 폴더에 넣고 다시 시작하세요. 명령어는 OP(`foldbench.use` 권한)만 쓸 수 있습니다.

| 명령어 | 하는 일 |
|---|---|
| `/foldbench watch 60` | 60초 동안 지금 서버를 그대로 측정. **부하를 주지 않습니다.** 월드별 청크와 엔티티 수도 보여 줍니다. |
| `/foldbench start [항목...]` | 임시 월드에 부하를 만들어 측정 |
| `/foldbench capacity` | 틱당 50ms를 넘을 때까지 몹을 늘림 |
| `/foldbench stop` | 중단 |

> [!WARNING]
> `start`와 `capacity`는 **일부러 렉을 만듭니다.** 다른 플레이어가 있으면 끝에 `confirm`을 붙여야 실행됩니다. 부하는 새로 만든 `foldbench_…` 월드에만 두고 끝나면 지웁니다. 측정 중 서버가 강제로 꺼졌다면 그 폴더가 남을 수 있으며, 지워도 됩니다.

결과 파일은 `plugins/FoldBench/results/`에 남습니다. 여러 결과를 보고서로 만들려면:

```bash
python3 tools/foldbench/foldbench.py report 이전.json 이후.json -o report.html
```

## 결과를 읽을 때

- **스크립트의 값과 명령어의 값은 서로 비교할 수 없습니다.** 스크립트는 틱 사이에 쉬지 않고 연달아 실행합니다. 평소처럼 쉬게 하면 CPU가 쉬는 동안 느려져서, 같은 부하(몹 2,000마리)가 다른 프로그램이 도는지에 따라 3ms도 12ms도 나왔기 때문입니다.
- 그래서 스크립트의 값은 `README`의 성능 표(평소 속도로 측정)와도 다릅니다. 서버끼리의 차이를 보는 데 쓰세요.
- 다른 무거운 프로그램을 끄고, 노트북은 전원을 연결하고 재세요.
- 몇 % 차이는 한 번으로 알 수 없습니다. `--rounds 3` 이상으로 재면 회차끼리 값이 겹치는 항목을 따로 알려 줍니다.
- 실제 플레이어, 네트워크, 다른 플러그인의 부하는 스크립트로 재지 않습니다. 이런 것은 `/foldbench watch`로 보세요.
