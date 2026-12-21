import base64
import json
import os
import subprocess
import time
from datetime import datetime, timezone, timedelta

KST = timezone(timedelta(hours=9))
_CACHE = {"ts": 0.0, "data": None}
_TTL = 5.0

# 집 PC 호스트명. 실제 이름은 코드가 아니라 배포 환경(환경변수 HOME_PC_HOST)에 둔다.
HOME_PC_HOST = os.environ.get("HOME_PC_HOST", "DESKTOP-EXAMPLE")

PS_STATUS = (
    "$os=Get-CimInstance Win32_OperatingSystem;"
    "$d=Get-CimInstance Win32_LogicalDisk -Filter \"DeviceID='C:'\";"
    "$cpu=(Get-CimInstance Win32_Processor | measure LoadPercentage -Average).Average;"
    "$tot=$os.TotalVisibleMemorySize*1024;$free=$os.FreePhysicalMemory*1024;$used=$tot-$free;"
    "$up=[int]((Get-Date)-$os.LastBootUpTime).TotalSeconds;"
    "@{hostname=$env:COMPUTERNAME;cpuPercent=[math]::Round($cpu,1);"
    "ramTotalMb=[math]::Round($tot/1MB,1);ramFreeMb=[math]::Round($free/1MB,1);"
    "ramUsedPercent=[math]::Round(($used/$tot)*100,1);"
    "diskFreeGb=[math]::Round($d.FreeSpace/1GB,1);"
    "diskUsedPercent=[math]::Round((($d.Size-$d.FreeSpace)/$d.Size)*100,1);"
    "uptimeSeconds=$up} | ConvertTo-Json -Compress"
)

def now_iso():
    return datetime.now(KST).isoformat(timespec="seconds")

def _ssh(ps_cmd, timeout=8):
    enc = base64.b64encode(ps_cmd.encode("utf-16le")).decode("ascii")
    return subprocess.run(
        ["ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=4", "homepc",
         "powershell -NoProfile -NonInteractive -EncodedCommand " + enc],
        capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout,
    )

def pc_status_remote():
    now = time.time()
    if _CACHE["data"] is not None and (now - _CACHE["ts"]) < _TTL:
        return _CACHE["data"]
    try:
        r = _ssh(PS_STATUS, timeout=8)
        if r.returncode != 0 or not r.stdout.strip():
            raise RuntimeError(r.stderr.strip() or f"rc={r.returncode}")
        d = json.loads(r.stdout.strip().splitlines()[-1])
        d["ok"] = True
        d["online"] = True
        d["updatedAt"] = now_iso()
        _CACHE["ts"] = now
        _CACHE["data"] = d
        return d
    except Exception as exc:
        return {
            "ok": True,
            "online": False,
            "hostname": HOME_PC_HOST,
            "cpuPercent": None,
            "ramTotalMb": None,
            "ramFreeMb": None,
            "ramUsedPercent": None,
            "diskFreeGb": None,
            "diskUsedPercent": None,
            "uptimeSeconds": None,
            "updatedAt": now_iso(),
            "error": str(exc)[:160],
        }

def pc_monitor_off_remote():
    ps = (
        "$code='[DllImport(\"user32.dll\")] public static extern int SendMessage(int hWnd,int hMsg,int wParam,int lParam);';"
        "$t=Add-Type -MemberDefinition $code -Name Win32 -Namespace N -PassThru;"
        "$t::SendMessage(-1,0x0112,0xF170,2) | Out-Null; 'OK'"
    )
    r = _ssh(ps, timeout=8)
    return {"ok": r.returncode == 0, "action": "monitor_off", "remote": HOME_PC_HOST}

def pc_restart_remote(payload):
    if payload.get("confirm") != "RESTART":
        return {"ok": False, "error": "confirmation_required"}
    delay = payload.get("delay", 3)
    dry_run = payload.get("dryRun", True)
    if type(delay) is not int or not 0 <= delay <= 3600:
        return {"ok": False, "error": "invalid_delay"}
    if dry_run:
        return {"ok": True, "dryRun": True, "delay": delay, "remote": HOME_PC_HOST}
    r = _ssh(f"shutdown /r /t {delay}", timeout=8)
    return {"ok": r.returncode == 0, "action": "restart", "delay": delay, "remote": HOME_PC_HOST}
