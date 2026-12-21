"""라파4 실시간 시스템 대시보드 통계 모듈 (pickle-home-server 부가 모듈).

server.py에서 분리된 읽기 전용 통계 수집기 + 단일 HTML 페이지.
- 외부 라이브러리 없음 (파이썬 표준 라이브러리만 사용)
- 민감 정보(토큰/비밀번호/경로/명령 실행) 는 결과에 포함하지 않는다.
"""

import base64
import json
import os
import platform
import re
import shutil
import socket
import subprocess
import threading
import time
import urllib.request
from pathlib import Path

# 서비스 유닛 목록 (표시 순서 고정)
SERVICE_UNITS = [
    "AdGuardHome",
    "wg-quick@wg0",
    "zapret",
    "pickle-home-server",
    "pickle-tunnel",
]

# 대시보드에 노출할 네트워크 인터페이스 (존재하는 것만)
NET_INTERFACES = ("wlan0", "eth0", "wg0")

_LOCK = threading.Lock()
_prev_cpu = None  # (total, idle)
_prev_net = None  # ({iface: (rx, tx)}, timestamp)


# ------------------------------------------------------------------
# 수집 함수
# ------------------------------------------------------------------

def _read_cpu_times():
    with open("/proc/stat", "r", encoding="ascii") as handle:
        parts = handle.readline().split()

    values = [int(x) for x in parts[1:]]

    # user nice system idle iowait irq softirq steal (+ guest 계열 제외)
    idle = values[3] + (values[4] if len(values) > 4 else 0)
    total = sum(values[:8])

    return total, idle


def _cpu_percent():
    """이전 샘플과의 diff로 CPU 사용률(%)을 계산한다."""
    global _prev_cpu

    total, idle = _read_cpu_times()

    if _prev_cpu is None:
        # 첫 호출은 짧게 두 번 읽어 실제 값에 가깝게 맞춘다.
        time.sleep(0.12)
        prev_total, prev_idle = total, idle
        total, idle = _read_cpu_times()
    else:
        prev_total, prev_idle = _prev_cpu

    _prev_cpu = (total, idle)

    delta_total = total - prev_total
    delta_idle = idle - prev_idle

    if delta_total <= 0:
        return 0.0

    pct = (1.0 - (delta_idle / delta_total)) * 100.0
    return round(max(0.0, min(100.0, pct)), 1)


def _read_temp():
    """vcgencmd 우선, 실패하면 thermal_zone0 파일에서 읽는다."""
    try:
        result = subprocess.run(
            ["vcgencmd", "measure_temp"],
            capture_output=True,
            text=True,
            timeout=2,
        )
        match = re.search(r"temp=([\d.]+)", result.stdout or "")
        if match:
            return round(float(match.group(1)), 1)
    except Exception:  # noqa: BLE001
        pass

    try:
        raw = Path("/sys/class/thermal/thermal_zone0/temp").read_text(
            encoding="ascii"
        ).strip()
        return round(int(raw) / 1000.0, 1)
    except Exception:  # noqa: BLE001
        return None


def _read_meminfo():
    info = {}
    with open("/proc/meminfo", "r", encoding="ascii") as handle:
        for line in handle:
            key, _, rest = line.partition(":")
            parts = rest.split()
            if parts:
                info[key.strip()] = int(parts[0])
    return info


def _memory_stats():
    info = _read_meminfo()

    total_kb = info.get("MemTotal", 0)
    available_kb = info.get("MemAvailable", info.get("MemFree", 0))
    swap_total_kb = info.get("SwapTotal", 0)
    swap_free_kb = info.get("SwapFree", 0)

    used_kb = max(0, total_kb - available_kb)
    swap_used_kb = max(0, swap_total_kb - swap_free_kb)

    ram_total_mb = round(total_kb / 1024.0)
    ram_used_mb = round(used_kb / 1024.0)
    swap_total_mb = round(swap_total_kb / 1024.0)
    swap_used_mb = round(swap_used_kb / 1024.0)

    ram_pct = round(ram_used_mb / ram_total_mb * 100.0, 1) if ram_total_mb else 0.0

    return ram_used_mb, ram_total_mb, ram_pct, swap_used_mb, swap_total_mb


def _disk_stats():
    usage = shutil.disk_usage("/")

    gb = 1024.0 ** 3
    total_gb = round(usage.total / gb, 1)
    used_gb = round(usage.used / gb, 1)
    pct = round(usage.used / usage.total * 100.0, 1) if usage.total else 0.0

    return used_gb, total_gb, pct


def _uptime_seconds():
    try:
        raw = Path("/proc/uptime").read_text(encoding="ascii").split()[0]
        return int(float(raw))
    except Exception:  # noqa: BLE001
        return 0


def _read_net_counters():
    counters = {}

    with open("/proc/net/dev", "r", encoding="ascii") as handle:
        lines = handle.readlines()[2:]

    for line in lines:
        name, _, rest = line.partition(":")
        name = name.strip()
        fields = rest.split()
        if len(fields) >= 9:
            counters[name] = (int(fields[0]), int(fields[8]))

    return counters


