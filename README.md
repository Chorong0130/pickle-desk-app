<div align="center">

# 🖥️ Pickle Desk — 피클 관제탑

**폐기된 POS 단말(토스 프론트 1.5)을 안드로이드 상시 관제탑으로 되살리는 프로젝트**
_부트로더 우회 → 커스텀 ROM → 네이티브 앱 → 라즈베리파이4 홈서버 → 무선 디버깅까지, 처음부터 따라 하는 가이드_

![Kotlin](https://img.shields.io/badge/Kotlin-1.9.24-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-BOM%202024.06-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white)
![Material3](https://img.shields.io/badge/Material3-757575?style=flat-square&logo=materialdesign&logoColor=white)
![CameraX](https://img.shields.io/badge/CameraX-1.3.4-3DDC84?style=flat-square&logo=android&logoColor=white)
![Python](https://img.shields.io/badge/Python-3.8%2B%20stdlib%20only-3776AB?style=flat-square&logo=python&logoColor=white)
![Cloudflare Tunnel](https://img.shields.io/badge/Cloudflare-Tunnel-F38020?style=flat-square&logo=cloudflare&logoColor=white)
![Android](https://img.shields.io/badge/Android%2011-minSdk%2024%20%2F%20targetSdk%2034-34A853?style=flat-square&logo=android&logoColor=white)

</div>

---

## 목차

- [1. 프로젝트 소개](#1-프로젝트-소개)
  - [1.1 무엇을 만드나](#11-무엇을-만드나)
  - [1.2 화면 구성 — 5탭](#12-화면-구성--5탭)
  - [1.3 전체 구조](#13-전체-구조)
  - [1.4 최근 변경 사항 (v1.3.x)](#14-최근-변경-사항-v13x)
- [2. 준비물](#2-준비물)
- [Step 1. 토스 프론트 1.5에 리니지OS 올리기](#step-1-토스-프론트-15에-리니지os-올리기)
- [Step 2. 무선 디버깅(ADB over Wi-Fi) 설정하기](#step-2-무선-디버깅adb-over-wi-fi-설정하기)
- [Step 3. 피클 + ChatGPT로 나만의 관제탑 만들기](#step-3-피클--chatgpt로-나만의-관제탑-만들기)
- [4. 환경변수 & 보안 구조](#4-환경변수--보안-구조)
- [부록 A. 트러블슈팅](#부록-a-트러블슈팅)
- [부록 B. 홈서버 API](#부록-b-홈서버-api)
- [부록 C. 프로젝트 구조](#부록-c-프로젝트-구조)
- [부록 D. 한계와 다음 단계](#부록-d-한계와-다음-단계)

---

## 1. 프로젝트 소개

### 1.1 무엇을 만드나

집이나 책상에 두고 **꺼지지 않는 정보 화면** 하나를 만드는 프로젝트입니다. 요즘은 폰·노트북·태블릿 어디서나 볼 수 있지만, 정작 "매일 아침 확인해야 하는 것"은 여전히 여러 앱과 탭에 흩어져 있습니다. 일정, 날씨, 다음 이동 시간, 잔고 요약 — 이걸 한 화면에 고정해 두는 것이 목표입니다.

재료는 두 가지입니다.

1. **토스 프론트 1.5세대(`PLF02WH`)** — 가맹점용 결제 단말. 단종됐고 개인에게 신품을 팔지 않지만, 중고 시장에 5만 원 안팎으로 풀립니다. RK3399 SoC라 리니지OS가 올라갑니다.
2. **나만의 앱 + 라즈베리파이4 8GB 홈서버** — 앱은 화면만 담당하고, 값은 서버가 단일 소스로 관리합니다. 처음에는 집 PC에서 돌렸고, 2026-12 라즈베리파이4로 옮겼습니다.

이 저장소는 결과물(앱·서버 코드)과 함께 **"어떻게 여기까지 왔는지"를 순서대로 다시 밟을 수 있는 절차**를 담고 있습니다. 안드로이드 개발 경험이 없어도, AI(피클·ChatGPT)에게 물어가며 따라 할 수 있게 썼습니다.

| 항목 | 내용 |
| --- | --- |
| **기기** | TOSS Front 1.5세대 `PLF02WH` (RK3399, 10.1" 1280×800) |
| **OS** | LineageOS 18.1 (Android 11) — 순정 록킹 해제 후 커스텀 ROM 플래싱 |
| **앱** | Kotlin · Jetpack Compose(Material3) 단일 Activity, 하단 5탭 키오스크 |
| **서버** | 라즈베리파이4 8GB(Raspberry Pi OS Lite 64-bit)의 Python 표준 라이브러리 전용 HTTP 서버 + Cloudflare Tunnel (2026-12 집 PC에서 이전) |
| **외부 연동** | Android Calendar, MediaSession/Spotify, CameraX(부재중 방범), 서울시 버스·지하철·TAGO, Open-Meteo |
| **규모** | Kotlin 약 27,500줄 / 39파일 · Python(홈서버) 약 7,500줄 · debug APK 약 8.9MiB(arm64-v8a) |

> ⚠️ **이 앱은 개인 데이터를 다룹니다.** 실제로 쓰려면 잔고·일정이 들어가므로, 주소와 토큰은 절대 저장소에 올리지 마세요. 이 저장소의 모든 예시 값은 가짜입니다. → [4장](#4-환경변수--보안-구조)

### 1.2 화면 구성 — 5탭

하단 탭은 **`홈` · `일정` · `이동` · `돈` · `감시·음악`** 5개입니다. 탭을 5개로 정한 이유는 단순합니다. 4개 이하로 묶으면 한 탭이 스크롤 지옥이 되고, 6개를 넘으면 엄지로 정확히 누르기 어려워집니다.

| 탭 | 내용 | 설계 포인트 |
| --- | --- | --- |
| **홈** | 초 단위 시계, 히어로 상태(서버 연결·갱신 상태), **오늘 날씨**(최고/최저·강수확률·우산 배지·오전/오후/밤 요약) | 아무것도 안 해도 "지금 몇 시인지, 오늘 우산이 필요한지"가 보여야 한다 |
| **일정** | 원격 일정 + 기기 캘린더 일정 병합(최대 15건, 지난 일정·중복 자동 숨김), `＋ 일정` 등록 | 읽기 전용이 아니라 **앱에서 바로 등록**할 수 있어야 실제로 쓴다 |
| **이동** | 다음 일정 기반 **이동 브리핑**(출발까지 남은 시간 + 실시간 도착), **자동 기상 알람**, 자주 타는 정류장·노선 | 캘린더 제목·장소 키워드로 정류장을 자동 매칭 |
| **돈** | 핵심 현황 카드(잔고 요약 등 서버가 내려주는 값) | 민감한 원장은 두지 않고 **요약만** 표시 |
| **감시·음악** | 부재중 방범 CCTV(최근 3건 + 전체화면 상세 + **온디맨드 라이브 보기**), 감지 시 **ntfy 푸시**, 집 PC 상태 카드(화면 끄기·재부팅), 지금 재생 중·최애곡·재생 제어 | 카메라는 감시 중에만 켠다. 라이브는 요청이 있을 때만 프레임을 받는다 |

몰입형 키오스크 처리는 세 가지를 함께 걸어야 실제로 "벽시계처럼" 동작합니다.

- `WindowCompat.setDecorFitsSystemWindows(window, false)` + `WindowInsetsControllerCompat`로 상태 바·내비게이션 바를 숨기고, 스와이프 시에만 잠깐 노출(`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`)
- 포커스를 되찾을 때마다(`onWindowFocusChanged`) 몰입 모드를 **재적용** — 권한 팝업이나 설정에 다녀오면 시스템 바가 되살아납니다
- `FLAG_KEEP_SCREEN_ON` + Compose `LocalView.keepScreenOn` 이중 설정 — Activity 플래그만으로는 화면 전환 시 유지되지 않는 경우가 있습니다

> 버전 이력: 초기에는 4탭 + 센서 자동화(조도·흔들기·근접·NFC) + MediaPipe 손동작 인식 + 체크리스트가 있었습니다. 2026-12에 **자동화·체크리스트·감시 목록을 걷어내고 5탭으로 재편**했습니다. 화면에 안 보이는 기능을 유지하는 비용(배터리·권한·오탐)이 얻는 것보다 컸기 때문입니다. 이 저장소는 **5탭 기준**입니다.

### 1.3 전체 구조

```mermaid
flowchart LR
    subgraph DEV["🖥️ TOSS Front PLF02WH · LineageOS 18.1"]
        direction TB
        APP["Pickle Desk<br/>Compose · 5탭 키오스크"]
        CAL["Android Calendar<br/>ContentProvider"]
        MED["MediaSession<br/>NotificationListener"]
        CCTV["CameraX<br/>부재중 방범 촬영"]
        APP <--> CAL
        APP <--> MED
        APP <--> CCTV
    end

    subgraph HOME["🍓 라즈베리파이4 8GB · Python 홈서버"]
        direction TB
        API["server.py<br/>:8787 (표준 라이브러리만)"]
        DASH["pi_dash.py<br/>/dash · /api/dash (실시간 통계)"]
        BRIDGE["homepc_bridge.py<br/>/api/pc/* → ssh homepc"]
        JSON[("data/status.json<br/>원자적 쓰기")]
        API <--> JSON
        API <--> DASH
        API <--> BRIDGE
    end

    TUN["☁️ Cloudflare Tunnel<br/>trycloudflare.com (HTTPS)"]

    subgraph EXT["🌐 외부"]
        OM["Open-Meteo<br/>날씨"]
        TR["서울시 버스 · 지하철<br/>국토부 TAGO"]
        SP["Spotify Web API<br/>PKCE"]
    end

    APP -->|"HTTPS GET · 5분"| TUN
    TUN <--> API
    APP --> OM
    APP --> TR
    APP --> SP

    PC["💻 집 PC · 브라우저 자동화"]
    PC -->|"POST · PATCH<br/>Bearer 토큰"| TUN
    PC -->|"원격 브리지<br/>파일·명령·화면"| TUN
    BRIDGE -->|"SSH · PowerShell<br/>상태·화면 끄기·재부팅"| PC

    PAGES["🌐 chorong0130.github.io/dash/<br/>GitHub Pages 대시보드 UI"]
    PAGES -->|"GET /api/dash<br/>CORS 허용"| TUN
```

| 결정 | 이유 |
| --- | --- |
| 데이터는 **서버가 단일 소스**(`status.json`) | 앱을 다시 빌드하지 않고 값만 갱신. APK 재설치로 상태가 날아가는 문제도 피함 |
| 앱은 **읽기 전용 클라이언트**(HTTPS GET) | 키오스크 화면 조작만으로 데이터가 오염되지 않게 함 |
| 쓰기는 **Bearer 토큰이 필요한 POST/PATCH** | 읽기는 공개, 쓰기는 인증으로 분리 |
| 원격 제어는 **안전 모드가 기본** | 집 PC를 밖에서 다루려면 허용 폴더·명령을 미리 좁혀 둔 상태에서만 열림(`allow_shell: false`) |
| 터널은 **Cloudflare Quick Tunnel** | 공유기 포트포워딩 없이 HTTPS 확보, 도메인·인증서 비용 0 |
| 홈서버는 **라즈베리파이4 8GB**로 이전(2026-12) | 집 PC를 상시 켜 두기 | 24시간 저전력 상시 가동. 집 PC를 꺼도 관제탑·터널이 살아 있고, 집 PC 제어는 `homepc_bridge.py`가 `ssh homepc`로 중계 |
| 앱은 **HTTPS만 허용** | 평문 HTTP는 코드와 `network_security_config` 양쪽에서 차단. 예외는 서울시 API 2곳과 (설정한 경우) 집 LAN IP뿐 |

### 1.4 최근 변경 사항 (v1.3.x)

| 버전 | 날짜 | 변경 |
| --- | --- | --- |
| **v1.3.5** | 2026-12-24 | **법정기념일 일정 숨김** — 일정 탭의 휴일 캘린더 필터 키워드에 `기념일`을 추가해 `법정기념일` 캘린더(예: 12.27 원자력안전및진흥의날) 이벤트도 건너뜁니다. 캘린더 표시 이름 기준이며 개인 캘린더 이벤트는 그대로 보입니다. |
| **v1.3.4** | 2026-12-24 | **공휴일 일정 숨김** — 일정 탭에서 캘린더 표시 이름에 `holiday`·`휴일`·`공휴일`·`절기`가 들어간 캘린더(Google 공휴일 구독, 대한민국의 휴일, 공휴일, 절기와 세시풍속 등)의 이벤트를 건너뜁니다. 제목이 아닌 캘린더 이름으로만 판별하며 개인 캘린더 이벤트는 그대로 보입니다. |
| **v1.3.3** | 2026-12-22 | **버스 운행종료 표시 수정** — 서울버스 `arrmsg1`에 `운행종료`·`출발대기`·`막차`·`종료`가 있으면 `traTime1`이 0이어도 `minutesUntil=null`로 두어 "곧 도착" 대신 원래 문구를 표시하고, `traTime1=0`이어도 `arrmsg1`에 "곧 도착"이 없으면 원문을 그대로 씁니다(지하철도 동일 안내 문구 방어). |
| **v1.3.2** | 2026-12-22 | **서울·경기 버스 노선번호 검색 → 정류장 탭 원터치 즐겨찾기** — 이동 탭 `+ 정류장/노선 추가`를 누르면 노선 번호 검색이 먼저 열립니다(지역 칩 `전체`·`서울`·`경기`). 서울은 `busRouteInfo/getBusRouteList`+`getStaionByRoute`, 경기는 경기버스정보 v2 `getBusRouteListv2`+`getBusRouteStationListv2`로 노선을 찾고 정류소 순번·번호·방면·회차지를 보여 주며, 정류장을 누르면 즉시 자주 타는 정류장·노선에 저장됩니다(중복 방지, 기존 직접 입력 arsId·nodeId 방식도 유지). |
| **v1.3.1** | 2026-12-22 | **출발 시각 서버 동기화·이동 브리핑** — S25U에서 입력한 출발 시각·건너뛰기가 서버 `wakeAlarm`(`departureDate`, `departureTime`, `departMillis`, `skippedDate`)에 즉시 저장(`POST /api/wake-alarm`)되고, 토스 프론트가 30초 폴링으로 받아 출발 60분 전 알람을 자동으로 무장(건너뛴 날짜면 취소)합니다. 두 기기 모두 이동 탭 카드에 `다음 알람: 오늘 07:50 (출발 08:50)`을 같은 문구로 보여 주며, 입력 화면에서 돌아오면 즉시 반영됩니다. 자주 타는 정류장·노선에 집 앞 **1120번 양방향**(`10298` 삼양동입구·`10297` 하계동)을 기본 등록(기존 목록과 중복 없이 병합)했습니다. |
| **v1.3.0** | 2026-12-21 | **전날 밤 10시 출발 시각 입력 방식** — 일정·이동시간으로 출발 시각을 추정하던 80분 기본값 경로를 완전히 없앴습니다. 매일 **22:00** 에 "내일(M/d) 몇 시에 출발하시나요?" 알림(탭하면 큰 시각 입력 화면)이 뜨고, 입력한 출발 시각에서 **정확히 60분 전**(30분 내림 없음, 예: 08:50 → 07:50)에 알람이 울립니다. **필요 없음**을 누르면 그 날짜 하루만 건너뛰고 다음 날 밤 22:00에 다시 묻습니다. 이동 탭 카드에서도 언제든 입력·변경·건너뛰기가 가능하며, 부팅 시 22:00 질문 알람을 다시 등록합니다. 서버 `wakeAlarm` 설정 읽기는 그대로 호환됩니다. |
| **v1.2.2** | 2026-12-18 | **집 와이파이 자동 보고** — 폰에서만 도는 포그라운드 서비스 `HomeWifiService`가 Wi-Fi 연결을 감지하면 ① `DESK_LAN_URLS`의 LAN 주소로 `/health`가 200이면(집 LAN에 있다는 뜻) 또는 ② `DESK_HOME_SSID`와 연결된 Wi-Fi 이름이 같으면(정밀 위치 권한이 이미 허용된 경우) `/api/status`에 `phone_at_home=true`를 자동으로 보고합니다. 부재중 방범 감시는 `phone_at_home`이 참이면 켜지지 않습니다. **연결이 끊길 때(외출)는 보고하지 않습니다.** `DESK_LAN_URLS`(쉼표 구분 LAN 주소 목록) 키도 추가했습니다. 실제 Wi-Fi 이름·토큰은 `local.properties`에만 둡니다. |
| **v1.2.1** | 2026-12-17 | **일정 탭 정리** — 맨 위 **D-Day UI를 제거**하고(내 D-Day 추가·삭제 버튼 포함, `ddays` 데이터 파싱은 유지), 표시 상한을 **15건**으로 정했습니다. 당일 종료 시각이 지난 일정은 그 시각에 즉시 숨기고, 같은 날 같은 제목의 서버·기기 일정 중복을 제거합니다. |

---

## 2. 준비물

### 하드웨어

| 준비물 | 설명 | 없으면 |
| --- | --- | --- |
| **토스 프론트 1.5세대 `PLF02WH`** | 바닥 라벨로 세대 확인. `PLF01WH`=1세대, `PLF02WH`=1.5세대, `PLF20WH`=2세대(퀄컴, 절차 다름) | 다른 안드로이드 태블릿으로 앱만 따라 할 수는 있음(개조 파트 제외) |
| **5핀 마이크로 USB 데이터 케이블** | 충전 전용 케이블은 PC에 인식되지 않습니다. 반드시 **데이터** 케이블 | 진행 불가 |
| **Windows PC** | RKDevTool·드라이버·빌드 스크립트가 Windows 기준 | Linux/macOS는 RK 도구를 별도로 구해야 함 |
| **핀셋 또는 얇은 전선** | `BOOT`+`VCC_1V8` 쇼트로 MaskROM에 강제 진입할 때 사용(대부분은 초기화 버튼으로 진입) | 대개 불필요 |
| **같은 와이파이의 집 PC** | 홈서버·터널용. 없으면 공개 HTTPS 호스팅으로 대체 가능 | 앱은 내장 예시 데이터로만 동작 |

### 소프트웨어

| 프로그램 | 용도 | 비고 |
| --- | --- | --- |
| `DriverAssistant v5.14` | RK3399 USB 드라이버 | 관리자 권한으로 설치 |
| `RKDevTool v2.96` | 로더 진입·백업·플래싱 | **v3.37은 2GiB 이미지를 거부**합니다 |
| `rk3399_loader_v1.30.130.bin` | MaskROM에서 RAM으로 올릴 로더 | ophub/u-boot 계열 |
| `kyseong00/toss-front-lineageos-builder` | PLF02WH용 LineageOS 18.1 이미지 빌드 | GitHub에서 받아 `Build.bat` 실행 |
| JDK 17 + Android SDK 34 | 앱 빌드 | Android Studio 권장 |
| `adb` (platform-tools) | 설치·무선 디버깅 | SDK에 포함 |
| Python 3.8+ | 집 PC 홈서버 | 표준 라이브러리만 사용, pip 불필요 |
| `cloudflared` | HTTPS 터널 | `winget install Cloudflare.cloudflared` |

### 계정·도구

| 항목 | 이유 |
| --- | --- |
| **ChatGPT(또는 동급 코딩 AI)** | 앱·서버 코드를 생성·수정합니다. 이 프로젝트의 코드 대부분은 AI가 쓰고 사람이 검증하는 방식으로 만들어졌습니다 |
| **피클 같은 개인 AI 비서(선택)** | "빌드 에러 붙여넣고 원인 물어보기", "이 파일에서 개인정보 찾기" 같은 잡무를 대신 시킵니다 |
| **공공데이터포털 계정** | 버스 도착정보(TAGO)·서울 버스 API 키 |
| **서울 열린데이터광장 계정** | 실시간 지하철 API 키 |
| **Spotify Developer 앱(선택)** | 지금 재생 중/재생 제어. Client ID만 쓰고 Secret은 쓰지 않습니다 |

---

## Step 1. 토스 프론트 1.5에 리니지OS 올리기

> 이 단계는 **기기를 벽돌로 만들 수 있는** 작업입니다. 순정 이미지를 먼저 백업하고, 와이파이는 개조가 끝날 때까지 연결하지 마세요.

### 1-1. 세대 확인

바닥 라벨에서 모델명을 봅니다.

```
PLF01WH  → 1세대   (RK3399)
PLF02WH  → 1.5세대 (RK3399)   ← 이 가이드의 대상
PLF20WH  → 2세대   (퀄컴, 절차가 다름)
```

1세대·1.5세대는 같은 RK3399라 리니지OS 18.1과 Armbian 계열이 모두 올라갑니다. 다만 **1.5세대의 2024년 이후 생산분은 부팅·초기화 방식이 바뀌어** MaskROM 진입이 까다롭다는 보고가 있으니, 가능하면 1세대 초기형이나 2023년 이전 생산분이 수월합니다.

**중요:** 개조 전에는 절대 와이파이를 연결하지 마세요. 자동 업데이트가 로더 진입을 막는 사례가 있습니다.

### 1-2. LOADER 모드로 진입

1. 기기 전원을 뽑습니다.
2. 5핀 데이터 케이블을 PC에 연결합니다.
3. **초기화 버튼을 누른 채로** 전원을 연결합니다.
4. RKDevTool을 열면 하단에 `Found One LOADER Device`가 표시됩니다.

`Found One LOADER Device`가 안 뜨면:

- 케이블을 데이터 케이블로 바꿉니다(가장 흔한 원인).
- 드라이버를 다시 설치합니다(장치 관리자에 노란 느낌표 확인).
- 그래도 안 되면 핀셋으로 `BOOT`과 `VCC_1V8`을 쇼트한 상태에서 전원을 넣어 **MaskROM**으로 강제 진입합니다.

### 1-3. `ReadLBA: Disable` 뚫기 → 순정 이미지 백업

여기가 이 프로젝트에서 가장 중요한 단계입니다. 순정 로더는 파티션 **읽기 자체를 거부**합니다.

`Advanced Function → ReadCapability`를 눌러 보면:

```
ReadLBA: Disable      ← 백업도, 파티션 정보 확보도 불가
```

해결 순서는 "순정 로더로 읽기"가 아니라 **MaskROM에 다른 로더를 RAM으로 올려 권한을 다시 얻는 것**입니다.

```
LOADER 감지
  → Advanced Function → Dev Partition   (파티션 표 확보)
  → Go Maskrom
  → rk3399_loader_v1.30.130.bin 적재 (u-boot, RAM에만 올라감)
  → ReadCapability: ReadLBA: Enable
  → ExportImage로 순정 super.img 백업
```

이 기기에서 확인한 파티션 주소입니다(같은 모델이라도 빌드에 따라 다를 수 있으니 **직접 확인**하세요).

| 파티션 | 주소 | 크기 |
| --- | --- | --- |
| `super` | `0x001e5000` | (기기마다 확인) |
| `userdata` | `0x005e5000` | `0x0173afc0` |

`super`는 약 2GiB입니다. **먼저 백업**하세요. 벽돌이 나도 원복할 수 있는 지점을 만드는 것이 개조의 첫 단계입니다.

### 1-4. LineageOS 18.1 이미지 빌드

`kyseong00/toss-front-lineageos-builder`를 받아 `Build.bat`을 실행하면 `PLF02WH`용 LineageOS 18.1 + GApps Pico 이미지를 만듭니다.

빌드 중 마주친 두 가지 장애물:

**(1) Windows 11 스마트 앱 컨트롤이 빌더를 차단**

빌더 내부의 `cygwin` 바이너리(`cygintl-8.dll`, `touch.exe` 등)가 차단되면 빌드가 시작조차 못 합니다. `Windows 보안 → 앱 및 브라우저 컨트롤 → 스마트 앱 컨트롤`에서 해당 폴더를 허용하거나, 빌드하는 동안만 끕니다.

**(2) `stock odm size mismatch`**

```
stock odm size mismatch. Expected 585728 bytes, got 581632 bytes
```

같은 `PLF02WH`라도 생산 시점에 따라 `odm` 파티션 크기가 다릅니다. 빌더의 `Build-PLF02WH.ps1`에 있는 기준값 **한 줄을 실제 기기 값으로** 바꿔 줍니다.

```powershell
# 예: 585728 → 581632 (본인 기기의 ReadCapability 값으로)
```

성공하면 `super_PLF02WH_lineage18.1_gapps_pico.img`(2,097,152KB)가 생성됩니다.

### 1-5. 플래싱

1. RKDevTool에서 이미지를 열고 **`Write by Address`**로 `super`(`0x001e5000`)에 기록합니다. 100%까지 기다립니다.
2. `userdata`(`0x005e5000`)를 **`EraseLBA`**로 초기화합니다.
3. 전원을 넣으면 LineageOS 18.1 부팅 로고가 나옵니다.

### 1-6. 첫 부팅 후 세팅

| 할 일 | 방법 |
| --- | --- |
| 구글 로그인 | 초기 설정 마법사에서 진행(건너뛰어도 됨) |
| **Play 프로텍트 인증** | 리니지OS는 인증이 없어 "이 기기는 인증을 받지 않았습니다"가 뜹니다. `adb root` → `sqlite3 /data/data/com.google.android.gsf/databases/gservices.db` 에서 `android_id`를 뽑아 `google.com/android/uncertified/`에 등록합니다 |
| 한글 키보드 | 기본 키보드가 불편하면 HeliBoard 같은 오픈소스 키보드를 APK로 설치 |
| 자동 업데이트 끄기 | 설정 → 개발자 옵션에서 자동 업데이트 확인 해제 |

**Step 1 체크리스트**

- [ ] 모델명이 `PLF02WH`인지 확인
- [ ] RKDevTool에서 `Found One LOADER Device` 확인
- [ ] `ReadCapability`로 `ReadLBA: Disable` 확인 → `Go Maskrom` → 로더 적재로 `Enable` 전환
- [ ] 순정 `super.img` 백업 완료 (2GiB)
- [ ] `odm` 크기 확인 후 빌더 기준값 수정
- [ ] `Write by Address` 100% / `userdata` EraseLBA
- [ ] 부팅 성공 + GSF 등록

---

## Step 2. 무선 디버깅(ADB over Wi-Fi) 설정하기

케이블 없이 APK를 밀어 넣고 로그를 보려면 무선 ADB를 켜 둡니다. 벽에 붙은 액자 같은 기기에는 특히 유용합니다.

### 2-1. 개발자 옵션 켜기

1. 설정 → **휴대전화 정보** → **빌드 번호**를 7번 연속 탭
2. 설정 → 시스템 → **개발자 옵션**이 나타납니다

### 2-2. USB로 한 번 연결하기

무선 ADB는 USB 연결을 한 번 거쳐야 포트를 열 수 있습니다.

```bash
adb devices
# List of devices attached
# 0123456789ABCDEF   device        ← 시리얼은 기기마다 다릅니다
```

`unauthorized`로 나오면 기기 화면의 "USB 디버깅을 허용하시겠습니까?"에서 **허용**을 누릅니다.

### 2-3. TCP 모드로 전환 (5555 포트)

```bash
adb tcpip 5555
# restarting in TCP mode port: 5555
```

이제 케이블을 뽑아도 됩니다.

### 2-4. 무선으로 연결

기기 IP를 확인합니다. (설정 → Wi-Fi → 연결된 네트워크 → IP 주소)

```bash
adb connect 192.168.0.10:5555
# connected to 192.168.0.10:5555

adb devices
# 192.168.0.10:5555   device
```

### 2-5. 자주 겪는 문제

| 증상 | 원인 / 해결 |
| --- | --- |
| `connection refused` | `adb tcpip 5555`를 다시 실행(재부팅하면 TCP 모드가 풀립니다) |
| `no route to host` | 기기와 PC가 같은 와이파이인지 확인. 공유기 AP 격리 기능 끄기 |
| 연결은 되는데 끊김 | 공유기가 기기에 다른 IP를 줬을 수 있음. 공유기에서 **IP 고정(DHCP 예약)** 권장 |
| Android 11+ 기본 무선 디버깅 | 개발자 옵션 → **무선 디버깅** → "페어링 코드로 기기 페어링" → `adb pair <IP>:<페어링포트>` 후 `adb connect <IP>:<포트>`. 포트가 매번 달라지므로 고정 사용에는 위 `tcpip 5555` 방식이 편합니다 |

> 보안: `adbd`가 5555 포트를 열어 두면 같은 네트워크의 누구나 접속할 수 있습니다. 집 네트워크에서만 쓰고, 공용 와이파이에서는 `adb usb`로 되돌리세요.

**Step 2 체크리스트**

- [ ] `adb devices`에 기기가 보임
- [ ] `adb tcpip 5555` 실행
- [ ] `adb connect <IP>:5555` 성공
- [ ] 케이블을 뽑고 `adb shell` 접속 확인
- [ ] 공유기에 IP 고정 설정

---

## Step 3. 피클 + ChatGPT로 나만의 관제탑 만들기

여기서부터는 "코드를 처음부터 쓰는" 단계가 아니라 **AI에게 시키고, 검증하고, 배포하는** 단계입니다. 실제로 이 앱은 그렇게 만들어졌습니다.

### 3-1. 작업 순서(권장 루프)

```
① 무엇을 보여줄지 정한다        (화면·탭·카드 단위)
② 데이터 형식을 정한다          (status.json 스키마)
③ ChatGPT에게 파일 단위로 요청   (한 번에 한 파일)
④ 빌드한다                      (gradle assembleDebug)
⑤ 에러가 나면 로그를 그대로 붙여넣고 원인을 묻는다
⑥ 무선 ADB로 설치하고 실기에서 확인한다
```

핵심은 **③을 작게 유지하는 것**입니다. "앱 전체를 만들어 줘"는 요청은 실패합니다. "이 파일의 이 함수만, 이 입력을 받아 이렇게 처리하도록 고쳐 줘"가 성공합니다.

### 3-2. 먼저 내 설정 파일 만들기

저장소를 받은 뒤 **가장 먼저** 할 일은 예시 파일을 복사하는 것입니다.

```bash
cp local.properties.example local.properties
cp server/.env.example server/.env
cp server/data/status.example.json server/data/status.json
```

`local.properties`는 **절대 커밋되지 않습니다**(`.gitignore`에 포함). 값이 비어 있어도 빌드와 실행은 됩니다. 그 경우 앱은 "설정 안 됨" 상태로 동작합니다.

| 키 | 필수 | 설명 |
| --- | --- | --- |
| `DESK_SERVER_URL` | 선택 | 관제탑이 `status.json`을 당겨올 기본 HTTPS 주소(터널 주소). 비우면 앱 설정 화면에서 입력 |
| `DESK_API_TOKEN` | 선택 | 홈서버 `config.json`의 `api_token`과 같은 값. 비우면 읽기만(인증 헤더 없음) |
| `DESK_LAN_URL` | 선택 | `http://192.168.0.10:8787` 형태의 집 LAN 주소. 설정하면 같은 와이파이에서 터널보다 빠르게 붙고, **이 호스트만 평문 HTTP 예외로 자동 등록**됩니다 |
| `DESK_LAN_URLS` | 선택 | 쉼표로 구분한 집 LAN 주소 목록(순서대로 검사). 각 호스트에 HTTP 예외가 생기고, v1.2.2 `HomeWifiService`가 집 LAN인지 확인할 때도 이 목록을 씁니다(자동 보고에는 `DESK_API_TOKEN` 필요) |
| `DESK_HOME_SSID` | 선택 | 집 Wi-Fi 이름. 비우면 SSID 보조 판정을 끕니다. LAN 확인에 실패하고 정밀 위치 권한이 이미 허용된 경우에만 이름을 비교해 HTTPS로 귀가(`phone_at_home=true`)를 보고합니다. 실제 이름은 `local.properties`에만 입력 |
| `DESK_NTFY_TOPIC` | 선택 | 홈서버가 새 터널 주소를 알려 주는 ntfy 토픽. 앱이 여기서 최신 주소를 찾아 폴백 |
| `DESK_NTFY_HOST` | 선택 | ntfy 메시지 중 어느 PC의 보고를 우선할지(호스트 이름) |
| `PUBLIC_DATA_API_KEY` | 선택 | 공공데이터포털 인증키(버스 도착정보·서울 버스) |
| `SEOUL_SUBWAY_API_KEY` | 선택 | 서울 열린데이터광장 실시간 지하철 키 |
| `SPOTIFY_CLIENT_ID` | 선택 | Spotify 앱 Client ID |
| `DESK_WEATHER_LAT` / `DESK_WEATHER_LON` | 선택 | 날씨 좌표. 비우면 서울시청(37.5665, 126.9780) |

이 값들은 `app/build.gradle.kts`에서 `BuildConfig` 상수로 들어갑니다. 즉 **코드에 하드코딩하지 않아도** 앱에서 쓸 수 있습니다.

```kotlin
// app/build.gradle.kts (요지)
buildConfigField("String", "DEFAULT_SERVER_URL",
    buildConfigString("DESK_SERVER_URL"))
```

`network_security_config.xml`도 같은 방식으로 **빌드 시 생성**됩니다. 공개 저장소에는 IP가 없고, 각자 `DESK_LAN_URL`·`DESK_LAN_URLS`에 적은 호스트만 예외로 들어갑니다.

### 3-3. 홈서버 띄우기

**2026-12부터는 라즈베리파이4 8GB(Raspberry Pi OS Lite 64-bit)가 홈서버입니다.** 작업 폴더는 `/home/pi/pickle-home-server/`, 서비스는 `systemd`(`pickle-home-server.service`·`pickle-tunnel.service`)로 부팅 때 자동으로 뜹니다. 설치·복구 절차와 환경변수는 [home-server/raspberry-pi/README.md](home-server/raspberry-pi/README.md), 유닛·터널 보고 스크립트 템플릿은 `home-server/raspberry-pi/`에 있습니다(→ [3-9](#39-라즈베리파이4-8gb-홈서버로-이전)).

집 PC(Windows)에서 직접 띄우려면 같은 `server/` 폴더를 그대로 쓰면 됩니다.

```bat
:: 1) 서버 실행 (Python 3.8+ 필요)
server\start-server.bat
::    → http://localhost:8787/health 로 상태 확인

:: 2) 외부 접속이 필요하면 (cloudflared 설치)
server\start-tunnel.bat
::    → https://<발급주소>.trycloudflare.com
```

- **첫 실행 시 API 토큰이 자동 생성**되어 `server/config.json`에 저장되고 콘솔에 한 번 출력됩니다. 이 값이 `DESK_API_TOKEN`입니다.
- `server/data/status.json`이 없으면 서버가 **예시 데이터를 자동 생성**합니다.
- 터널 주소는 cloudflared가 재시작될 때마다 바뀝니다. 주소가 자주 바뀌는 게 싫으면 [home-server/README.md](home-server/README.md)(집 PC) 또는 [home-server/raspberry-pi/README.md](home-server/raspberry-pi/README.md)(라파4)의 무인 실행 + ntfy 자동 보고 세팅을 참고하세요.

### 3-4. 내 데이터 넣기 (`status.json`)

앱은 모든 필드를 **선택**으로 취급합니다. 필요한 것만 넣으세요.

```json
{
  "updated_label": "01/01 09:00",
  "hero_status": "정상 가동 중",
  "ddays":    [{ "label": "새해", "sub": "1/1 (금)", "date": "2027-01-01" }],
  "money":    [{ "label": "생활비", "value": "300,000원" }],
  "schedule": [{ "date": "1/5 화", "title": "점검 (10:00~11:00)", "sub": "홈서버 업데이트" }],
  "music":    [{ "title": "내 플레이리스트", "artist": "좋아하는 아티스트", "cover": "cover_1",
                 "spotify_url": "https://open.spotify.com/" }]
}
```

> 5탭 화면이 실제로 쓰는 필드는 위 다섯 개(`ddays` · `money` · `schedule` · `music` · `hero_status`)입니다. 서버·파서는 `watches`(감시 목록)와 `checklist` 필드도 받아들이지만 현재 화면에는 표시하지 않습니다(4탭 시절 기능).

> `schedule[].date`는 `M/D 요일` 형식을 쓰면 이동 브리핑이 시각(`(09:00~19:00)`)을 읽어 출발 시간을 계산합니다.

이동 브리핑은 일정의 **시작 시각을 도착 시각**으로 보고, 구간 이동 시간을 뺀 **출발 권장 시각**을 계산합니다. 구간 시간과 탑승 정류장·노선은 일정 항목의 `transit`에 선택적으로 넣습니다(없으면 즐겨찾기의 이동 시간, 그것도 없으면 80분 기본값).

```json
"schedule": [
  {
    "date": "1/5 화",
    "title": "현장 방문 (09:00~18:00)",
    "sub": "간선버스 → 환승 → 목적지",
    "transit": {
      "walkMinutes": 11,
      "rideMinutes": 50,
      "transferMinutes": 7,
      "bufferMinutes": 10,
      "legs": [
        { "routeName": "1120", "stopId": "00000", "stopName": "출발 정류장", "direction": "목적지 방면" },
        { "routeName": "3500", "stopId": "00000", "stopName": "환승 정류장", "direction": "목적지 방면" }
      ]
    }
  }
]
```

- `walkMinutes`(도보) + `rideMinutes`(탑승) + `transferMinutes`(환승 도보·대기) + `bufferMinutes`(도착 여유)가 총 이동 시간입니다. 위 예시는 78분이라 09:00 일정에 `07:42 출발`로 표시됩니다.
- `legs[].stopId`는 서울버스 정류장 `arsId`입니다. 이 값으로 이동 탭의 **실시간 버스** 카드가 해당 정류장·노선의 도착 정보를 자동 조회합니다(즐겨찾기에 같은 정류장·노선이 있으면 그것을 사용).
- 실제 정류장 ID·주소는 코드가 아니라 `status.json`에만 넣으세요. 이 저장소의 예시 값은 `00000`처럼 일반화되어 있습니다.

### 3-5. 자동 기상 알람

이동 탭 맨 위 카드가 **가장 가까운 일정의 출발 권장 시각에서 준비시간 60분을 뺀 시각**을 30분 단위로 내림해 알람을 맞춥니다. 예를 들어 `07:42 출발`이면 `06:42 → 06:30`에 울립니다.

- `AlarmManager.setAlarmClock()` + **고정 PendingIntent(requestCode 731642)** 로 알람을 1건만 유지합니다. 일정이나 출발 시각이 바뀌면 같은 자리를 덮어쓰므로 알람이 쌓이지 않습니다. 시스템 시계 앱에 `SET_ALARM` 인텐트를 매번 보내는 방식과의 차이가 여기입니다.
- 캘린더 스냅샷이 갱신될 때마다(`DashboardScreen` 의 `LaunchedEffect`) 다음 일정 기준으로 다시 계산하고, 부팅(`BOOT_COMPLETED`)·정확한 알람 권한 변경·알람 종료 직후에도 `WakeAlarmPlanner.rescheduleAsync()` 로 이어서 잡습니다.
- 울릴 때는 포그라운드 서비스(`WakeAlarmService`)가 `USAGE_ALARM` 으로 기본 알람음을 반복 재생하고 진동을 걸며, 전체화면 알림이 잠금화면 위에 `WakeAlarmActivity` 를 띄웁니다. 화면에는 `알람 끄기` / `10분 뒤 다시` 두 버튼만 둡니다. 재난 경보음(853Hz·960Hz 교차)을 함께 울릴 수 있습니다.
- 정확한 알람 권한이 없으면(Android 12+ `canScheduleExactAlarms()`) `setAndAllowWhileIdle()` 로 대체 등록하고 카드에 경고와 설정 바로가기를 보여 줍니다. 이 경우 예약 시각이 밀릴 수 있습니다.
- 카드의 스위치를 끄면 `WakeAlarmScheduler.setEnabled(false)` → 예약 취소이고, 다시 켜면 다음 일정으로 바로 잡힙니다.

관련 파일: `data/WakeAlarmScheduler.kt`(시각 계산·예약·상태 저장), `data/WakeAlarmPlanner.kt`(어떤 일정을 잡을지 계산), `data/WakeAlarmReceiver.kt`(수신·서비스·알림), `ui/WakeAlarmActivity.kt`(전체화면 알람), `ui/WakeAlarmCard.kt`(이동 탭 카드).

### 3-6. 라이브 CCTV · 야간 수면 모드 · 집 PC 카드

**라이브 CCTV** — 감시 중인 폰 카메라 화면을 관제탑에서 바로 봅니다. 영상을 계속 밀어 보내는 대신, 앱이 `감시·음악` 탭에서 라이브를 열어 둔 동안에만 서버가 낮은 해상도 JPEG 프레임을 받아 옵니다(`/api/cctv/live/request` → `/api/cctv/live/latest.jpg` 폴링 → `/api/cctv/live/stop`). 탭을 닫거나 화면이 꺼지면 요청이 끊기고, 감시가 꺼져 있어도 라이브만 따로 볼 수 있게 분리했습니다(모션 감지·이벤트 업로드는 감시가 켜져 있을 때만 동작).

**야간 수면 모드** — 밤 시간대(기본 23:30~06:00)에는 화면 밝기를 2% 수준으로 떨어뜨려 침실에서 눈이 덜 부시게 합니다. 기본은 켜짐이고 설정에서 시간·밝기를 바꿀 수 있으며, 기상 알람이 울리는 동안에는 원래 밝기로 돌아옵니다.

**CCTV 감지 알림** — 움직임이 감지되면 홈서버가 **ntfy** 로 알림을 보내 S25U에서 바로 확인할 수 있습니다. 예전 상주 알림 서비스를 없애고 푸시로 바꾸면서 배터리·알림 피로를 줄였습니다(터널 주소 조회용 토픽과 감지 알림 토픽은 `DESK_NTFY_TOPIC`·`CCTV_NTFY_TOPIC`으로 분리).

**집 PC 카드** — 홈서버가 살아 있으면 CPU·RAM 사용률과 C: 드라이브 여유/사용률을 보여 주고, `화면 끄기`·`재부팅` 버튼을 제공합니다. 재부팅은 저장하지 않은 작업이 날아갈 수 있어 확인 대화상자를 한 번 더 거칩니다.

관련 파일: `data/CctvRepository.kt`·`ui/CctvSection.kt`(라이브·감시), `ui/NightMode.kt`(야간 모드), `data/PcStatusRepository.kt`·`ui/PcControlCard.kt`(PC 상태·제어), `server/cctv_notify.py`(ntfy 감지 알림).

### 3-7. ChatGPT에게 일 시키는 법

**좋은 요청의 형태**

```
[파일] app/src/main/java/.../WeatherRepository.kt
[목표] 홈 탭 날씨 카드에 "오늘 미세먼지" 한 줄을 추가하고 싶어.
[제약] 새 라이브러리 쓰지 말고, 기존 HttpClient와 StateFlow 패턴 유지.
       좌표는 BuildConfig.DEFAULT_WEATHER_LAT/LON을 그대로 써.
[출력] 수정된 파일 전체 코드로.
```

**에러를 물을 때**

```
빌드 에러야. 아래는 gradle 출력의 마지막 30줄이야. 원인과 최소 수정을 알려 줘.
<에러 붙여넣기>
```

**시키면 안 되는 것**

- "개인정보를 코드에 넣지 마"는 말은 잘 안 지켜집니다. **AI가 만든 코드에서 주소·토큰을 직접 검색**해서 빼내세요. → [4장](#4-환경변수--보안-구조)
- API 키를 프롬프트에 붙여 넣지 마세요. 필요한 건 "이 변수 이름으로 읽는다"는 사실뿐입니다.

### 3-8. 빌드하고 설치하기

```bash
# 빌드 (JDK 17, Android SDK 34)
gradle --no-daemon assembleDebug
# 산출물: app/build/outputs/apk/debug/app-debug.apk
```

APK가 크면 ABI를 줄입니다(이 프로젝트는 `arm64-v8a`만 남겨 약 30MiB).

```kotlin
// app/build.gradle.kts
defaultConfig {
    ndk { abiFilters += "arm64-v8a" }
}
```

설치:

```bash
# USB
adb install -r app/build/outputs/apk/debug/app-debug.apk

# 무선 (Step 2 완료 후)
adb connect 192.168.0.10:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk

# 실행
adb shell am start -n com.suin.pickledesk/.MainActivity
```

> **서명 주의:** 빌드 환경이 바뀌면 debug 키스토어가 달라져 덮어쓰기 설치가 거부될 수 있습니다. 이때는 기존 앱을 삭제해야 하는데, 캐시·설정·즐겨찾기가 초기화됩니다.

**Step 3 체크리스트**

- [ ] `local.properties` 생성 (`local.properties.example` 복사)
- [ ] `server/.env` 생성, 홈서버 실행, `/health` 확인
- [ ] 터널 주소 또는 LAN 주소를 `DESK_SERVER_URL`(또는 앱 설정)에 입력
- [ ] `status.json`에 내 데이터 입력
- [ ] `assembleDebug` 성공
- [ ] `adb install -r` 후 실기에서 5탭 확인
- [ ] 앱 설정 화면에서 대중교통 API 키 입력 → 이동 탭에서 실시간 도착 확인

### 3-9. 라즈베리파이4 8GB 홈서버로 이전

2026-12-18부터 관제탑 홈서버는 집 PC 대신 **라즈베리파이4 8GB**(Raspberry Pi OS Lite 64-bit, `aarch64`)에서 돕니다. 집 PC(`cloudflared`·`python`)는 내리고, 집 PC 제어만 라파4가 SSH로 중계합니다.

**무엇이 바뀌었나**

| 항목 | 이전 전 (집 PC) | 이전 후 (라파4) |
| --- | --- | --- |
| 서버 실행 | `start-server.bat`·`start-hidden.ps1` | `systemd` 유닛 `pickle-home-server.service` (`python3 -u server.py`, `:8787`, `Restart=always`) |
| 터널 + 주소 보고 | `start-tunnel.bat` + `start-hidden.ps1`(PowerShell) | `pickle-tunnel.service`(cloudflared `--metrics 127.0.0.1:20241`) + `report-tunnel.sh`(bash, ntfy 보고) |
| 실시간 대시보드 | 없음 | `pi_dash.py` — `/dash`(HTML), `/api/dash`(JSON) |
| 집 PC 카드 | 서버가 곧 집 PC | `homepc_bridge.py` — `/api/pc/*` 요청을 `ssh homepc` → PowerShell로 집 PC에 전달 |
| 외부 대시보드 UI | 없음 | GitHub Pages `https://chorong0130.github.io/dash/` → `/api/dash`를 CORS로 폴링 |

**`pi_dash.py` — `/dash`, `/api/dash`**

- CPU 온도(`vcgencmd`, 실패 시 `thermal_zone0`)·CPU 사용률(`/proc/stat` diff)·RAM·스왑·디스크·업타임·네트워크 속도(`wlan0`/`eth0`/`wg0` diff)·서비스 상태·AdGuard 통계를 모아 JSON으로 돌려주고, 같은 값을 2초/5초 간격으로 그리는 자체 완결 HTML을 `/dash`로 제공합니다(외부 CDN 없음).
- 서비스 타일: `AdGuardHome`, `WireGuard`(`wg-quick@wg0`), `zapret`, `관제탑 서버`(`pickle-home-server`), `터널`(`pickle-tunnel`).
- 두 경로 모두 인증 없이 열리지만 토큰·비밀번호·파일 경로·명령 출력은 담지 않습니다. `/api/dash`만 `Access-Control-Allow-Origin: https://chorong0130.github.io`로 CORS를 열고(`OPTIONS` → 204), 나머지 `/api/*`의 인증·`*` CORS는 그대로입니다.
- AdGuard 통계는 환경변수 `ADGUARD_URL`·`ADGUARD_USER`·`ADGUARD_PASS`가 있을 때만 `/control/stats`를 읽어 표시합니다. 비밀값은 유닛이 아니라 `systemctl edit` 드롭인에만 둡니다.

**`homepc_bridge.py` — 집 PC 카드 되살리기**

- Linux에서 `/api/pc/status`·`/api/pc/monitor/off`·`/api/pc/restart`가 들어오면 `ssh -o BatchMode=yes homepc "powershell -NoProfile -NonInteractive -EncodedCommand ..."`로 집 PC 상태를 읽거나 화면을 끄고 재부팅합니다. Windows에서 돌 때는 기존 로컬 처리 그대로입니다.
- 라파4 `~/.ssh/config`에 `Host homepc`(주소·사용자·키)를 두고 키 인증으로 접속합니다. 재부팅은 `confirm: "RESTART"`와 `dryRun: false`가 있어야만 실행됩니다.
- 응답의 호스트명은 환경변수 `HOME_PC_HOST`(기본 `DESKTOP-EXAMPLE`)를 따릅니다.

**복구 순서(요약)** — 자세한 명령은 [home-server/raspberry-pi/README.md](home-server/raspberry-pi/README.md)

1. Raspberry Pi Imager로 Raspberry Pi OS Lite 64-bit 굽기(SSH·사용자 `pi`·Wi-Fi 사전 설정) → `ssh pi@<라파4 IP>`
2. `/usr/local/bin/cloudflared`(arm64) 설치
3. `server/`의 서버 코드(`server.py`, `pi_dash.py`, `homepc_bridge.py`, `remote_api.py`, `cctv_notify.py`, `commands.json`)와 `home-server/raspberry-pi/`의 유닛 2개·`report-tunnel.sh.example`을 `/home/pi/pickle-home-server/`로 복사
4. 백업에서 비밀값 복원 — `config.json`의 `api_token`(또는 `.env`의 `API_TOKEN`), `data/status.json`, `cctv/`
5. `report-tunnel.sh.example` → `report-tunnel.sh` 복사, `<YOUR_NTFY_TOPIC>`을 자기 토픽으로 바꾸고 `chmod +x`
6. `sudo cp *.service /etc/systemd/system/ && sudo systemctl daemon-reload && sudo systemctl enable --now pickle-home-server pickle-tunnel`
7. `/health`·`/api/dash`·`/dash` 확인, `tunnel-url.txt`의 새 주소가 ntfy로 오는지 확인

---

## 4. 환경변수 & 보안 구조

### 4-1. 무엇이 어디에 저장되나

| 값 | 저장 위치 | 저장소에 올라가나 |
| --- | --- | --- |
| 서버 주소·LAN 주소·API 토큰·ntfy 토픽 | `local.properties` → `BuildConfig` | ❌ (`.gitignore`) |
| 대중교통·Spotify API 키 | `local.properties` → `BuildConfig`, 또는 앱 설정(SharedPreferences) | ❌ |
| 홈서버 API 토큰 원본 | `server/config.json` 또는 `server/.env` | ❌ |
| 실제 관제탑 데이터(잔고·일정) | `server/data/status.json` | ❌ (`status.example.json`만 커밋) |
| 라파4 시스템 환경변수(AdGuard 계정 `ADGUARD_USER`·`ADGUARD_PASS`, `HOME_PC_HOST`) | systemd 드롭인(`systemctl edit`, `chmod 600`) | ❌ |
| 터널 주소·PC 이름·폴더 경로 | `home-server/tunnels.json` | ❌ (`tunnels.example.json`만 커밋) |
| 평문 HTTP 예외 호스트 | 빌드 시 생성되는 `network_security_config.xml` | ❌ (생성물) |
| 예시 값 | `*.example.*`, `README.md` | ✅ (전부 가짜 값) |

### 4-2. `.gitignore`가 막는 것

```
local.properties      .env / .env.*      *.jks *.keystore
server/config.json    server/.env        server/data/status.json
status.json           home-server/tunnels.json
home-server/tunnel-alert.json            home-server/*.log
```

### 4-3. 푸시 전에 반드시 확인할 것

```bash
# 1) 추적 중인 파일에 실제 주소·토큰·개인정보가 없는지
git grep -nE "192\.168\.|100\.[0-9]+\.[0-9]+\.[0-9]+|trycloudflare|ntfy\.sh/|Bearer [A-Za-z0-9_-]{10,}|@gmail\.com"

# 2) 실수로 스테이징된 파일 확인
git status --short

# 3) 히스토리까지 확인 (이미 커밋된 경우)
git log -p | grep -nE "trycloudflare|Bearer [A-Za-z0-9_-]{10,}|192\.168\." | head
```

과거 커밋에 값이 들어갔다면, 파일만 지우는 것으로는 부족합니다(히스토리에 남습니다). 이 저장소는 **orphan 브랜치로 새 히스토리를 만들어** 공개했습니다.

```bash
git checkout --orphan clean-main
git add -A
git commit -m "chore: 공개용 초기 커밋 (민감정보 분리)"
git branch -M clean-main main
git push --force origin main
```

> 값을 한 번이라도 원격에 올렸다면 **토큰·API 키를 재발급**하세요. 히스토리에서 지워도 이미 노출된 값은 노출된 것입니다.

### 4-4. 이 앱의 보안 설계

- **읽기 API는 공개**입니다. 터널 주소를 아는 사람은 토큰 없이 `status.json`을 볼 수 있습니다. 그래서 실제 데이터에는 잔고 **요약**만 넣고, 계좌번호·비밀번호·주민등록번호는 넣지 않는 것을 전제로 했습니다. (원격 브리지 API는 토큰 없이는 전부 거부됩니다.)
- **실시간 대시보드(`/dash`, `/api/dash`)도 인증 없이 열리지만** 토큰·비밀번호·파일 경로·명령 출력 없이 온도·CPU·RAM·트래픽·서비스 상태 수치만 돌려줍니다. `/api/dash`의 CORS는 `https://chorong0130.github.io` 하나에만 열려 있습니다.
- **쓰기 API는 Bearer 토큰** + `hmac.compare_digest` 상수 시간 비교.
- **원격 브리지 기본값은 안전 모드**: 허용 폴더 밖으로 나가지 못하고, `commands.json`에 등록된 명령만 `shell=False`로 실행합니다. 임의 쉘(`/api/shell`)은 `allow_shell: true`를 직접 켜야 열립니다. **이 토큰은 곧 PC 제어권**이니 자유 실행 모드는 신뢰할 수 있는 네트워크에서 짧게만 쓰세요.
- **평문 HTTP 차단**: 앱은 HTTPS만 허용하고, 예외는 서울시 API 2개 호스트와 (설정한 경우) 집 LAN IP뿐입니다.
- **카메라**: 부재중 방범 감시 중 움직임이 감지될 때만 JPEG 1장을 홈서버(라파4)로 보냅니다(외부 클라우드 없음).
- **Quick Tunnel 주소는 재시작하면 바뀝니다.** 상시 운영에는 정식 Cloudflare Tunnel + 도메인이 맞습니다.

**AI에게 코드를 받았다면, 커밋 전에 이 한 줄을 습관으로:**

```bash
git grep -nE "https?://|token|key|@|192\.168" -- . | grep -v example
```

---

## 부록 A. 트러블슈팅

### A-1. 앱이 실행하자마자 죽는 문제 — 테마와 WindowInsets 초기화 순서

| | 내용 |
| --- | --- |
| **증상** | 실기기에서 앱 실행 즉시 종료. 에뮬레이터에서는 재현되지 않음 |
| **원인** | ① `themes.xml`에 존재하지 않는 폰트 패밀리(`sans`)를 `fontFamily`로 지정 → 리소스 인플레이트 단계에서 실패 ② `MainActivity`에서 `setContent` 이전에 `WindowInsetsControllerCompat`을 참조해 `lateinit` 초기화 전 접근 |
| **해결** | 테마를 `android:style/Theme.Material.NoActionBar` 기반으로 정리하고 색·배경만 지정. 컨트롤러는 `onCreate`에서 **다른 무엇보다 먼저** 생성 |
| **배운 것** | Compose 크래시처럼 보여도 실제 원인은 XML 리소스·생명주기 초기화 순서인 경우가 많습니다. 스택트레이스 첫 프레임이 `Resources`/`WindowInsets`면 Compose 코드보다 테마와 시작 순서를 먼저 봅니다 |

### A-2. `usesCleartextTraffic=false`에서 서울시 API만 허용하기

| | 내용 |
| --- | --- |
| **증상** | 앱 전체를 HTTPS 전용으로 잠갔더니, HTTP만 제공하는 서울시 버스·지하철 API가 차단됨 |
| **확인** | `http://ws.bus.go.kr` → 401(정상 도달, 키 문제) / `https://ws.bus.go.kr` → 타임아웃. 즉 HTTPS로는 서비스 자체가 불가 |
| **해결** | `network_security_config`에서 **두 호스트에만** `cleartextTrafficPermitted="true"`를 주고 나머지는 HTTPS 전용 유지. TAGO는 HTTPS가 되므로 `https://apis.data.go.kr` 사용 |
| **배운 것** | "전체 허용/전체 차단"의 이분법 대신 **호스트 단위 예외**로 공격면을 최소화합니다. 이 프로젝트는 그 예외 파일을 빌드 시 생성해 개인 IP가 저장소에 남지 않게 했습니다 |

### A-3. 그 밖의 결정들

| 결정 | 대안 | 선택 이유 |
| --- | --- | --- |
| OkHttp/Retrofit/Hilt/Room 미사용 | 표준 라이브러리 도입 | APK 크기와 의존성 최소화. HTTP는 `HttpURLConnection`, JSON은 `org.json`, 상태는 Compose `StateFlow`로 충분 |
| 앱의 상태 URL은 **HTTPS만** | HTTP 허용 | 값에 잔고·일정이 들어가므로 평문 전송을 코드 수준에서 차단 |
| 체크 상태는 기기 로컬 저장 | 서버에 즉시 쓰기 | 네트워크 단절 시에도 조작이 즉시 반영. 서버 갱신은 토큰을 가진 쪽(PC·자동화)이 담당 |
| 서버는 표준 라이브러리만 | FastAPI/Flask | 홈서버에 런타임을 하나 더 관리하지 않기 위해. 라즈베리파이4에서도 `apt install` 없이 그대로 돕니다 |

---

## 부록 B. 홈서버 API

| 메서드 | 경로 | 인증 | 기능 |
| --- | --- | --- | --- |
| GET | `/status.json`, `/api/status` | 불필요 | 관제탑 전체 데이터 조회 |
| GET | `/health` | 불필요 | 서버 상태·갱신 시각 |
| GET | `/dash`, `/api/dash` | 불필요 (`/api/dash`는 CORS `https://chorong0130.github.io` 한정) | 라파4 실시간 대시보드 HTML·통계 JSON(`pi_dash.py`, `Cache-Control: no-store`) |
| POST | `/api/status` | Bearer | 전체 데이터 교체 (`phone_at_home` 귀가 보고 포함) |
| POST | `/api/wake-alarm` | Bearer | 기상 알람 `wakeAlarm`만 원자적 병합 (`enabled`, `prepMinutes`, `departureDate`, `departureTime`, `departMillis`, `skippedDate`) |
| POST | `/api/pc/status`, `/api/pc/monitor/off`, `/api/pc/restart` | Bearer | 집 PC 상태·화면 끄기·재시작. Linux(라파4)에서는 `homepc_bridge.py`가 `ssh homepc`로 중계(Windows에서는 로컬 처리) |
| PATCH | `/api/checklist` | Bearer | 체크리스트 항목만 수정(`checked`/`toggle`) |
| GET | `/api/system` | Bearer | PC 상태(OS·CPU·메모리·디스크·가동 시간) |
| GET | `/api/files`, `/api/file` | Bearer | 허용 폴더 내 목록·읽기 |
| POST | `/api/file` | Bearer | 허용 폴더 내 쓰기(원자적 교체) |
| POST | `/api/run` | Bearer | `commands.json` 화이트리스트 명령 실행 |
| GET | `/api/screenshot` | Bearer | 화면 캡처 PNG(Windows) |
| POST | `/api/shell` | Bearer + 자유 실행 모드 | 임의 쉘 명령(기본값 차단) |

```bash
curl -X PATCH https://<발급주소>.trycloudflare.com/api/checklist \
  -H "Authorization: Bearer $API_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"key":"desk_chk_example1","checked":true}'
```

토큰 결정 우선순위: `API_TOKEN` 환경변수 → `server/.env` → `server/config.json` → 자동 생성(`secrets.token_urlsafe(32)`).
자세한 내용은 [server/README.md](server/README.md)를 참고하세요.

---

## 부록 C. 프로젝트 구조

```
pickle-desk-app/
├── app/src/main/
│   ├── java/com/suin/pickledesk/
│   │   ├── MainActivity.kt              몰입 모드·권한·리포지토리 조립
│   │   ├── data/
│   │   │   ├── StatusModels.kt          status.json 모델·파서(부분 필드 허용)
│   │   │   ├── StatusRepository.kt      원격/캐시/내장 3단 폴백
│   │   │   ├── ServerResolver.kt        서버 후보 탐색(설정→LAN→캐시→ntfy)
│   │   │   ├── WeatherRepository.kt     Open-Meteo
│   │   │   ├── CalendarRepository.kt    Instances 조회·Events 삽입
│   │   │   ├── CustomItemsRepository.kt 내 D-Day 영구 저장(v1.2.1에서 UI 제거)
│   │   │   ├── HomeWifiService.kt       집 Wi-Fi 감지 → phone_at_home 자동 보고(v1.2.2, 폰 전용)
│   │   │   ├── TransitRepository.kt     버스·지하철·TAGO·일정 매칭
│   │   │   ├── WakeAlarmScheduler.kt    기상 시각 계산·단일 알람 예약·상태
│   │   │   ├── WakeAlarmPlanner.kt      어떤 일정을 잡을지 계산·재예약
│   │   │   ├── WakeAlarmReceiver.kt     알람 수신·포그라운드 알람 서비스·알림
│   │   │   ├── CctvRepository.kt        부재중 방범(CameraX·BT 근접)
│   │   │   ├── SpotifyAuthManager.kt    OAuth PKCE (Client Secret 없음)
│   │   │   ├── SpotifyRepository.kt     현재/최근 재생·재생 제어
│   │   │   └── Prefs.kt                 설정·캐시·토큰 저장
│   │   ├── media/                       NotificationListenerService·로컬 MediaSession
│   │   └── ui/                          Dashboard·Calendar·Transit·WakeAlarm·Cctv·Settings
│   ├── assets/status.example.json       내장 기본 데이터(BUILT-IN)
│   └── res/                             색·문자열·아이콘
├── server/                              홈서버 (Python 표준 라이브러리만 · 라파4/집 PC 공용)
│   ├── server.py                        :8787 · 관제탑 API + 원격 API 라우팅·인증 + /dash, /api/dash
│   ├── pi_dash.py                       라파4 실시간 대시보드 통계·HTML (/api/dash, /dash)
│   ├── homepc_bridge.py                 Linux에서 /api/pc/* → ssh homepc 브리지
│   ├── remote_api.py                    원격 PC 브리지(상태·파일·명령·화면)
│   ├── cctv_notify.py                   CCTV 감지 ntfy 알림
│   ├── commands.json                    실행 허용 명령 화이트리스트
│   ├── start-server.bat                 Python 확인 → 서버 실행(Windows)
│   ├── start-tunnel.bat                 cloudflared Quick Tunnel 실행(Windows)
│   ├── .env.example                     API_TOKEN 예시
│   ├── data/status.example.json         예시 데이터(없으면 서버가 자동 생성)
│   └── README.md                        실행·API·원격 브리지 문서
├── home-server/                         무인 실행 + ntfy 자동 보고 (선택)
│   ├── start-hidden.ps1 / switch-live.ps1 / tunnels.example.json   집 PC(Windows)
│   └── raspberry-pi/                    라파4 8GB 복구 세트
│       ├── pickle-home-server.service   :8787 systemd 유닛
│       ├── pickle-tunnel.service        cloudflared quick tunnel + report-tunnel.sh
│       ├── report-tunnel.sh.example     ntfy 주소 보고 스크립트(<YOUR_NTFY_TOPIC> 치환용)
│       └── README.md                    라파4 설치·복구·환경변수
├── local.properties.example             주소·토큰·API 키 예시
└── README.md
```

---

## 부록 D. 한계와 다음 단계

**솔직한 한계**

- 서버의 **읽기 API는 공개**입니다(터널 주소를 아는 사람). 그래서 실제 데이터에는 민감 정보를 넣지 않는 전제로 설계했습니다. 실시간 대시보드(`/dash`, `/api/dash`)도 인증 없이 열리지만 시스템 수치만 담습니다.
- **Quick Tunnel 주소는 재시작하면 바뀝니다.** 앱은 캐시·ntfy로 폴백하지만, 상시 운영에는 정식 터널 + 도메인이 필요합니다. 라파4에서도 `report-tunnel.sh`가 새 주소를 ntfy로 보고합니다.
- 체크 상태는 **기기 로컬**에 있어 서버·다른 기기와 자동으로 합쳐지지 않습니다.
- 부재중 방범은 **블루투스 연결 상태**로 판단하므로, 폰 배터리가 나가도 감시가 시작됩니다.
- 실기기 상시 운영 시 **발열·번인**은 장기 관찰이 필요한 영역입니다.

**다음 단계**

- 정식 Cloudflare Tunnel + 도메인으로 고정 주소 확보
- 체크 상태의 서버 합치기(충돌 해결 규칙 포함)
- 실기기 장기 운영 로그(발열·메모리) 수집

---

<div align="center">

**개인 프로젝트 · 2026.12**
`Kotlin` · `Jetpack Compose` · `CameraX` · `Python` · `Cloudflare Tunnel` · `LineageOS`

</div>
