# 피클 관제탑 홈서버

Pickle Home Server v1.0

집에 있는 Windows PC를 개인 관제탑 서버로 사용할 수 있는 프로그램입니다.

휴대폰, 태블릿, 노트북 등 여러 기기에서 동일한 관제탑 데이터를 읽고 체크리스트를 수정할 수 있습니다.

Python 표준 라이브러리만 사용합니다.
pip install, Node.js, 별도의 데이터베이스는 필요하지 않습니다.

## 1. 실행 환경

- Windows 10 또는 Windows 11
- Python 3.8 이상
- 인터넷 연결
- cloudflared (외부 접속이 필요한 경우)
- 기본 서버 포트: 8787

## 2. 프로젝트 구성

    pickle-home-server/
    ├── server.py
    ├── pi_dash.py          (라파4 실시간 대시보드 통계·HTML: /dash, /api/dash)
    ├── homepc_bridge.py    (Linux에서 /api/pc/* → ssh homepc 브리지)
    ├── remote_api.py
    ├── cctv_notify.py      (CCTV 감지 ntfy 알림)
    ├── commands.json
    ├── start-server.bat
    ├── start-tunnel.bat
    ├── README.md
    └── data/
        └── status.json

최초 실행 시 API 토큰이 설정되어 있지 않으면 config.json 파일이 자동으로 생성됩니다.

`remote_api.py`는 원격 PC 브리지(파일·명령·화면) 모듈이고, `commands.json`은 그 안에서
실행을 허용할 명령 목록입니다. 이 두 파일이 없어도 관제탑(status.json) 기능은 그대로 동작합니다.

data/status.json 파일이 없어도 서버가 초기 샘플 데이터를 자동으로 생성합니다.

Python 파일과 배치 파일은 UTF-8 인코딩으로 저장하세요.
배치 파일은 UTF-8 BOM 없이 저장하는 것을 권장합니다.

## 3. 서버 실행 방법: 딱 3단계

### 1단계. Python 설치 확인

명령 프롬프트(CMD)를 열고 다음 명령어를 입력하세요.

    python --version

또는 다음 명령어를 입력하세요.

    py -3 --version

Python 3.8 이상이 표시되면 준비 완료입니다.

설치되어 있지 않다면 아래 홈페이지에서 설치하세요.

https://www.python.org/downloads/windows/

설치할 때 Add Python to PATH 항목을 체크하세요.

### 2단계. 홈서버 실행

start-server.bat 파일을 더블클릭하세요.

서버가 시작되면 다음 주소가 표시됩니다.

    http://localhost:8787

최초 실행 시 생성되는 API 토큰을 복사해 두세요.

이미 토큰이 생성되어 있다면 config.json에서 확인할 수 있습니다.

웹브라우저에서 다음 주소를 열어 정상 작동 여부를 확인하세요.

    http://localhost:8787/health

관제탑 전체 데이터는 다음 주소에서 확인할 수 있습니다.

    http://localhost:8787/status.json

서버를 사용하는 동안 실행 창을 닫지 마세요.

### 3단계. 외부 접속 터널 실행

cloudflared가 설치되어 있지 않다면 PowerShell 또는 CMD에서 다음 명령어를 실행하세요.

    winget install --id Cloudflare.cloudflared

설치가 완료되면 start-tunnel.bat 파일을 더블클릭하세요.

터널 실행 전에 반드시 start-server.bat이 실행 중이어야 합니다.

콘솔에 trycloudflare.com으로 끝나는 HTTPS 주소가 표시됩니다.

주소 형식:

    https://발급된주소.trycloudflare.com

휴대폰 브라우저에서 발급된 주소 뒤에 /status.json을 붙여 접속하세요.

    https://발급된주소.trycloudflare.com/status.json

관제탑 앱의 서버 주소에는 /status.json을 제외한 기본 HTTPS 주소를 입력하세요.

터널을 사용하는 동안 서버 창과 터널 창을 모두 열어 두세요.

## 4. API 토큰 확인 및 설정

API 토큰은 데이터를 수정할 때 필요한 비밀번호입니다.

별도의 토큰을 설정하지 않으면 서버가 안전한 무작위 토큰을 생성합니다.

기본 저장 위치:

    pickle-home-server/config.json

파일 형식:

    {
      "api_token": "자동으로_생성된_API_토큰"
    }

토큰을 관제탑 앱의 API 토큰 설정에 입력하세요.

토큰은 다음 순서로 결정됩니다.

1. Windows 환경변수 API_TOKEN
2. 서버 폴더의 .env 파일
3. config.json 파일
4. 신규 토큰 자동 생성

직접 토큰을 설정하려면 서버 폴더에 .env 파일을 만들 수 있습니다.

    API_TOKEN=직접설정한충분히길고안전한토큰

토큰 설정을 변경한 후에는 서버를 다시 시작하세요.

config.json과 .env 파일을 다른 사람에게 공개하지 마세요.

## 5. 같은 와이파이에서 접속하기

집에서 휴대폰과 PC가 같은 공유기에 연결되어 있다면 Cloudflare Tunnel 없이도 접속할 수 있습니다.

PC에서 명령 프롬프트를 열고 다음 명령어를 실행하세요.

    ipconfig

현재 사용 중인 네트워크 어댑터의 IPv4 주소를 확인하세요.

예를 들어 PC의 IPv4 주소가 192.168.0.10이라면 다음 주소를 사용합니다.

    http://192.168.0.10:8787

휴대폰 브라우저에서 다음 주소를 열어 확인하세요.

    http://192.168.0.10:8787/status.json

관제탑 앱의 서버 주소에도 동일한 기본 주소를 입력하면 됩니다.

Windows 방화벽에서 Python의 네트워크 접근 허용 창이 표시되면 개인 네트워크 접근을 허용하세요.

접속할 수 없다면 Windows Defender 방화벽에서 TCP 8787 포트의 인바운드 연결을 개인 네트워크에 한해 허용하세요.

Cloudflare Tunnel을 사용하기 위해 공유기의 포트포워딩을 설정할 필요는 없습니다.

## 6. API 목록

| 메서드 | 주소 | 인증 | 기능 |
|---|---|---|---|
| GET | /status.json | 불필요 | 전체 관제탑 데이터 조회 |
| GET | /api/status | 불필요 | 전체 관제탑 데이터 조회 |
| GET | /health | 불필요 | 서버 상태 및 갱신 시각 조회 |
| POST | /api/status | 필요 | 전체 관제탑 데이터 교체 |
| PATCH | /api/checklist | 필요 | 체크리스트 항목 수정 |
| OPTIONS | 모든 경로 | 불필요 | CORS 사전 요청 처리 |

원격 PC 브리지 API(`/api/info`, `/api/system`, `/api/files`, `/api/file`, `/api/run`,
`/api/shell`, `/api/screenshot`)는 **전부 토큰이 필요**하며 15장에서 설명합니다.

모든 응답은 CORS를 지원합니다. (예외: `/api/dash`는 허용 Origin을 `https://chorong0130.github.io` 하나로 좁헔습니다. 아래 6.1 참고)

### 6.1 라즈베리파이4 홈서버 확장 (2026-12)

서버가 Linux(라즈베리파이4 8GB, Raspberry Pi OS Lite 64-bit)에서 돌 때를 위한 추가 모듈과 라우트입니다. Windows에서는 기존 동작이 그대로 유지됩니다.

- `pi_dash.py` — `GET /dash`(자체 완결 HTML)와 `GET /api/dash`(JSON)로 CPU 온도·사용률, RAM·스왑, 디스크, 업타임, 네트워크 속도, systemd 서버스 5종(`AdGuardHome`, `wg-quick@wg0`, `zapret`, `pickle-home-server`, `pickle-tunnel`) 상태, AdGuard Home 통계를 제공합니다. 두 경로 모두 토큰 없이 열리지만 민감 정보는 담지 않습니다.
- `/api/dash` CORS — 이 경로와 `OPTIONS /api/dash`에만 `Access-Control-Allow-Origin: https://chorong0130.github.io`(Vary: Origin, GET·OPTIONS, Content-Type)를 적용합니다. 다른 `/api/*`의 인증과 `*` CORS는 바뀌지 않습니다.
- AdGuard Home 통계 — 환경변수 `ADGUARD_URL`(기본 `http://127.0.0.1`)·`ADGUARD_USER`·`ADGUARD_PASS`가 모두 있을 때만 `/control/stats`를 호출합니다. `pi_dash.py`와 `homepc_bridge.py`는 `.env`가 아니라 **프로세스 환경변수**(`os.environ`)를 읽으므로, 라파4에서는 `sudo systemctl edit pickle-home-server` 드롭인(`chmod 600`)에 넣으세요.
- `homepc_bridge.py` — Linux에서 `POST /api/pc/status`·`/api/pc/monitor/off`·`/api/pc/restart`(Bearer)가 들어오면 `ssh -o BatchMode=yes homepc "powershell -NoProfile -NonInteractive -EncodedCommand …"`로 집 PC를 원격 조회·제어합니다. 표시 호스트명은 `HOME_PC_HOST`(기본 `DESKTOP-EXAMPLE`). 라파4의 `~/.ssh/config`에 `Host homepc` 항목(키 인증)이 있어야 합니다.
- systemd 유닛과 터널 주소 보고 스크립트(`report-tunnel.sh.example`)는 `home-server/raspberry-pi/`에 있고, 설치·복구 절차는 [`home-server/raspberry-pi/README.md`](../home-server/raspberry-pi/README.md)에 정리했습니다.

데이터 응답은 캐시되지 않도록 설정되어 있습니다.

쓰기 요청의 최대 본문 크기는 1MB입니다.

## 7. 체크리스트 수정 방법

요청 메서드:

    PATCH

요청 주소:

    /api/checklist

요청 헤더:

    Authorization: Bearer 실제_API_토큰
    Content-Type: application/json

체크리스트 완료 처리:

    {
      "key": "desk_chk_example1",
      "checked": true
    }

체크리스트 미완료 처리:

    {
      "key": "desk_chk_example1",
      "checked": false
    }

체크리스트 상태 반전:

    {
      "key": "desk_chk_example1",
      "toggle": true
    }

checked와 toggle은 동시에 사용할 수 없습니다.

서버에 존재하지 않는 key를 요청하면 다음 오류를 반환합니다.

HTTP 404:

    {
      "ok": false,
      "error": "unknown key"
    }

수정에 성공하면 갱신된 status.json 전체가 반환됩니다.

여러 기기에서 동시에 체크리스트를 수정해도 파일 잠금을 통해 읽기, 수정, 저장 과정이 순서대로 처리됩니다.

네트워크 오류로 요청을 재시도할 때는 toggle보다 checked를 직접 지정하는 것을 권장합니다.

toggle 요청이 중복 실행되면 체크 상태가 다시 반전될 수 있기 때문입니다.

## 8. 전체 데이터 수정

다음 API를 사용합니다.

    POST /api/status

요청 헤더:

    Authorization: Bearer 실제_API_토큰
    Content-Type: application/json

요청 본문에는 관제탑 전체 JSON 데이터를 넣어야 합니다.

서버는 기존 데이터를 요청 본문으로 완전히 교체합니다.

일부 항목만 보내면 기존의 다른 항목들이 삭제될 수 있으므로 주의하세요.

체크리스트만 수정할 때는 PATCH /api/checklist 사용을 권장합니다.

전체 갱신 요청은 마지막으로 저장된 요청을 기준으로 반영됩니다.

## 9. 데이터 저장 및 동기화

모든 데이터는 다음 파일에 저장됩니다.

    data/status.json

서버가 데이터를 수정하면 다음 항목도 자동으로 갱신됩니다.

- updated_at: 한국 시간 기준 ISO8601
- updated_label: 월/일 시:분 형식

저장할 때는 임시 파일인 status.json.tmp를 먼저 작성합니다.

작성 완료 후 기존 status.json 파일을 원자적으로 교체합니다.

서버를 종료하거나 PC를 재부팅해도 저장된 데이터는 유지됩니다.

다른 기기에서 변경된 내용을 확인하려면 관제탑 앱이 GET /status.json 또는 GET /api/status를 다시 호출해야 합니다.

자동 갱신 기능이 필요하면 앱에서 주기적으로 데이터를 조회하도록 설정하세요.

권장 조회 주기는 3초에서 10초 사이입니다.

## 10. 서버 포트 변경

기본 포트는 8787입니다.

CMD에서 다음과 같이 다른 포트를 지정할 수 있습니다.

    set PORT=8888
    start-server.bat

이 경우 서버 주소는 다음과 같습니다.

    http://localhost:8888

Cloudflare Tunnel도 변경한 포트에 맞춰 직접 실행해야 합니다.

    cloudflared tunnel --url http://localhost:8888

기본 start-tunnel.bat은 8787 포트를 사용합니다.

## 11. 24시간 운영 시 주의사항

Windows 설정에서 PC가 자동으로 절전 모드에 들어가지 않도록 변경하세요.

화면이 꺼지는 것은 괜찮지만 PC가 절전 모드에 들어가면 서버에 접속할 수 없습니다.

Windows 업데이트로 PC가 재부팅되면 서버와 터널을 다시 실행해야 합니다.

자동 실행이 필요하다면 Windows 시작프로그램 또는 작업 스케줄러에 배치 파일을 등록할 수 있습니다.

중요한 데이터는 정기적으로 백업하세요.

백업 권장 파일:

- data/status.json
- config.json
- .env (직접 생성한 경우)

## 12. 자주 발생하는 문제

| 증상 | 원인 | 해결 방법 |
|---|---|---|
| Python을 찾을 수 없음 | Python 미설치 또는 PATH 미등록 | Python 3.8 이상 설치 및 PATH 설정 |
| 서버 시작 실패 | 8787 포트를 다른 프로그램이 사용 중 | 해당 프로그램 종료 또는 PORT 변경 |
| cloudflared를 찾을 수 없음 | cloudflared 미설치 | winget install --id Cloudflare.cloudflared 실행 |
| 외부 접속 시 502 오류 | 로컬 서버가 실행되지 않았거나 포트가 다름 | start-server.bat 실행 및 포트 확인 |
| HTTP 401 오류 | API 토큰 누락 또는 불일치 | API 토큰 및 Authorization 헤더 확인 |
| HTTP 400 오류 | 잘못된 JSON 또는 요청 형식 | 요청 본문 및 자료형 확인 |
| HTTP 404 오류 | 잘못된 API 경로 또는 체크리스트 key | API 주소와 key 확인 |
| HTTP 413 오류 | 요청 본문이 1MB 초과 | JSON 데이터 크기 축소 |
| HTTP 500 오류 | 파일 읽기 또는 저장 실패 | status.json 유효성 및 파일 쓰기 권한 확인 |
| 같은 와이파이에서 접속 불가 | 방화벽 차단 또는 네트워크 분리 | 개인 네트워크 방화벽과 PC IP 확인 |
| 외부 접속 주소가 변경됨 | 임시 Cloudflare Tunnel 재시작 | 새 HTTPS 주소를 앱에 입력 |
| 다른 기기에 수정 내용이 표시되지 않음 | 앱이 데이터를 다시 조회하지 않음 | 새로고침 또는 주기적인 GET 요청 구현 |

8787 포트를 사용하는 프로그램을 확인하려면 CMD에서 다음 명령어를 실행하세요.

    netstat -ano | findstr :8787

## 13. 보안 및 운영 안내

이 서버는 읽기 요청을 공개하고 쓰기 요청만 API 토큰으로 보호합니다.

외부 터널 주소를 알고 있는 사람은 토큰 없이 status.json을 조회할 수 있습니다.

주민등록번호, 계좌번호, 비밀번호, 상세 금융정보 등 민감한 개인정보를 저장하지 마세요.

API 토큰을 URL의 쿼리 문자열에 포함하지 마세요.

공용 네트워크에서 데이터를 수정할 때는 HTTPS 터널 주소를 사용하는 것을 권장합니다.

Cloudflare Quick Tunnel의 주소는 터널을 재시작하면 변경될 수 있습니다.

고정 주소와 장기적인 안정성이 필요하면 정식 Cloudflare Tunnel 및 사용자 도메인 연결을 권장합니다.

공유기의 포트포워딩을 통해 서버를 직접 인터넷에 노출하지 마세요.

원격 PC 브리지(15장)는 파일·명령·화면까지 다루므로 관제탑 데이터보다 위험합니다.
기본값은 안전 모드(허용 폴더 + 화이트리스트 명령)이고, 자유 실행 모드는 직접 켜야만 열립니다.
토큰이 곧 PC 제어권이므로 `config.json`·`.env`를 다른 사람과 공유하지 마세요.

## 14. 서버 종료 방법

먼저 Cloudflare Tunnel 실행 창에서 Ctrl+C를 누르세요.

그다음 홈서버 실행 창에서 Ctrl+C를 누르세요.

저장된 데이터는 다음 실행에서도 그대로 유지됩니다.

## 15. 원격 PC 브리지 (파일·명령·화면)

집 PC를 밖에서 확인하고 조작하기 위한 API입니다. **관제탑 데이터 조회와 달리 모든 경로가
`Authorization: Bearer <API 토큰>`을 요구**합니다. 서버 시작 화면에 현재 모드가 표시됩니다.

### 15.1 기본값은 안전 모드입니다 (`allow_shell: false`)

| 항목 | 안전 모드(기본) | 자유 실행 모드(직접 켤 때만) |
|---|---|---|
| 파일 접근 | `allowed_root` 폴더 **안에서만**, 상대 경로만 | 제한 없음(드라이브 전체), 절대 경로 허용 |
| `POST /api/run` | `commands.json` 화이트리스트만, 추가 인자 금지 | 화이트리스트 + 추가 인자 허용 |
| `POST /api/shell` | **차단(403)** | 허용(타임아웃 60초, 최대 120초) |
| `GET /api/files?path=/` | 거부(403) | 드라이브/루트 목록 |

안전 모드에서 막는 것:

- `..` 상위 이동, 절대 경로, 드라이브 문자(`C:`), UNC(`\\server\share`)
- 허용 루트 밖을 가리키는 심볼릭 링크(실경로 기준 검사)
- 등록되지 않은 명령, 화이트리스트 명령의 임의 추가 인자(PowerShell 우회 방지)
- Windows에서 `.exe`/`.com`이 아닌 실행 파일(배치·스크립트)

### 15.2 API 목록 (모두 토큰 필요)

| 메서드 | 주소 | 기능 |
|---|---|---|
| GET | `/api/info` | 브리지 설정 상태(허용 루트·명령 수·모드) |
| GET | `/api/system` | OS·CPU·메모리·디스크·가동 시간 |
| GET | `/api/files?path=.` | 폴더 목록(디렉터리 먼저, 이름순) |
| GET | `/api/file?path=메모.txt` | 파일 읽기(UTF-8 또는 base64, 최대 1MB) |
| GET | `/api/commands` | 화이트리스트 명령 목록 |
| GET | `/api/screenshot` | 화면 캡처 PNG(base64, Windows 전용) |
| POST | `/api/file/write` | 파일 쓰기(임시 파일 + 원자적 교체) |
| POST | `/api/run` | 화이트리스트 명령 실행 |
| POST | `/api/shell` | 임의 쉘 명령 실행(자유 실행 모드에서만) |
| POST | `/api/cctv/event` | 부재중 방범 감시 이벤트 저장(JPEG + JSONL) |

`/api/file/read`, `/api/file`(POST)도 같은 기능의 별칭으로 동작합니다.

### 15.2.1 부재중 방범 감시 저장 (`POST /api/cctv/event`)

관제탑 앱이 움직임을 감지하면 JPEG 스냅샷과 로그를 이 주소로 보냅니다.
인증(Bearer 토큰)이 필요하며, 본문은 JSON입니다.

```json
{
  "timestamp": 1765412345678,
  "score": 0.13,
  "note": "움직임 감지",
  "imageBase64": "/9j/4AAQSkZJRg..."
}
```

- `timestamp`: 촬영 시각(밀리초 UNIX 시간 또는 ISO8601 문자열)
- `score`: 감지 강도 0.0 ~ 1.0
- `note`: 짧은 메모(최대 500자)
- `imageBase64`: JPEG(최대 2MB, `FF D8`로 시작)

저장 결과:

```
C:\Users\<사용자>\Desktop\pickle-home-server\
└─ cctv\
   └─ 2026-12-11\
      ├─ 012345_678.jpg
      └─ events.jsonl
```

`events.jsonl`에는 Base64 원문을 남기지 않고
`timestamp`, `score`, `note`, `image`(상대 경로), `bytes`, `receivedAt`만 한 줄씩 기록합니다.
이미지는 임시 파일에 쓴 뒤 원자적으로 교체하고, JSONL도 기존 내용 뒤에
한 줄을 붙인 임시 파일로 교체합니다.

응답 예:

```json
{
  "ok": true,
  "saved": "cctv/2026-12-11/012345_678.jpg",
  "bytes": 42123,
  "eventsFile": "cctv/2026-12-11/events.jsonl"
}
```

### 15.3 설정 파일

`config.json`(서버 폴더, 첫 실행 시 자동 생성)에 값을 더합니다.

```json
{
  "api_token": "자동 생성된 토큰",
  "allowed_root": "C:\\Users\\suin\\Documents\\pickle-shared",
  "allow_shell": false
}
```

환경변수로도 지정할 수 있습니다(환경변수가 설정 파일보다 우선).

| 환경변수 | 의미 | 기본값 |
|---|---|---|
| `PICKLE_ALLOWED_ROOT` | 안전 모드에서 접근을 허용할 폴더 | 없음(파일 API 비활성) |
| `PICKLE_ALLOW_SHELL` | `true`/`1`/`yes`/`on`일 때만 자유 실행 모드 | `false` |
| `PICKLE_COMMANDS_FILE` | 명령 목록 파일 경로 | `commands.json` |

`allowed_root`를 비워 두면 파일 API는 `503 no_allowed_root`를 돌려주고,
`commands.json`이 없으면 `/api/run`만 비활성화됩니다.

### 15.4 `commands.json` — 화이트리스트

```json
{
  "commands": {
    "pc_info":     { "description": "PC 이름·OS·메모리 요약", "argv": ["powershell", "-NoProfile", "-Command", "..."], "timeout": 20 },
    "disk_free":   { "description": "드라이브 여유 공간",     "argv": ["powershell", "-NoProfile", "-Command", "..."], "timeout": 15 },
    "adb_devices": { "description": "연결된 안드로이드 기기",  "argv": ["adb", "devices"], "timeout": 10 },
    "network":     { "description": "IP·DNS 설정",            "argv": ["powershell", "-NoProfile", "-Command", "..."], "timeout": 15 }
  }
}
```

- `argv`는 **리스트**이며 `shell=False`로 실행됩니다. 문자열 하나를 통째로 넣지 마세요.
- `timeout`은 최대 60초입니다.
- 진단·조회 성격의 명령만 넣으세요. 삭제·종료·재부팅·레지스트리 변경은 화이트리스트에 넣으면 안 됩니다.

### 15.5 사용 예시

```bash
TOKEN="발급된_API_토큰"
BASE="https://발급된주소.trycloudflare.com"

# PC 상태
curl -H "Authorization: Bearer $TOKEN" "$BASE/api/system"

# 폴더 목록 / 파일 읽기
curl -H "Authorization: Bearer $TOKEN" "$BASE/api/files?path=문서"
curl -H "Authorization: Bearer $TOKEN" "$BASE/api/file?path=문서\\메모.txt"

# 파일 쓰기 (원자적 교체, 상위 폴더 자동 생성)
curl -X POST "$BASE/api/file/write" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"path":"문서\\메모.txt","content":"내용","create_dirs":true}'

# 화이트리스트 명령
curl -X POST "$BASE/api/run" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"name":"disk_free"}'

# 자유 실행 모드에서만
curl -X POST "$BASE/api/shell" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"command":"dir C:\\Users","timeout":30}'
```

### 15.6 자유 실행 모드 켜기 (권장하지 않음)

정말 필요할 때만, 남는 PC에서 직접 켭니다. 두 방법 중 하나입니다.

1. `config.json`에 `"allow_shell": true`를 넣고 서버를 다시 시작
2. 명령 창에서 `set PICKLE_ALLOW_SHELL=true` 후 `start-server.bat` 실행

켜면 다음이 열립니다.

- `POST /api/shell` — 임의 쉘 명령(`cmd.exe`) 실행, 출력 64KB까지, 타임아웃 60초(최대 120초)
- 파일 API의 경로 제한 해제 — `C:\\`부터 전체 드라이브 접근, `/api/files?path=`로 드라이브 목록

끄려면 값을 지우거나 `false`로 바꾸고 서버를 다시 시작합니다.

### 15.7 보안 주의 (읽어 주세요)

- **터널 주소 + 토큰은 곧 이 PC의 제어권**입니다. 자유 실행 모드에서는 특히 그렇습니다.
- 읽기 API(`/status.json`)는 공개이지만, 원격 브리지는 토큰 없이는 한 줄도 나가지 않습니다.
  토큰을 URL·스크린샷·메신저에 노출하지 마세요.
- 자유 실행 모드는 **신뢰할 수 있는 사설망이나 짧은 작업 시간에만** 켜고, 끝나면 바로 끄세요.
- Quick Tunnel 주소는 재시작마다 바뀌므로, 상시 운영은 정식 Cloudflare Tunnel + 접근 정책을 권합니다.
- `config.json`·`.env`·`commands.json`은 백업하되 공유하지 마세요.
- 요청 로그에는 메서드·경로·상태만 남고 본문·토큰은 남지 않습니다. 그래도 PC 앞을 떠나기 전에는
  서버를 종료하는 편이 안전합니다.

### 15.8 제한과 오류 코드

| 코드 | 의미 |
|---|---|
| 401 | 토큰 없음/불일치 |
| 403 `path_denied` | 안전 모드에서 허용 루트 밖·절대 경로·`..` 요청 |
| 403 `shell_disabled` | 자유 실행 모드가 꺼져 있음 |
| 403 `extra_args_denied` | 안전 모드에서 화이트리스트 명령에 인자 추가 |
| 404 `command_not_found` | `commands.json`에 없는 명령 |
| 413 | 요청 본문 1MB 초과 |
| 501 `unsupported` | 화면 캡처를 Windows가 아닌 곳에서 요청 |
| 503 `no_allowed_root` | `allowed_root` 미설정 |

- 요청 본문 최대 1MB → base64로 보내는 파일은 약 700KB까지입니다.
- 명령 출력은 stdout/stderr 각각 64KB까지 보관하고, 넘으면 `…(생략)`으로 표시합니다.
- 타임아웃은 하위 프로세스 전체 종료를 보장하지 않습니다(출력은 돌려받습니다).
- 화면 캡처는 Windows의 현재 사용자 세션 기준이며, 잠금 화면·다른 세션은 비어 있을 수 있습니다.

---

Pickle Home Server v1.0

Python Standard Library Only