def _net_stats():
    """인터페이스별 누적 바이트와 초당 속도(bps)를 계산한다."""
    global _prev_net

    now = time.time()
    counters = _read_net_counters()

    result = {}

    if _prev_net is None:
        prev_counters, prev_ts = {}, now
    else:
        prev_counters, prev_ts = _prev_net

    dt = now - prev_ts

    for name in NET_INTERFACES:
        if name not in counters:
            continue

        rx, tx = counters[name]
        prev_rx, prev_tx = prev_counters.get(name, (rx, tx))

        if dt > 0 and _prev_net is not None:
            rx_bps = max(0, rx - prev_rx) / dt
            tx_bps = max(0, tx - prev_tx) / dt
        else:
            rx_bps = 0.0
            tx_bps = 0.0

        result[name] = {
            "rx_bytes": rx,
            "tx_bytes": tx,
            "rx_bps": int(round(rx_bps)),
            "tx_bps": int(round(tx_bps)),
        }

    _prev_net = (counters, now)

    return result


def _service_states():
    states = {}
    try:
        result = subprocess.run(
            ["systemctl", "is-active"] + SERVICE_UNITS,
            capture_output=True,
            text=True,
            timeout=3,
        )
        lines = (result.stdout or "").splitlines()
        for index, unit in enumerate(SERVICE_UNITS):
            states[unit] = lines[index].strip() if index < len(lines) else "unknown"
    except Exception:  # noqa: BLE001
        for unit in SERVICE_UNITS:
            states.setdefault(unit, "unknown")

    for unit in SERVICE_UNITS:
        if not states.get(unit):
            states[unit] = "unknown"

    return states


def _adguard_stats(adguard_running):
    """환경변수가 모두 있을 때만 AdGuard Home /control/stats를 조회한다."""
    url = (os.environ.get("ADGUARD_URL") or "http://127.0.0.1").rstrip("/")
    user = os.environ.get("ADGUARD_USER") or ""
    password = os.environ.get("ADGUARD_PASS") or ""

    if not (user and password):
        return {"configured": False, "running": bool(adguard_running)}

    try:
        token = base64.b64encode(
            ("%s:%s" % (user, password)).encode("utf-8")
        ).decode("ascii")

        request = urllib.request.Request(
            url + "/control/stats",
            headers={
                "Authorization": "Basic " + token,
                "Accept": "application/json",
            },
        )

        with urllib.request.urlopen(request, timeout=2.5) as response:
            stats = json.loads(response.read().decode("utf-8"))

        queries = int(stats.get("num_dns_queries") or 0)
        blocked = int(stats.get("num_blocked_filtering") or 0)

        try:
            raw_avg = float(stats.get("avg_processing_time") or 0.0)
        except (TypeError, ValueError):
            raw_avg = 0.0

        # AdGuard Home API는 초 단위로 주므로 ms로 환산한다.
        avg_ms = round(raw_avg * 1000.0, 2)

        top_blocked = []
        for item in (stats.get("top_blocked_domains") or [])[:5]:
            if isinstance(item, dict):
                domain = str(item.get("domain") or item.get("name") or "")
                try:
                    count = int(item.get("count") or 0)
                except (TypeError, ValueError):
                    count = 0
                if domain:
                    top_blocked.append({"domain": domain, "count": count})
            elif item:
                top_blocked.append({"domain": str(item), "count": 0})

        return {
            "configured": True,
            "running": bool(adguard_running),
            "num_dns_queries": queries,
            "num_blocked_filtering": blocked,
            "blocked_pct": round(blocked / queries * 100.0, 1) if queries else 0.0,
            "avg_processing_time": avg_ms,
            "top_blocked_domains": top_blocked,
        }

    except Exception:  # noqa: BLE001
        # 자격증명·예외 원문은 절대 로그/응답에 남기지 않는다.
        return {
            "configured": True,
            "running": bool(adguard_running),
            "error": "stats_unavailable",
        }


def get_dash_stats():
    now = time.time()

    with _LOCK:
        cpu_pct = _cpu_percent()
        net = _net_stats()
        temp_c = _read_temp()

    ram_used_mb, ram_total_mb, ram_pct, swap_used_mb, swap_total_mb = _memory_stats()
    disk_used_gb, disk_total_gb, disk_pct = _disk_stats()

    try:
        load_1m, load_5m, load_15m = os.getloadavg()
    except OSError:
        load_1m = load_5m = load_15m = 0.0

    services = _service_states()
    adguard = _adguard_stats(services.get("AdGuardHome") == "active")

    return {
        "ts": int(now),
        "hostname": socket.gethostname(),
        "kernel": platform.release(),
        "uptime_s": _uptime_seconds(),
        "temp_c": temp_c,
        "cpu_pct": cpu_pct,
        "cores": os.cpu_count() or 0,
        "load_1m": round(load_1m, 2),
        "load_5m": round(load_5m, 2),
        "load_15m": round(load_15m, 2),
        "ram_used_mb": ram_used_mb,
        "ram_total_mb": ram_total_mb,
        "ram_pct": ram_pct,
        "swap_used_mb": swap_used_mb,
        "swap_total_mb": swap_total_mb,
        "disk_used_gb": disk_used_gb,
        "disk_total_gb": disk_total_gb,
        "disk_pct": disk_pct,
        "net": net,
        "services": services,
        "adguard": adguard,
    }


# ------------------------------------------------------------------
# 단일 HTML (외부 CDN 없음, 자체 완결)
# ------------------------------------------------------------------

