# 홈서버 백그라운드 자동 실행 (Windows)

집 PC(예: `DESKTOP-EXAMPLE`)에서 `pickle-home-server`(server.py)와
Cloudflare quick tunnel을 **창 없이** 띄우고, 새로 발급된 `trycloudflare.com` 주소를
비공개 `ntfy.sh` 토픽으로 자동 보고하는 세팅입니다.

현재 주소와 토픽은 각자 `tunnels.json`(git 제외)에 정리해 두세요. 형식은 `tunnels.example.json` 참고.

## 구성 파일 (각 PC의 `pickle-home-server` 폴더 안)

| 파일 | 역할 |
|---|---|
| `start-hidden.ps1` | 실제 동작. 8787 포트가 비어 있으면 `pythonw.exe -u server.py`를, `cloudflared.exe`가 없으면 `cloudflared tunnel --url http://127.0.0.1:8787 --logfile tunnel.log`를 숨김 창으로 띄운다. `tunnel.log`에서 주소를 뽑아 `/health` 200 OK를 확인한 뒤 ntfy로 보고한다. |
| `start-hidden.vbs` | `start-hidden.ps1`을 숨김 PowerShell로 실행하는 한 줄 런처 (창 안 뜸). |
| `tunnel-alert.json` | ntfy 서버와 토픽 이름. |
| `tunnel-url.txt` | 마지막으로 확인된 공개 주소. |
| `tunnel-report.json` | 마지막 보고 시각·주소 (30분 내 중복 보고 방지). |
| `start-hidden.log` | 실행 로그 (무엇을 띄웠고 어느 주소를 확인·보고했는지). |
| `switch-live.ps1` | (1회용) 포그라운드로 켜 둔 터널·서버를 백그라운드로 갈아끼울 때 사용. |

시작프로그램: `%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup\pickle-home-server.vbs`
→ 로그인할 때 위 런처를 실행한다.

## 동작 규칙

1. 이미 떠 있으면 아무 것도 다시 띄우지 않는다(중복 프로세스 방지).
2. 새 터널을 띄운 경우 그 터널의 주소만 신뢰한다. 기존 터널이 살아 있어도 잘못 보고하지 않는다.
3. `/health`가 200 OK가 된 뒤에만 ntfy로 보고한다.
4. `api_token`은 절대 전송하지 않는다. 주소·호스트명·시각만 보낸다.
5. ntfy 보고는 주소가 바뀌었거나 마지막 보고 후 30분이 지났을 때만 한다.

## 수동 조작

- 시작: `start-hidden.vbs` 더블클릭 (이미 떠 있으면 현재 주소만 확인)
- 중지: 작업 관리자에서 `pythonw.exe`(server.py)와 `cloudflared.exe` 종료
- 주소 확인: `tunnel-url.txt` 열기, 또는 폴더에서
  `type tunnel-url.txt`, 또는 ntfy 구독
- 자체 점검(실서비스 영향 없음):
  `powershell -ExecutionPolicy Bypass -File start-hidden.ps1 -Port 8790 -MetricsPort 20299 -NtfyTopic <테스트 토픽>`

## 주의

- quick tunnel 주소는 cloudflared가 재시작될 때마다 바뀝니다. 그래서 ntfy 보고가 있습니다.
- 집컴은 AC 전원에서 절전·최대 절전이 꺼져 있습니다(`powercfg -change -standby-timeout-ac 0`,
  `-hibernate-timeout-ac 0`). 모니터 끄기 시간은 그대로입니다.
- 한국 시간 기준으로 로그와 보고 시각을 남깁니다.
