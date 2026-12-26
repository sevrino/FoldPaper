<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/banner-dark.svg">
  <img alt="Foldpaper" src="docs/banner-light.svg" width="100%">
</picture>

**한국어** | [English](README.en.md)

**[Paper](https://github.com/PaperMC/Paper) 26.4.1(빌드 90)을 여러 스레드로 처리하도록 고친 마인크래프트 서버**

폴리아와 달리 **기존 Paper 플러그인을 고치지 않고 그대로 쓰는 것**이 목표입니다.

</div>

> [!WARNING]
> **실험 단계입니다.** 시중 플러그인은 26.3에서 Skript 2.17.2와 Kite 1.7.2만 플레이어 없이 확인했고, 26.4.1에서는 아직 확인하지 않았습니다. 운영 중인 월드에 쓰기 전에 반드시 복사본으로 시험하세요.

> [!NOTE]
> **[PaperMC/Paper](https://github.com/PaperMC/Paper)의 비공식 포크입니다.** 원본 저장소를 클론해 커밋 [`2f41c8a`](https://github.com/PaperMC/Paper/commit/2f41c8a75997fae4a1195aed684acedab2a017c4)(26.4.1 빌드 90)부터 고쳤으며, PaperMC의 공식 프로젝트가 아닙니다. 코드는 AI(Claude)의 도움을 받아 작성했습니다.

마인크래프트 버전마다 브랜치가 따로 있습니다.

| 브랜치 | 기준 Paper | 상태 |
|---|---|---|
| [`26.4.1`](https://github.com/sevrino/FoldPaper/tree/26.4.1) | 26.4.1 빌드 90 (베타) | 새 버전. 자동 테스트, 블록·몹·월드 로드 검사, 실제 플레이어 접속 테스트를 거침. 시중 플러그인은 아직 확인하지 않음 |
| [`26.3`](https://github.com/sevrino/FoldPaper/tree/26.3) | 26.3 빌드 277 | 이 문서의 성능 수치를 모두 잰 버전 |

## 목차

- [한눈에 보기](#한눈에-보기)
- [어떻게 동작하나](#어떻게-동작하나)
  - [플러그인 호환성](#플러그인-호환성)
  - [지역 분할에 더한 최적화](#지역-분할에-더한-최적화)
- [성능](#성능)
  - [폴리아와 비교](#폴리아와-비교)
  - [스크립트 플러그인 (Skript, Kite)](#스크립트-플러그인-skript-kite)
  - [효과가 작거나 없는 경우](#효과가-작거나-없는-경우)
- [확인한 것과 확인하지 못한 것](#확인한-것과-확인하지-못한-것)
- [빌드](#빌드)
  - [고친 뒤 빠르게 비교하기](#고친-뒤-빠르게-비교하기)
- [성능 측정 도구](#성능-측정-도구)
- [실행](#실행)
- [옵션](#옵션)
- [폴더 구성](#폴더-구성)
- [라이선스](#라이선스)
- [Thanks to](#thanks-to)

## 한눈에 보기

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-speedup-dark.svg">
  <img alt="원본 Paper를 1배로 놓은 항목별 성능 향상 그래프. 흩어진 주민 2.4배, 여러 종류의 몹 1.7배, 호퍼 2.1배, 레드스톤 4.1배, 피스톤 1.8배, 물 흐름 4.5배, 작물 2.4배, 밀집한 주민 1.4배" src="docs/performance-speedup-light.svg">
</picture>

- **작업이 여러 지역에 나뉘어 있으면 원본 Paper보다 약 1.7~4.5배 빠릅니다.**
- **렉 없이 버티는 몹 수는 약 2.3배입니다.** (약 1만 500 → 2만 3,700마리)
- 한곳에 몰려 있으면 지역을 나눌 수 없어 효과가 작습니다. (주민 1.4배)

Apple M2(8코어)에서 처리 스레드 4개(당시 기본값)로 플레이어 없이 잰 값입니다. 지금은 CPU 스레드를 모두 씁니다. 청크 전송이나 네트워크 부하는 들어 있지 않으므로 실제 서버에서는 향상이 이보다 작을 수 있습니다.

## 어떻게 동작하나

| 기능 | 기본값 | 설명 |
|---|---|---|
| 월드 분할 | 켬 | 여러 월드를 동시에 처리 |
| 지역 분할 | 켬 | 한 월드에서 서로 멀리 떨어진 지역의 몹, 호퍼, 레드스톤, 피스톤, 액체, 작물 성장, 폭발을 동시에 처리 |
| 계산 분할 | 켬 | 주변 엔티티 탐색을 여러 스레드에서 미리 계산 |

### 플러그인 호환성

원본 Paper에서 돌아가던 플러그인이 같은 결과를 내도록 다음을 지킵니다.

- **이벤트는 한 번에 하나씩만 실행됩니다.** 플러그인 코드가 동시에 실행되지 않으므로 플러그인을 스레드에 맞게 고칠 필요가 없습니다.
- **동기 API는 호출한 자리에서 바로 실행됩니다.** `teleport`, 월드 로드/언로드, 스코어보드, 다른 지역의 블록과 엔티티 접근이 모두 그렇습니다. 폴리아처럼 다른 지역의 엔티티를 숨기거나 작업을 뒤로 미루지 않습니다.
- **서버 내부 코드(NMS)나 리플렉션을 쓰는 플러그인은 자동으로 찾아냅니다.** 그 코드가 실행되는 동안 다른 월드와 지역을 멈춥니다. 안전하지만 그만큼 느려집니다.

### 지역 분할에 더한 최적화

지역을 나누는 것과 별개로, 스레드끼리 기다리는 시간과 불필요한 조회를 줄였습니다. 게임 결과는 바뀌지 않습니다.

| 대상 | 바꾼 것 | 효과 |
|---|---|---|
| 모든 몹 | 닿은 블록을 확인할 때 만들던 임시 객체를 줄이고, 효과가 없으면 빈 목록을 다루지 않음. 확인하는 순서는 그대로 | 아래와 합쳐 몹 2만 마리에서 약 6% 감소(49.1 → 46.4ms) |
| 좀비 | 주변에 거북알이 아예 없으면 한 칸씩 찾지 않음 | 위에 포함 |
| 주민처럼 AI가 복잡한 몹 | 매 틱 맵을 세 겹 훑던 행동 목록을 배열로 바꿈. 한곳에 몰려 있어도 효과가 있음 | 주민 19% 감소(빠른 비교) |
| 주민처럼 AI가 복잡한 몹 | 실행 중인 행동만 기억해 두고, 위치 표시 여부를 매번 다시 조회하지 않음 | 주민 5~7% 감소(빠른 비교) |
| 주민처럼 AI가 복잡한 몹 | 기억을 해시맵 대신 번호로 찾고, 묶음 행동의 조건과 목록을 배열로 확인함 | 아래 블록 태그와 합쳐 흩어진 주민 약 7%, 몰린 주민 약 2% 감소(빠른 비교) |
| 모든 몹, 물, 작물 | 울타리, 물처럼 자주 묻는 블록 태그를 비트로 저장함. `/reload`로 태그가 바뀌면 함께 바뀜 | 위에 포함. 작물·잔디는 약 4% 감소(빠른 비교), 물은 오차 범위 |
| 물, 용암 | 흐를 방향을 찾을 때 쓰던 해시맵을 작은 배열로 바꿈 | 물 30% 감소(빠른 비교) |
| 물, 용암 | 내리막을 찾을 때 모든 경로를 따라가지 않고 가까운 칸부터 한 번씩만 봄 | 물 50% 감소(빠른 비교), 초당 20틱에서 8.3 → 5.2ms |
| 작물, 잔디 | 경작지 주변의 물과 잔디 밑의 흙을 찾을 때 같은 조회를 반복하지 않음 | 9% 감소(빠른 비교) |
| 레드스톤, 피스톤, 액체 | 예약 틱을 모으는 일도 지역별로 나누고, 틱마다 잡던 공용 잠금을 없앰 | 레드스톤 11%, 피스톤 11%, 물 17% 감소 |
| 레드스톤 전선 | 이웃 갱신이 이어지는 동안 바뀐 것이 없으면 계산해 둔 전선 세기를 다시 씀 | 레드스톤 37% 감소(빠른 비교), 초당 20틱에서 4.1 → 3.3ms |
| 피스톤 | 신호를 확인할 때 청크를 한 번만 찾고 빈칸은 건너뜀 | 6% 감소(빠른 비교) |
| 호퍼 | 같은 청크의 상태를 호퍼마다 다시 찾지 않음 | 약 4% 감소(오차와 비슷한 크기) |
| 호퍼 | 기다리는 동안의 청크 확인과 칸이 찼는지 보는 일을 줄임 | 7% 감소(빠른 비교) |
| 호퍼 | 아이템을 옮길 때마다 하던 비교기 찾기를 가볍게 함 | 9% 감소(빠른 비교), 초당 20틱에서는 차이가 드러나지 않음 |
| 호퍼 | 기다리는 호퍼를 확인할 때 거치는 객체 수를 줄임 | 약 10% 감소(빠른 비교) |
| 이벤트를 많이 받는 플러그인 | 이벤트 차례를 기다릴 때 잠들기 전에 아주 잠깐(최대 3마이크로초) 기다림 | Kite 스크립트에서 피스톤 18% 감소(빠른 비교), 레드스톤 11.1 → 8.8ms |

Skript는 이 방법으로 크게 빨라지지 않습니다. 블록 이벤트를 모두 받는 스크립트에서는 시간의 절반 이상을 Skript가 스크립트를 실행하는 데 쓰고, 이벤트는 한 번에 하나씩 실행해야 하기 때문입니다.

## 성능

> [!NOTE]
> 아래 수치는 모두 **26.3에서 잰 값**입니다. 26.4.1에서는 원본 Paper와 비교해 재지 않았습니다. 같은 26.4.1 빌드에서 멀티스레딩을 켜고 끈 블록 비교(각 1회)는 호퍼 9.4 → 4.8ms, 레드스톤 7.3 → 3.4ms, 피스톤 13.7 → 8.3ms, 물 11.9 → 5.6ms, 작물 12.2 → 5.4ms였습니다.

두 번 잰 평균입니다. 몹 수는 원본을 한 번, Foldpaper를 세 번 쟀습니다.

| 상황 | 원본 Paper | Foldpaper | 향상 |
|---|---|---|---|
| 렉 없이 버티는 몹 수 | 약 1만 500마리 | **약 2만 3,700마리** | 약 2.3배 |
| 물 흐름 256곳 | 24.4ms | **5.4ms** | 4.5배 |
| 레드스톤 회로 2,304개 | 13.0ms | **3.2ms** | 4.1배 |
| 주민 2,000마리, 한 월드의 4개 지역 | 29.3ms | **12.0ms** | 2.4배 |
| 작물 성장 | 12.7ms | **5.2ms** | 2.4배 |
| 주민 2,000마리, 4개 월드에 분산 | 28.1ms | **11.9ms** | 2.4배 |
| 호퍼 16,384개 | 13.3ms | **6.5ms** | 2.1배 |
| 피스톤 2,304개 | 14.3ms | **7.9ms** | 1.8배 |
| 여러 종류의 몹 | 16.1ms | **9.4ms** | 1.7배 |
| 주민 2,000마리, 한곳에 밀집 | 30.9ms | **22.1ms** | 1.4배 |

시간은 평균 틱 시간이며 낮을수록 좋습니다. 50ms를 넘으면 렉이 생깁니다. Foldpaper 값은 2026-12-26에, 원본 Paper 값은 12-24에 쟀습니다. Foldpaper 값은 모두 현재 빌드의 것이며, 측정마다 1ms쯤 흔들립니다. 몹 수는 몹만 배치해 잰 값이며, 접속 가능한 인원을 뜻하지 않습니다.

<details>
<summary><b>ms로 보기: 몹 수, 몹 항목, 블록 항목</b></summary>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-capacity-dark.svg">
  <img alt="몹 수에 따른 평균 틱 시간 그래프. 원본은 약 105명분, Foldpaper는 약 237명분에서 50ms를 넘음" src="docs/performance-capacity-light.svg">
</picture>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-mobs-dark.svg">
  <img alt="몹 항목의 원본과 Foldpaper 평균 틱 시간 비교 그래프" src="docs/performance-mobs-light.svg">
</picture>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-blocks-dark.svg">
  <img alt="블록 항목의 원본과 Foldpaper 평균 틱 시간 비교 그래프" src="docs/performance-blocks-light.svg">
</picture>

</details>

항목별 조건과 나머지 수치는 [성능 측정 결과](docs/benchmarks.md)에 있습니다.

### 폴리아와 비교

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-folia-capacity-dark.svg">
  <img alt="Paper, Foldpaper, 폴리아가 렉 없이 버틴 몹 수 비교 그래프" src="docs/performance-folia-capacity-light.svg">
</picture>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-folia-dark.svg">
  <img alt="원본 Paper를 1배로 놓은 Foldpaper와 폴리아의 항목별 속도 그래프" src="docs/performance-folia-light.svg">
</picture>

| | Foldpaper | 폴리아 |
|---|---|---|
| 지역이 멀리 떨어져 있을 때 버틴 몹 수 (2,048블록) | 200명분 (원본 80명분) | **280명분** |
| 지역이 가까울 때 버틴 몹 수 (384블록) | **160명분** (원본 80명분) | 80명분 |
| 플러그인 이벤트 | 한 번에 하나씩 실행 | 지역마다 동시에 실행 |
| 기존 플러그인 | 그대로 쓰는 것이 목표 | 폴리아를 지원하는 것만 실행 |

1명분은 몹 100마리이며, 표의 인원은 렉 없이 버틴 몹 수입니다. 멀리 떨어진 지역에서 버티는 몹 수는 폴리아가 앞서고, 기존 플러그인을 그대로 써야 하면 Foldpaper가 맞습니다.

<details>
<summary><b>ms로 보기: 항목별 틱 시간</b></summary>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-folia-ms-dark.svg">
  <img alt="Paper, Foldpaper, 폴리아의 항목별 평균 틱 시간 비교 그래프" src="docs/performance-folia-ms-light.svg">
</picture>

| 항목 (2,048블록씩 떨어진 4개 지역) | Paper | Foldpaper | 폴리아 |
|---|---|---|---|
| 주민 2,000마리, 흩어짐 | 29.3ms | **12.1ms** | 12.6ms |
| 주민 2,000마리, 한곳 | 30.6ms | **22.5ms** | 30.5ms |
| 여러 종류의 몹 | 13.6ms | 9.8ms | **6.4ms** |
| 호퍼 | 11.4ms | 7.3ms | **4.2ms** |
| 레드스톤 | 11.9ms | **3.2ms** | 4.1ms |
| 피스톤 | 15.6ms | 9.5ms | **8.3ms** |
| 물 흐름 | 23.6ms | **5.8ms** | 9.7ms |
| 작물 성장 | 16.2ms | 8.5ms | **7.7ms** |

</details>

항목별 틱 시간은 한 번씩 잰 값입니다. Paper와 폴리아는 2026-12-25에, Foldpaper는 최적화한 뒤 12-26에 쟀으므로 1ms 안팎의 차이는 오차로 보세요. 위 표의 버틴 몹 수는 이벤트·호퍼·AI 최적화 전 빌드의 값입니다. 몹 수는 40명분씩 늘려 재므로 눈금이 거칠고, 전날 잰 값은 세 서버 모두 더 높았습니다(가까울 때 Paper 120, Foldpaper 240, 폴리아 120명분).

### 스크립트 플러그인 (Skript, Kite)

두 플러그인 모두 수정 없이 작동했습니다.

| 스크립트 | Kite | Skript |
|---|---|---|
| 평범한 스크립트 (처치, 데미지, 명령어, 1초 반복) | 원본보다 1.6~4.1배 빠름 (한곳에 몰리면 1.3배) | 1.5~4.1배 빠름 |
| 블록 이벤트를 모두 받는 스크립트 | 1.2~3.3배 빠름 | 항목마다 다름 (물 흐름 1.6배 빠름 ~ 레드스톤 약 13% 느림) |

Foldpaper 값은 현재 빌드로 2026-12-26에, 원본 Paper와 폴리아 값은 그 전에 쟀습니다. 폴리아와 비교한 Kite 값은 두 번, 나머지는 한 번 잰 것입니다.

API만 쓰는 것이 확인된 Kite 스크립트는 다른 지역을 멈추지 않고 실행됩니다. Skript는 리플렉션을 쓰므로 이벤트마다 다른 지역을 멈춥니다.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-skript-dark.svg">
  <img alt="Skript를 넣었을 때 원본 Paper를 1배로 놓은 Foldpaper의 항목별 속도 그래프" src="docs/performance-skript-light.svg">
</picture>

<details>
<summary><b>ms로 보기: Skript</b></summary>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-skript-ms-dark.svg">
  <img alt="Skript를 넣은 원본과 Foldpaper 평균 틱 시간 비교 그래프" src="docs/performance-skript-ms-light.svg">
</picture>

</details>

Kite는 폴리아와도 비교했습니다. 이벤트를 모두 받는 스크립트에서는 폴리아가 호퍼, 레드스톤, 피스톤에서, Foldpaper가 물과 작물에서 앞섰습니다. 평범한 스크립트에서는 여러 종류의 몹과 호퍼만 폴리아가 앞섰습니다. 시험한 기존 스크립트 2개는 폴리아에서 그대로 쓸 수 없었습니다. [자세한 표와 조건](docs/benchmarks.md#폴리아까지-비교-kite)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-kite-folia-dark.svg">
  <img alt="Kite를 넣었을 때 원본 Paper를 1배로 놓은 Foldpaper와 폴리아의 항목별 속도 그래프" src="docs/performance-kite-folia-light.svg">
</picture>

<details>
<summary><b>ms로 보기: Kite와 폴리아</b></summary>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-kite-folia-ms-dark.svg">
  <img alt="Kite를 넣은 Paper, Foldpaper, 폴리아의 평균 틱 시간 비교 그래프" src="docs/performance-kite-folia-ms-light.svg">
</picture>

</details>

### 효과가 작거나 없는 경우

- 몹이나 기계가 **한곳에 몰려 있을 때** (주민은 AI 최적화 덕분에 1.4배)
- Skript처럼 **다른 지역을 멈춰야 하는 플러그인이 블록 이벤트를 아주 많이 받을 때** (원본보다 최대 약 13% 느림)
- **내부 코드(NMS)를 쓰는 플러그인**이 이벤트를 자주 처리할 때
- 플레이어, 플러그인 이벤트, 새 몹을 만드는 일, 날씨처럼 **여전히 차례로 처리하는 것**

## 확인한 것과 확인하지 못한 것

| 확인한 것 | 결과 |
|---|---|
| 서버 전체 테스트 | 10,607개 중 실패 0 (건너뜀 22) |
| 멀티스레딩 테스트 | 109개 통과 |
| 벤치마크 중 엔티티 중복·유실, 겹쳐 실행된 이벤트, 스코어보드 누락 | 0 |
| 블록 결과(호퍼, 레드스톤, 피스톤, 물) | 멀티스레딩을 끈 결과와 같음 (26.3에서는 원본 Paper와도 같음) |
| 원본 Paper에도 있던 조명 계산 오류(`MissingPaletteEntryException`) | 고침. 오류가 기록된 서버가 6번 중 3번 → 0번 (26.3에서 확인) |
| 월드 로드/언로드 150번 반복 | 메모리에 남은 월드 0, 실패 0 |
| 실제 플레이어 접속, 포털, 커맨드 블록 | [@Shai0717](https://github.com/Shai0717) 님이 직접 테스트함 |

아직 확인하지 못한 것:

- 몇 시간 이상 이어서 운영하는 경우
- Apple M2(ARM) 외의 환경. x86에서는 실행해 보지 않았습니다.
- 예약 틱 실행 중에 플러그인이 다른 지역의 틱을 지우거나 조회하는 경우 (단위 테스트로만 확인)
- 26.4.1에서의 시중 플러그인 (Skript와 Kite는 26.3에서만 확인)
- 플레이어가 보고 있는 엔티티의 추가/제거, Alternate Current 레드스톤의 지역별 계산

자세한 변경 내용과 남은 위험은 [CHANGES-world-threading.md](CHANGES-world-threading.md)에 있습니다.

## 빌드

테스트를 먼저 실행하고, 모두 통과했을 때만 배포용 jar를 만듭니다. JDK 25가 필요합니다. `.tools/jdk25`에 있으면 그것을, 없으면 `JAVA_HOME`의 것을 사용합니다.

```bash
./build.sh        # 멀티스레딩 기능 테스트 → 빌드
./build.sh full   # 서버 전체 테스트 → 빌드 (약 1분 15초)
```

결과물: `Paper-mt/paper-server/build/libs/paper-paperclip-26.4.1.local-SNAPSHOT.jar`

> [!NOTE]
> 저장소를 새로 받았다면 빌드하기 전에 한 번 `cd Paper-mt && ./gradlew applyPatches`를 실행하세요. 마인크래프트 소스는 저장소에 들어 있지 않고, 이때 내려받아 패치를 적용합니다. 이미 고치던 폴더에서 다시 실행하면 패치로 만들지 않은 수정이 사라질 수 있습니다.

### 고친 뒤 빠르게 비교하기

코드를 고칠 때마다 전체 벤치마크를 돌릴 필요 없이, 빌드 두 개를 몇 분 안에 비교할 수 있습니다.

```bash
./build.sh dev 이전                                         # 고치기 전. 테스트와 개발용 jar, 약 20초
./build.sh dev 이후                                         # 고친 뒤
python3 bench/quick.py run 이전 이후                        # 블록 항목 5개 비교
python3 bench/quick.py run 이전 이후 -s kite -p pistons -n 4   # Kite 스크립트, 피스톤만, 서버 4번씩
python3 bench/quick.py run 이전 이후 -s mobs                # 흩어진 주민과 밀집한 주민
```

- 틱 사이에 쉬지 않고 돌려서 서버 한 번에 약 30초가 걸립니다(기존 90초). `-s skript`와 `-s mobs`는 약 70초입니다.
- 블록 결과가 빌드끼리 다르면 `RESULTS DIFFER`, 차이가 측정 오차와 구분되지 않으면 `unclear`로 표시합니다.
- 틱 시간이 초당 20틱일 때와 다르므로 **빌드끼리 비교할 때만** 쓰세요. 이 문서의 성능 수치는 `bench/run-*.sh`처럼 초당 20틱으로 잰 것이며, 두 방식을 섞은 곳에는 "빠른 비교"라고 적었습니다.

## 성능 측정 도구

서버 jar 여러 개에 같은 부하를 주고 비교합니다. 결과는 표와 그래프로 나옵니다.

```bash
python3 tools/foldbench/foldbench.py run paper.jar foldpaper.jar --eula
```

플러그인으로 만들어 운영 중인 서버에서 재는 방법과 옵션은 [FoldBench 설명](tools/foldbench/README.md)에 있습니다.

## 실행

```bash
./start.sh /서버/폴더                                    # 모든 기능 사용, 힙 4GB
HEAP=6G ./start.sh /서버/폴더                            # 힙 6GB
GC=g1 ./start.sh /서버/폴더                              # ZGC 대신 G1 사용
REGIONS=false COMPUTE=false ./start.sh /서버/폴더        # 월드 분할만 사용
```

처음 실행하면 서버가 멈추고 `eula.txt`가 생깁니다. [Minecraft EULA](https://aka.ms/MinecraftEULA)를 읽고 동의하면 `eula=true`로 바꾼 뒤 다시 실행하세요.

`start.sh`에는 장기 운영용 설정이 들어 있습니다: 멈춤이 짧은 ZGC, 고정 크기 힙, GC 로그(`logs/gc.log`), 메모리 부족 시 힙 덤프를 남기고 종료. 메모리가 부족해 종료됐을 때 자동으로 다시 켜지지는 않으므로 systemd 같은 도구를 함께 쓰세요. ZGC는 G1보다 메모리를 더 쓰므로 힙이 빠듯하면 `GC=g1`을 쓰세요.

## 옵션

기본값으로도 바로 쓸 수 있습니다.

<details>
<summary><b>옵션 전체 보기</b></summary>

직접 실행할 때는 `-jar` 앞에 넣습니다.

| 옵션 | 기본값 | 설명 |
|---|---|---|
| `-Dpaper.world-threading` | `true` | `false`이면 멀티스레딩을 모두 끔 |
| `-Dpaper.world-threading.threads` | CPU 스레드 전부(최소 2) | 메인 스레드를 포함한 처리 스레드 수. 틱은 떨어진 지역이나 월드의 수만큼만 나뉘므로, 모두 한곳에 있으면 늘려도 효과가 작음 |
| `-Dpaper.world-threading.defer-poi-searches` | `true` | 주민 등이 침대나 작업대를 찾을 때 필요한 데이터를 아직 읽지 않았으면, 서버를 멈추고 읽는 대신 읽은 뒤에 찾음. `false`면 원본 Paper처럼 멈추고 읽음 |
| `-Dpaper.region-threading` | `true` | 지역 분할. `false`이면 끔 |
| `-Dpaper.region-threading.min-entities` | `100` | 월드의 엔티티가 이보다 적으면 지역을 나누지 않음 |
| `-Dpaper.region-threading.min-blocks` | `128` | 청크나 블록 엔티티(호퍼 등)가 이보다 적으면 나누지 않음 |
| `-Dpaper.region-threading.min-ticks` | `16` | 한 번에 처리할 예약 틱(레드스톤, 액체)이나 블록 이벤트(피스톤)가 이보다 적으면 나누지 않음 |
| `-Dpaper.region-threading.max-wait` | `50` | 지역끼리 기다린 시간이 이 비율(%)을 연달아 넘으면 그 작업은 한동안 나누지 않음. 다른 지역을 멈추는 플러그인이 실행된 동안은 최대 35 |
| `-Dpaper.compute-threading` | `true` | 계산 분할. `false`이면 끔 |
| `-Dpaper.compute-threading.verify` | `false` | 미리 계산한 값을 매번 다시 계산해 비교(점검용, 느림) |
| `-Dpaper.redstone.verify` | `false` | 다시 쓴 전선 세기를 매번 다시 계산해 비교(점검용, 느림) |
| `-Dpaper.world-threading.trusted-plugins` | 없음 | NMS를 써도 다른 월드를 멈추지 않을 플러그인 이름(쉼표로 구분). 안전하다고 확인한 플러그인만 넣으세요. Skript는 넣어도 빨라지지 않았습니다. |
| `-Dpaper.world-threading.brief-spin-nanos` | `3000` | 이벤트 차례를 기다릴 때 잠들기 전에 기다리는 시간(나노초). `0`이면 끔 |
| `-Dpaper.world-threading.debug` | `false` | 다른 월드나 지역을 멈추게 한 코드와 그 횟수를 로그에 기록 |

</details>

> [!TIP]
> 문제가 생기면 먼저 `-Dpaper.world-threading=false`로 같은 문제가 나는지 확인하세요.

## 폴더 구성

| 경로 | 내용 |
|---|---|
| `Paper-mt/` | 수정한 서버 소스. 마인크래프트 코드의 수정분은 `paper-server/patches/features/0038-World-and-region-threading.patch` |
| `tools/foldbench/` | 누구나 쓸 수 있는 성능 측정 도구 |
| `bench/` | 벤치마크와 안정성 검사, 빠른 비교(`bench/quick.py`), 결과(`bench/results`) |
| `docs/` | [성능 측정 결과](docs/benchmarks.md)와 그래프(`bench/chart.py`로 생성) |
| `CHANGES-world-threading.md` | 변경 내용, 측정 결과, 남은 위험 |
| `LICENSE` | GPL v3 전문 |

## 라이선스

Foldpaper는 [GNU GPL v3](LICENSE)로 배포합니다. 원본 [Paper](https://github.com/PaperMC/Paper)의 라이선스를 그대로 따른 것이며, 새로 추가한 코드에도 같은 라이선스가 적용됩니다.

| 대상 | 라이선스 |
|---|---|
| Foldpaper에서 고치거나 추가한 코드, 벤치마크, 문서 | [GPL v3](LICENSE) |
| 원본 Paper 코드 (`Paper-mt/`) | GPL v3. 일부 기여자의 코드는 MIT로도 쓸 수 있음 ([명단과 설명](Paper-mt/LICENSE.md)) |
| `bench/skript/config.sk` | [Skript](https://github.com/SkriptLang/Skript)의 기본 설정 파일(GPL v3) |

마인크래프트 소스와 서버 파일은 Mojang의 것이며 이 저장소에 전체가 들어 있지 않습니다. 패치 파일에는 고친 부분과 그 주변 코드만 있습니다. 서버를 실행하려면 [Minecraft EULA](https://aka.ms/MinecraftEULA)에 동의해야 합니다.

## Thanks to

| 도와주신 분 | 테스트한 것 |
|:---:|---|
| <a href="https://github.com/Shai0717"><img src="https://github.com/Shai0717.png?size=160" width="80" alt="Shai0717"><br><b>@Shai0717</b></a> | ✅ 실제 플레이어 접속<br>✅ 포털<br>✅ 커맨드 블록 |