DASH_HTML = r"""<!DOCTYPE html>
<html lang="ko">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<meta name="theme-color" content="#0c1018">
<title>🍓 라파4 실시간 대시보드</title>
<link rel="icon" href="data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 100 100'><text y='.9em' font-size='90'>🍓</text></svg>">
<style>
:root{
  --bg:#0c1018;
  --card:#151b27;
  --card-2:#1a2231;
  --border:rgba(148,163,184,.14);
  --text:#e7edf7;
  --muted:#8b98ad;
  --sky:#38bdf8;
  --mint:#34d399;
  --peach:#fb923c;
  --amber:#f59e0b;
  --red:#f87171;
  --radius:16px;
}
*{box-sizing:border-box}
html,body{margin:0;padding:0}
body{
  background:radial-gradient(1200px 500px at 15% -10%, rgba(56,189,248,.10), transparent 60%),
             radial-gradient(900px 420px at 105% 0%, rgba(52,211,153,.07), transparent 60%),
             var(--bg);
  color:var(--text);
  font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","Noto Sans KR","Apple SD Gothic Neo","Malgun Gothic",Roboto,sans-serif;
  font-size:15px;
  line-height:1.45;
  min-height:100vh;
  -webkit-font-smoothing:antialiased;
}
.wrap{max-width:1160px;margin:0 auto;padding:18px 14px 28px}
.num{font-variant-numeric:tabular-nums;font-feature-settings:"tnum"}

/* 헤더 */
.topbar{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;margin-bottom:14px}
.brand{display:flex;align-items:center;gap:10px;min-width:0;flex-wrap:wrap}
.brand .berry{font-size:26px;line-height:1}
.brand h1{margin:0;font-size:clamp(18px,3.4vw,23px);font-weight:800;letter-spacing:-.02em}
.live{display:inline-flex;align-items:center;gap:6px;padding:3px 10px;border-radius:999px;font-size:11px;font-weight:800;letter-spacing:.08em;background:rgba(52,211,153,.12);color:var(--mint);border:1px solid rgba(52,211,153,.28)}
.live .dot{width:7px;height:7px;border-radius:50%;background:var(--mint);box-shadow:0 0 0 0 rgba(52,211,153,.55);animation:pulse 1.8s ease-out infinite}
.live.paused{background:rgba(245,158,11,.12);color:var(--amber);border-color:rgba(245,158,11,.3)}
.live.paused .dot{background:var(--amber);animation:none;box-shadow:none}
.live.offline{background:rgba(248,113,113,.12);color:var(--red);border-color:rgba(248,113,113,.3)}
.live.offline .dot{background:var(--red);animation:none;box-shadow:none}
@keyframes pulse{0%{box-shadow:0 0 0 0 rgba(52,211,153,.5)}70%{box-shadow:0 0 0 7px rgba(52,211,153,0)}100%{box-shadow:0 0 0 0 rgba(52,211,153,0)}}
.controls{display:flex;align-items:center;gap:8px}
.seg{display:inline-flex;background:var(--card);border:1px solid var(--border);border-radius:999px;padding:3px;gap:2px}
.seg button{appearance:none;border:0;background:transparent;color:var(--muted);font:inherit;font-size:12.5px;font-weight:700;padding:6px 12px;border-radius:999px;cursor:pointer;transition:background .15s,color .15s}
.seg button:hover{color:var(--text)}
.seg button.on{background:rgba(56,189,248,.18);color:var(--sky)}
.icon-btn{appearance:none;width:36px;height:36px;border-radius:50%;border:1px solid var(--border);background:var(--card);color:var(--text);font-size:18px;line-height:1;cursor:pointer;display:inline-flex;align-items:center;justify-content:center;transition:background .15s,transform .2s}
.icon-btn:hover{background:var(--card-2)}
.icon-btn.spin{animation:spin .7s linear infinite}
@keyframes spin{to{transform:rotate(360deg)}}

/* 카드 공통 */
.card{background:var(--card);border:1px solid var(--border);border-radius:var(--radius);padding:16px;box-shadow:0 8px 24px rgba(0,0,0,.22)}
.card h2{margin:0 0 12px;font-size:13px;font-weight:700;color:var(--muted);letter-spacing:.02em;display:flex;align-items:center;justify-content:space-between;gap:8px}
.card h2 .h-right{font-weight:600;color:var(--muted);font-size:12px}

/* KPI */
.kpis{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px;margin-bottom:12px}
.kpi{padding:14px 14px 13px;position:relative;overflow:hidden}
.kpi .k-label{font-size:12px;font-weight:700;color:var(--muted);letter-spacing:.02em;margin-bottom:6px;display:flex;align-items:center;gap:6px}
.kpi .k-val{font-size:clamp(24px,4.4vw,31px);font-weight:800;letter-spacing:-.02em;line-height:1.15}
.kpi .k-val small{font-size:.5em;font-weight:700;color:var(--muted);margin-left:2px}
.kpi .k-sub{font-size:12px;color:var(--muted);margin-top:4px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.bar{height:4px;border-radius:999px;background:rgba(148,163,184,.16);margin-top:10px;overflow:hidden}
.bar i{display:block;height:100%;width:0;border-radius:999px;background:var(--sky);transition:width .5s ease,background .3s}
.kpi.temp-mint .k-val{color:var(--mint)}
.kpi.temp-mint .bar i{background:var(--mint)}
.kpi.temp-amber .k-val{color:var(--amber)}
.kpi.temp-amber .bar i{background:var(--amber)}
.kpi.temp-red .k-val{color:var(--red)}
.kpi.temp-red .bar i{background:var(--red)}
.kpi.cpu .bar i{background:var(--sky)}
.kpi.cpu .k-val{color:var(--sky)}
.kpi.ram .bar i{background:var(--peach)}
.kpi.ram .k-val{color:var(--peach)}
.kpi.disk .bar i{background:var(--mint)}
.kpi.disk .k-val{color:var(--mint)}

/* 차트 */
.charts{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:12px;margin-bottom:12px}
.chart-head{display:flex;align-items:baseline;justify-content:space-between;gap:8px;flex-wrap:wrap;margin-bottom:8px}
.chart-title{font-size:13px;font-weight:700;color:var(--muted)}
.chart-now{font-size:13px;font-weight:700;display:flex;gap:10px;align-items:center;flex-wrap:wrap}
.chart-now .legend{display:inline-flex;align-items:center;gap:5px;color:var(--muted);font-weight:600}
.chart-now .legend i{display:inline-block;width:9px;height:9px;border-radius:2px}
.chart-box{position:relative}
.chart-box svg{display:block;width:100%;height:150px;overflow:visible}
.chart-scale{display:flex;justify-content:space-between;font-size:11px;color:var(--muted);margin-top:4px}
.tint-mint{color:var(--mint)}.tint-amber{color:var(--amber)}.tint-red{color:var(--red)}.tint-sky{color:var(--sky)}.tint-peach{color:var(--peach)}

/* 서비스 + AdGuard */
.cols{display:grid;grid-template-columns:minmax(0,1.35fr) minmax(0,1fr);gap:12px;margin-bottom:12px}
.svc-grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:8px}
.svc{display:flex;align-items:center;gap:9px;padding:11px 11px;border-radius:12px;background:var(--card-2);border:1px solid var(--border);min-width:0}
.svc .led{flex:0 0 auto;width:10px;height:10px;border-radius:50%;background:#64748b;box-shadow:none}
.svc.st-on .led{background:var(--mint);box-shadow:0 0 8px rgba(52,211,153,.65)}
.svc.st-warn .led{background:var(--amber);box-shadow:0 0 8px rgba(245,158,11,.6)}
.svc.st-off .led{background:var(--red);box-shadow:0 0 8px rgba(248,113,113,.55)}
.svc-meta{min-width:0}
.svc-name{font-size:13px;font-weight:700;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.svc-state{font-size:11.5px;color:var(--muted)}
.svc.st-on .svc-state{color:var(--mint)}
.svc.st-off .svc-state{color:var(--red)}

.adg-status{display:flex;align-items:center;gap:8px;font-size:14px;font-weight:700;margin-bottom:6px}
.adg-status .dot{width:9px;height:9px;border-radius:50%;background:var(--mint);box-shadow:0 0 8px rgba(52,211,153,.65);flex:0 0 auto}
.adg-status.off .dot{background:var(--red);box-shadow:0 0 8px rgba(248,113,113,.55)}
.adg-note{font-size:12.5px;color:var(--muted);margin-bottom:12px}
.adg-link{display:inline-flex;align-items:center;gap:6px;padding:8px 12px;border-radius:10px;background:rgba(56,189,248,.12);border:1px solid rgba(56,189,248,.3);color:var(--sky);text-decoration:none;font-size:13px;font-weight:700}
.adg-link:hover{background:rgba(56,189,248,.2)}
.adg-stats{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px;margin-bottom:10px}
.adg-stat{background:var(--card-2);border:1px solid var(--border);border-radius:10px;padding:9px 11px}
.adg-stat .s-label{font-size:11px;color:var(--muted);font-weight:600}
.adg-stat .s-val{font-size:18px;font-weight:800}
.adg-top{margin:0;padding:0;list-style:none;display:flex;flex-direction:column;gap:5px}
.adg-top li{display:flex;justify-content:space-between;gap:8px;font-size:12.5px;background:var(--card-2);border:1px solid var(--border);border-radius:8px;padding:6px 9px}
.adg-top li span:first-child{overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--text)}
.adg-top li span:last-child{color:var(--muted);flex:0 0 auto}

/* 푸터 */
.foot{display:flex;flex-wrap:wrap;gap:8px 18px;align-items:center;justify-content:space-between;font-size:12.5px;color:var(--muted);padding:13px 16px}
.foot .items{display:flex;flex-wrap:wrap;gap:6px 16px}
.foot b{color:var(--text);font-weight:700}

/* 모바일 */
@media (max-width:860px){
  .charts{grid-template-columns:1fr}
  .cols{grid-template-columns:1fr}
}
@media (max-width:600px){
  .wrap{padding:14px 10px 22px}
  .kpis{grid-template-columns:repeat(2,minmax(0,1fr));gap:9px}
  .svc-grid{grid-template-columns:repeat(2,minmax(0,1fr))}
  .card{padding:13px;border-radius:14px}
  .kpi{padding:12px}
  .kpi .k-sub{white-space:normal;line-height:1.3}
  .chart-box svg{height:128px}
}
</style>
</head>
<body>
<div class="wrap">

  <header class="topbar">
    <div class="brand">
      <span class="berry">🍓</span>
      <h1>라파4 실시간 대시보드</h1>
      <span id="liveBadge" class="live"><i class="dot"></i><span id="liveText">LIVE</span></span>
    </div>
    <div class="controls">
      <div class="seg" id="seg" role="group" aria-label="갱신 주기">
        <button type="button" data-ms="2000" class="on">2초</button>
        <button type="button" data-ms="5000">5초</button>
        <button type="button" data-ms="0">일시정지</button>
      </div>
      <button type="button" id="refreshBtn" class="icon-btn" aria-label="수동 새로고침" title="수동 새로고침">⟳</button>
    </div>
  </header>

  <section class="kpis" aria-label="핵심 지표">
    <div class="card kpi temp-mint" id="kpiTemp">
      <div class="k-label">CPU 온도</div>
      <div class="k-val num" id="vTemp">--<small>°C</small></div>
      <div class="k-sub" id="sTemp">측정 중…</div>
      <div class="bar"><i id="bTemp"></i></div>
    </div>
    <div class="card kpi cpu">
      <div class="k-label">CPU 사용률</div>
      <div class="k-val num" id="vCpu">--<small>%</small></div>
      <div class="k-sub" id="sCpu">코어 -- · 부하 --</div>
      <div class="bar"><i id="bCpu"></i></div>
    </div>
    <div class="card kpi ram">
      <div class="k-label">RAM</div>
      <div class="k-val num" id="vRam">--<small>MB</small></div>
      <div class="k-sub" id="sRam">-- / -- MB</div>
      <div class="bar"><i id="bRam"></i></div>
    </div>
    <div class="card kpi disk">
      <div class="k-label">디스크</div>
      <div class="k-val num" id="vDisk">--<small>GB</small></div>
      <div class="k-sub" id="sDisk">-- / -- GB</div>
      <div class="bar"><i id="bDisk"></i></div>
    </div>
  </section>

  <section class="charts">
    <div class="card">
      <div class="chart-head">
        <div class="chart-title">CPU 온도 추이 <span style="opacity:.65;font-weight:600">· 최근 60샘플</span></div>
        <div class="chart-now num"><span id="tempNow" class="tint-mint">--°C</span></div>
      </div>
      <div class="chart-box">
        <svg id="tempSvg" viewBox="0 0 600 150" preserveAspectRatio="none" role="img" aria-label="CPU 온도 최근 60샘플 차트"></svg>
      </div>
      <div class="chart-scale num"><span id="tempMin">최저 --</span><span id="tempMax">최고 --</span></div>
    </div>

    <div class="card">
      <div class="chart-head">
        <div class="chart-title">네트워크 속도 <span style="opacity:.65;font-weight:600">· 최근 60샘플</span></div>
        <div class="chart-now num">
          <span class="legend"><i style="background:var(--sky)"></i>RX <span id="rxNow" class="tint-sky">--</span></span>
          <span class="legend"><i style="background:var(--peach)"></i>TX <span id="txNow" class="tint-peach">--</span></span>
        </div>
      </div>
      <div class="chart-box">
        <svg id="netSvg" viewBox="0 0 600 150" preserveAspectRatio="none" role="img" aria-label="네트워크 수신/송신 속도 최근 60샘플 차트"></svg>
      </div>
      <div class="chart-scale num"><span id="netIface">인터페이스 --</span><span id="netMax">최고 RX --</span></div>
    </div>
  </section>

  <section class="cols">
    <div class="card">
      <h2>서비스 상태 <span class="h-right" id="svcSummary"></span></h2>
      <div class="svc-grid" id="svcGrid"></div>
    </div>
    <div class="card">
      <h2>AdGuard Home 광고 차단</h2>
      <div id="adgBody"></div>
    </div>
  </section>

  <footer class="card foot">
    <div class="items">
      <span>호스트 <b id="fHost">--</b></span>
      <span>커널 <b id="fKernel">--</b></span>
      <span>업타임 <b id="fUptime">--</b></span>
      <span>부하 <b id="fLoad" class="num">--</b></span>
    </div>
    <div>마지막 갱신 <b id="fTs" class="num">--</b></div>
  </footer>
</div>

<script>
(function(){
  "use strict";

  var MAX = 60;
  var hist = { temp: [], rx: [], tx: [] };
  var intervalMs = 2000;
  var timer = null;
  var paused = false;
  var fetching = false;

  var SVC = [
    ["AdGuardHome", "AdGuardHome"],
    ["wg-quick@wg0", "WireGuard"],
    ["zapret", "zapret"],
    ["pickle-home-server", "관제탑 서버"],
    ["pickle-tunnel", "터널"]
  ];

  function $(id){ return document.getElementById(id); }

  function fmtRate(bps){
    var v = Number(bps) || 0;
    if (v >= 1048576) return (v / 1048576).toFixed(2) + " MB/s";
    if (v >= 1024) return (v / 1024).toFixed(1) + " KB/s";
    return Math.round(v) + " B/s";
  }

  function fmtUptime(s){
    s = Math.max(0, Math.floor(Number(s) || 0));
    var d = Math.floor(s / 86400);
    var h = Math.floor((s % 86400) / 3600);
    var m = Math.floor((s % 3600) / 60);
    return (d ? d + "일 " : "") + h + "시간 " + m + "분";
  }

  function fmtNum(n){ return (Number(n) || 0).toLocaleString("ko-KR"); }

  function tempClass(t){
    if (t === null || t === undefined) return "temp-mint";
    if (t > 70) return "temp-red";
    if (t >= 60) return "temp-amber";
    return "temp-mint";
  }

  function tempTint(t){
    if (t === null || t === undefined) return "tint-mint";
    if (t > 70) return "tint-red";
    if (t >= 60) return "tint-amber";
    return "tint-mint";
  }

  function tempColor(t){
    if (t === null || t === undefined) return "#34d399";
    if (t > 70) return "#f87171";
    if (t >= 60) return "#f59e0b";
    return "#34d399";
  }

  function setLive(state){
    var badge = $("liveBadge");
    var text = $("liveText");
    badge.classList.remove("paused", "offline");
    if (state === "paused"){ badge.classList.add("paused"); text.textContent = "일시정지"; }
    else if (state === "offline"){ badge.classList.add("offline"); text.textContent = "연결 끊김"; }
    else { text.textContent = "LIVE"; }
  }

  /* ---------------- 차트 ---------------- */
  function buildSvg(svg, series, opts){
    // series: [{values:[], color, fill:bool, width}]
    var W = 600, H = 150;
    var padT = 10, padB = 6;
    var all = [];
    series.forEach(function(s){ s.values.forEach(function(v){ if (v !== null && v !== undefined) all.push(v); }); });

    if (!all.length){ svg.innerHTML = ""; return; }

    var lo = opts.min !== undefined ? opts.min : Math.min.apply(null, all);
    var hi = opts.max !== undefined ? opts.max : Math.max.apply(null, all);
    if (hi <= lo) hi = lo + 1;

    var plotH = H - padT - padB;
    var n = opts.len || series[0].values.length || 1;
    function xOf(i){ return n > 1 ? (i / (n - 1)) * W : W / 2; }
    function yOf(v){ return padT + plotH - ((v - lo) / (hi - lo)) * plotH; }

    var html = [];
    // 그리드
    for (var g = 0; g <= 3; g++){
      var gy = padT + (plotH * g / 3);
      html.push('<line x1="0" y1="' + gy.toFixed(1) + '" x2="' + W + '" y2="' + gy.toFixed(1) + '" stroke="rgba(148,163,184,.13)" stroke-width="1" stroke-dasharray="3 5" vector-effect="non-scaling-stroke"/>');
    }

    series.forEach(function(s, idx){
      var pts = [];
      s.values.forEach(function(v, i){
        if (v === null || v === undefined) return;
        pts.push([xOf(i), yOf(v)]);
      });
      if (!pts.length) return;

      if (s.fill){
        var gid = "grad" + idx + "_" + (opts.key || "c");
        html.push('<defs><linearGradient id="' + gid + '" x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stop-color="' + s.color + '" stop-opacity="0.30"/><stop offset="100%" stop-color="' + s.color + '" stop-opacity="0"/></linearGradient></defs>');
        var area = "M " + pts[0][0].toFixed(1) + " " + (H - padB);
        pts.forEach(function(p){ area += " L " + p[0].toFixed(1) + " " + p[1].toFixed(1); });
        area += " L " + pts[pts.length - 1][0].toFixed(1) + " " + (H - padB) + " Z";
        html.push('<path d="' + area + '" fill="url(#' + gid + ')"/>');
      }

      if (pts.length === 1){
        html.push('<circle cx="' + pts[0][0].toFixed(1) + '" cy="' + pts[0][1].toFixed(1) + '" r="4" fill="' + s.color + '"/>');
      } else {
        var line = "M " + pts[0][0].toFixed(1) + " " + pts[0][1].toFixed(1);
        for (var k = 1; k < pts.length; k++){
          line += " L " + pts[k][0].toFixed(1) + " " + pts[k][1].toFixed(1);
        }
        html.push('<path d="' + line + '" fill="none" stroke="' + s.color + '" stroke-width="' + (s.width || 2.2) + '" stroke-linejoin="round" stroke-linecap="round" vector-effect="non-scaling-stroke"/>');
        var last = pts[pts.length - 1];
        html.push('<circle cx="' + last[0].toFixed(1) + '" cy="' + last[1].toFixed(1) + '" r="4" fill="' + s.color + '" stroke="#151b27" stroke-width="1.5" vector-effect="non-scaling-stroke"/>');
      }
    });

    svg.innerHTML = html.join("");
  }

  function drawTemp(current){
    var vals = hist.temp.filter(function(v){ return v !== null && v !== undefined; });
    if (!vals.length) return;

    var min = Math.min.apply(null, vals);
    var max = Math.max.apply(null, vals);
    var lo = Math.max(20, Math.floor((min - 3) / 5) * 5);
    var hi = Math.ceil((max + 3) / 5) * 5;
    if (hi - lo < 10) hi = lo + 10;

    buildSvg($("tempSvg"), [{ values: hist.temp, color: tempColor(current), fill: true, width: 2.4 }], { min: lo, max: hi, key: "t", len: hist.temp.length });

    $("tempMin").textContent = "최저 " + min.toFixed(1) + "°C";
    $("tempMax").textContent = "최고 " + max.toFixed(1) + "°C";
  }

  function drawNet(){
    var all = hist.rx.concat(hist.tx).filter(function(v){ return v !== null && v !== undefined; });
    var max = all.length ? Math.max.apply(null, all) : 0;
    var hi = Math.max(1024, max * 1.15);

    buildSvg($("netSvg"), [
      { values: hist.rx, color: "#38bdf8", fill: true, width: 2.2 },
      { values: hist.tx, color: "#fb923c", fill: false, width: 2.0 }
    ], { min: 0, max: hi, key: "n", len: hist.rx.length });

    $("netMax").textContent = "최고 RX " + fmtRate(hist.rx.length ? Math.max.apply(null, hist.rx) : 0);
  }

  /* ---------------- 서비스 ---------------- */
  function renderServices(services){
    var box = $("svcGrid");
    box.innerHTML = "";
    var onCount = 0;

    SVC.forEach(function(pair){
      var unit = pair[0], label = pair[1];
      var st = (services && services[unit]) || "unknown";
      var cls = "svc", stateText = st;
      if (st === "active"){ cls += " st-on"; stateText = "가동 중"; onCount++; }
      else if (st === "inactive"){ cls += " st-off"; stateText = "중지"; }
      else if (st === "failed"){ cls += " st-off"; stateText = "실패"; }
      else if (st === "activating" || st === "deactivating" || st === "reloading"){ cls += " st-warn"; stateText = "전환 중"; }
      else { cls += " st-warn"; }

      var tile = document.createElement("div");
      tile.className = cls;

      var led = document.createElement("span");
      led.className = "led";

      var meta = document.createElement("div");
      meta.className = "svc-meta";

      var nm = document.createElement("div");
      nm.className = "svc-name";
      nm.textContent = label;

      var stEl = document.createElement("div");
      stEl.className = "svc-state";
      stEl.textContent = stateText;

      meta.appendChild(nm);
      meta.appendChild(stEl);
      tile.appendChild(led);
      tile.appendChild(meta);
      box.appendChild(tile);
    });

    $("svcSummary").textContent = onCount + " / " + SVC.length + " 가동";
  }

  /* ---------------- AdGuard ---------------- */
  function el(tag, cls, text){
    var node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text !== undefined && text !== null) node.textContent = text;
    return node;
  }

  function renderAdguard(a){
    var box = $("adgBody");
    box.innerHTML = "";

    if (!a || a.configured === false){
      var running = !!(a && a.running);
      box.appendChild(el("div", "adg-status" + (running ? "" : " off"), running ? "포트 80 정상 실행 중 · 통계 연동 대기" : "AdGuard Home 중지 상태"));
      box.appendChild(el("div", "adg-note", "통계 연동은 서버 환경변수 ADGUARD_USER / ADGUARD_PASS를 설정하면 자동으로 켜집니다."));
      /* AdGuard Home 은 같은 호스트의 80 포트에서 열린다. LAN IP 를 코드에 박지 않고 현재 접속 호스트명으로 만든다. */
      var adgUrl = "http://" + window.location.hostname + "/";
      var link = el("a", "adg-link", adgUrl + " 바로가기 ↗");
      link.href = adgUrl;
      link.target = "_blank";
      link.rel = "noopener";
      box.appendChild(link);
      return;
    }

    if (a.error){
      box.appendChild(el("div", "adg-status" + (a.running ? "" : " off"), a.running ? "실행 중 · 통계 조회 실패" : "AdGuard Home 중지 상태"));
      box.appendChild(el("div", "adg-note", "ADGUARD_URL / 계정 정보를 확인하세요."));
      return;
    }

    box.appendChild(el("div", "adg-status" + (a.running ? "" : " off"), a.running ? "광고 차단 가동 중" : "AdGuard Home 중지 상태"));

    var stats = el("div", "adg-stats");
    var items = [
      ["총 쿼리", fmtNum(a.num_dns_queries)],
      ["차단 수", fmtNum(a.num_blocked_filtering)],
      ["차단율", (Number(a.blocked_pct) || 0).toFixed(1) + "%"],
      ["평균 처리", (Number(a.avg_processing_time) || 0).toFixed(2) + " ms"]
    ];
    items.forEach(function(pair){
      var cell = el("div", "adg-stat");
      cell.appendChild(el("div", "s-label", pair[0]));
      cell.appendChild(el("div", "s-val num", pair[1]));
      stats.appendChild(cell);
    });
    box.appendChild(stats);

    var tops = a.top_blocked_domains || [];
    if (tops.length){
      box.appendChild(el("div", "adg-note", "상위 차단 도메인"));
      var list = el("ul", "adg-top");
      tops.forEach(function(item){
        var li = el("li");
        li.appendChild(el("span", "", item.domain));
        li.appendChild(el("span", "num", fmtNum(item.count)));
        list.appendChild(li);
      });
      box.appendChild(list);
    }
  }

  /* ---------------- 렌더 ---------------- */
  function pickNet(net){
    if (!net) return null;
    var order = ["wlan0", "eth0", "wg0"];
    for (var i = 0; i < order.length; i++){
      if (net[order[i]]) return { name: order[i], data: net[order[i]] };
    }
    var keys = Object.keys(net);
    return keys.length ? { name: keys[0], data: net[keys[0]] } : null;
  }

  function render(d){
    // KPI: 온도
    var t = (d.temp_c === undefined) ? null : d.temp_c;
    var tCls = tempClass(t);
    var kpiTemp = $("kpiTemp");
    kpiTemp.classList.remove("temp-mint", "temp-amber", "temp-red");
    kpiTemp.classList.add(tCls);
    $("vTemp").innerHTML = (t === null ? "--" : Number(t).toFixed(1)) + "<small>°C</small>";
    $("sTemp").textContent = t === null ? "측정 불가" : (t > 70 ? "과열 주의" : (t >= 60 ? "주의 구간" : "안정 구간"));
    $("bTemp").style.width = (t === null ? 0 : Math.max(0, Math.min(100, (t / 85) * 100))) + "%";

    var nowT = $("tempNow");
    nowT.className = tempTint(t);
    nowT.textContent = t === null ? "--°C" : Number(t).toFixed(1) + "°C";

    // KPI: CPU
    var cpu = Number(d.cpu_pct) || 0;
    $("vCpu").innerHTML = cpu.toFixed(1) + "<small>%</small>";
    $("sCpu").textContent = (d.cores || "--") + "코어 · 부하 " + (Number(d.load_1m) || 0).toFixed(2);
    $("bCpu").style.width = Math.max(0, Math.min(100, cpu)) + "%";

    // KPI: RAM
    $("vRam").innerHTML = fmtNum(d.ram_used_mb) + "<small>MB</small>";
    $("sRam").textContent = fmtNum(d.ram_used_mb) + " / " + fmtNum(d.ram_total_mb) + " MB · 스왑 " + fmtNum(d.swap_used_mb) + "/" + fmtNum(d.swap_total_mb) + " MB";
    $("bRam").style.width = Math.max(0, Math.min(100, Number(d.ram_pct) || 0)) + "%";

    // KPI: 디스크
    $("vDisk").innerHTML = Number(d.disk_used_gb || 0).toFixed(1) + "<small>GB</small>";
    $("sDisk").textContent = Number(d.disk_used_gb || 0).toFixed(1) + " / " + Number(d.disk_total_gb || 0).toFixed(1) + " GB · " + Number(d.disk_pct || 0).toFixed(1) + "%";
    $("bDisk").style.width = Math.max(0, Math.min(100, Number(d.disk_pct) || 0)) + "%";

    // 히스토리
    hist.temp.push(t);
    if (hist.temp.length > MAX) hist.temp.shift();

    var netPick = pickNet(d.net);
    var rx = netPick ? Number(netPick.data.rx_bps) || 0 : 0;
    var tx = netPick ? Number(netPick.data.tx_bps) || 0 : 0;
    hist.rx.push(rx);
    hist.tx.push(tx);
    if (hist.rx.length > MAX) hist.rx.shift();
    if (hist.tx.length > MAX) hist.tx.shift();

    $("rxNow").textContent = netPick ? fmtRate(rx) : "--";
    $("txNow").textContent = netPick ? fmtRate(tx) : "--";
    $("netIface").textContent = netPick ? "인터페이스 " + netPick.name : "인터페이스 없음";

    drawTemp(t);
    drawNet();
    renderServices(d.services);
    renderAdguard(d.adguard);

    // 푸터
    $("fHost").textContent = d.hostname || "--";
    $("fKernel").textContent = d.kernel || "--";
    $("fUptime").textContent = fmtUptime(d.uptime_s);
    $("fLoad").textContent = [d.load_1m, d.load_5m, d.load_15m].map(function(v){ return (Number(v) || 0).toFixed(2); }).join(" / ");
    var when = d.ts ? new Date(d.ts * 1000) : new Date();
    $("fTs").textContent = when.toLocaleTimeString("ko-KR", { hour12: false });
  }

  /* ---------------- 통신 ---------------- */
  function fetchStats(){
    if (fetching) return;
    fetching = true;
    $("refreshBtn").classList.add("spin");

    fetch("/api/dash", { cache: "no-store" })
      .then(function(res){
        if (!res.ok) throw new Error("HTTP " + res.status);
        return res.json();
      })
      .then(function(data){
        render(data);
        setLive(paused ? "paused" : "live");
      })
      .catch(function(){
        setLive("offline");
      })
      .then(function(){
        fetching = false;
        $("refreshBtn").classList.remove("spin");
      });
  }

  function restartTimer(){
    if (timer !== null){ clearInterval(timer); timer = null; }
    if (!paused && intervalMs > 0){
      timer = setInterval(fetchStats, intervalMs);
    }
  }

  function setPausedState(){
    paused = true;
    setLive("paused");
    restartTimer();
  }

  $("seg").addEventListener("click", function(ev){
    var btn = ev.target.closest ? ev.target.closest("button") : null;
    if (!btn) return;
    var ms = Number(btn.getAttribute("data-ms")) || 0;
    Array.prototype.forEach.call($("seg").querySelectorAll("button"), function(b){ b.classList.toggle("on", b === btn); });

    if (ms === 0){
      intervalMs = 0;
      setPausedState();
    } else {
      intervalMs = ms;
      paused = false;
      restartTimer();
      fetchStats();
    }
  });

  $("refreshBtn").addEventListener("click", function(){
    fetchStats();
  });

  document.addEventListener("visibilitychange", function(){
    if (!document.hidden && !paused){
      fetchStats();
    }
  });

  renderServices({});
  fetchStats();
  restartTimer();
})();
</script>
</body>
</html>
"""
