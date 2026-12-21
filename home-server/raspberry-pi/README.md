# 라즈베리파이4 홈서버 (pickle-home-server)

2026-12-18부터 관제탑 홈서버는 집 PC가 아니라 **라즈베리파이4 8GB**가 맡습니다. 이 폴더는 Pi 쪽 OS 설정 파일(복구용 템플릿)과 복구 절차를 담습니다. 서버 코드 자체(`server.py`, `pi_dash.py`, `homepc_bridge.py`, `remote_api.py`, `cctv_notify.py`, `commands.json`)는 저장소의 [`server/`](../../server/)에 있습니다.

> ⚠️ 이 저장소에는 비밀값이 없습니다. `config.json`(API 토큰), `data/status.json`(실제 관제탑 데이터), `cctv/`(감지 사진), `.env`, SSH 키는 각자 기기/백업에서 복원하세요. 아래 예시 주소(`192.168.0.10`)는 전부 가짜입니다.

## 구성

| 파일 | 설치 위치 | 역할 |
| --- | --- | --- |
| `pickle-home-server.service` | `/etc/systemd/system/` | `python3 -u server.py` (:8787) 자동 시작·재시작 |
| `pickle-tunnel.service` | `/etc/systemd/system/` | cloudflared quick tunnel(`127.0.0.1:8787`) + `report-tunnel.sh` 실행 |
| `report-tunnel.sh.example` | `/home/pi/pickle-home-server/report-tunnel.sh` | 터널 주소를 읽어 `/health` 200 확인 후 ntfy로 보고 (예시 파일의 `<YOUR_NTFY_TOPIC>`을 자기 토픽으로 바꿔 복사) |

기준 환경: Raspberry Pi 4 Model B 8GB · Raspberry Pi OS Lite 64-bit(Debian 13 trixie) · `aarch64` · 사용자 `pi` · 작업 폴더 `/home/pi/pickle-home-server` · Python 3 표준 라이브러리만 사용 · `cloudflared`는 `/usr/local/bin/cloudflared`.

### Pi 작업 폴더에 두는 것

```
/home/pi/pickle-home-server/
├── server.py            # :8787 관제탑 API + 원격 브리지 + /dash, /api/dash
├── pi_dash.py           # 라파4 실시간 대시보드 통계·HTML (/dash, /api/dash)
├── homepc_bridge.py     # Linux에서 /api/pc/* 요청을 집 PC로 SSH 브리지
├── remote_api.py        # 원격 PC 브리지
├── cctv_notify.py       # CCTV 감지 ntfy 알림
├── commands.json        # 실행 허용 명령 화이트리스트
├── report-tunnel.sh     # report-tunnel.sh.example 복사 + NTFY_TOPIC 채움
├── config.json          # (비밀) api_token · 저장소 제외
├── data/status.json     # (개인) 관제탑 데이터 · 저장소 제외
├── cctv/                # (개인) 감지 사진 · 저장소 제외
├── tunnel.log / tunnel-url.txt / tunnel-report.json   # 런타임 산출물
└── *.log                # 서버·터널 로그
```

### 환경변수 (systemd)

| 변수 | 위치 | 설명 |
| --- | --- | --- |
| `PORT` | 유닛 `Environment=PORT=8787` | 서버 포트 |
| `ADGUARD_URL` | 유닛 드롭인(아래) | AdGuard Home 주소. 기본 `http://127.0.0.1` |
| `ADGUARD_USER` / `ADGUARD_PASS` | 유닛 드롭인 | 있을 때만 대시보드의 AdGuard 통계(`/control/stats`) 연동. 비밀번호는 저장소에 절대 넣지 않음 |
| `HOME_PC_HOST` | 유닛 드롭인(선택) | 집 PC 카드에 표시할 호스트명(기본 `DESKTOP-EXAMPLE`) |

AdGuard 통계를 켜려면 비밀값이 저장소·유닛 템플릿이 아닌 드롭인 파일에만 들어가게 합니다.

```bash
sudo systemctl edit pickle-home-server
# [Service]
# Environment=ADGUARD_URL=http://127.0.0.1
# Environment=ADGUARD_USER=<AdGuard 계정>
# Environment=ADGUARD_PASS=<AdGuard 비밀번호>
sudo chmod 600 /etc/systemd/system/pickle-home-server.service.d/override.conf
sudo systemctl restart pickle-home-server
```

## 복구 절차

1. **OS 굽기** — Raspberry Pi Imager에서 `Raspberry Pi OS Lite (64-bit)`를 고르고, 설정에서 SSH 켜기·사용자 `pi`·Wi-Fi를 미리 넣어 굽습니다. 부팅 뒤 `ssh pi@<라파4 IP>`로 접속합니다.
2. **cloudflared** — arm64 바이너리를 `/usr/local/bin/cloudflared`에 두고 실행 권한을 줍니다.
3. **코드 복사** — 저장소의 `server/`에서 `server.py`, `pi_dash.py`, `homepc_bridge.py`, `remote_api.py`, `cctv_notify.py`, `commands.json`을, 이 폴더에서 유닛 2개와 `report-tunnel.sh.example`을 `/home/pi/pickle-home-server/`로 복사합니다.
4. **비밀값 복원** — 백업에서 `config.json`(또는 `.env`의 `API_TOKEN`), `data/status.json`, `cctv/`를 되돌립니다. 없으면 서버가 첫 실행 때 토큰과 예시 데이터를 자동 생성합니다(이때 콘솔에 한 번 출력되는 토큰을 앱의 `DESK_API_TOKEN`에 넣습니다).
5. **터널 보고 스크립트** — `cp report-tunnel.sh.example report-tunnel.sh` 후 `<YOUR_NTFY_TOPIC>`을 실제 ntfy 토픽으로 바꾸고 `chmod +x report-tunnel.sh` 합니다.
6. **systemd 등록**
   ```bash
   sudo cp pickle-home-server.service pickle-tunnel.service /etc/systemd/system/
   sudo systemctl daemon-reload
   sudo systemctl enable --now pickle-home-server.service pickle-tunnel.service
   ```
7. **확인**
   ```bash
   systemctl status pickle-home-server pickle-tunnel --no-pager
   curl -s http://127.0.0.1:8787/health
   curl -s http://127.0.0.1:8787/api/dash | head -c 400      # 실시간 통계 JSON
   cat /home/pi/pickle-home-server/tunnel-url.txt            # 현재 quick tunnel 주소
   ```
   브라우저에서 `http://<라파4 IP>:8787/dash` 또는 `<터널 주소>/dash`가 열리면 정상입니다. 재부팅 뒤 새 터널 주소가 ntfy로 오는지도 확인하세요.

## 실시간 대시보드 (`/dash`, `/api/dash`)

- `pi_dash.py`가 CPU 온도·사용률·RAM·스왑·디스크·업타임·네트워크 속도(`wlan0`/`eth0`/`wg0`)·서비스 상태·AdGuard 통계를 읽어 `/api/dash` JSON과 자체 완결 HTML(`/dash`, 외부 CDN 없음)을 제공합니다.
- 서비스 타일 5개: `AdGuardHome`, `WireGuard`(`wg-quick@wg0`), `zapret`, `관제탑 서버`(`pickle-home-server`), `터널`(`pickle-tunnel`). 목록은 `pi_dash.py`의 `SERVICE_UNITS`·`SVC`에서 고칩니다.
- 두 경로 모두 **인증 없이** 열리지만 토큰·비밀번호·파일 경로·명령 출력은 담지 않습니다. `/api/dash`만 `Access-Control-Allow-Origin: https://chorong0130.github.io`로 CORS를 열어 두어 GitHub Pages의 대시보드 UI(`https://chorong0130.github.io/dash/`)가 브라우저에서 바로 폴링할 수 있습니다. 나머지 `/api/*`의 인증·CORS(`*`)는 그대로입니다.
- AdGuard 통계는 `ADGUARD_USER`/`ADGUARD_PASS`가 설정됐을 때만 켜지고, 미설정이면 "통계 연동 대기" 상태와 같은 호스트 80 포트로 가는 바로가기 링크만 보여 줍니다.

## 집 PC 카드 브리지 (`homepc_bridge.py`)

서버가 Linux(Pi)에서 돌 때 `/api/pc/status`, `/api/pc/monitor/off`, `/api/pc/restart` 요청은 `homepc_bridge.py`가 **`ssh homepc`**로 집 PC의 PowerShell을 원격 실행해 결과를 돌려줍니다(서버가 Windows에서 돌면 기존처럼 로컬에서 바로 처리).

- Pi의 `~/.ssh/config`에 `Host homepc` 항목(주소·사용자·키 파일)을 두어 비밀번호 없는 키 인증이 되게 합니다.
- 집 PC 쪽 SSH 서버(OpenSSH)가 켜져 있어야 하고, 재부팅은 `confirm: "RESTART"`와 `dryRun: false`가 있어야만 실행됩니다.
- 화면에 표시되는 호스트명은 `HOME_PC_HOST` 환경변수(기본 `DESKTOP-EXAMPLE`)를 따릅니다.
