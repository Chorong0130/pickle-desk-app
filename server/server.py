import json
import os
import sys
import secrets
import hmac
import threading
import base64
import binascii
import ctypes
import heapq
import math
import platform
import subprocess
import time
import calendar as schedule_cal
import datetime as schedule_dt
import re

from ctypes import wintypes
from contextlib import nullcontext
from datetime import datetime, timezone, timedelta
from pathlib import Path
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs


# ============================================================
# 피클 관제탑 홈서버 (Pickle Home Server)
# Python 3.8 이상 / 외부 라이브러리 사용 없음
# ============================================================

# 원격 PC 브리지(파일·명령·화면). 모듈이 없으면 관제탑 기능만 동작한다.
try:
    from remote_api import RemoteBridge, RemoteError
except ImportError:  # pragma: no cover - 선택 모듈
    RemoteBridge = None

    class RemoteError(Exception):
        """remote_api 모듈이 없을 때 쓰는 대체 예외."""

        def __init__(self, status, error, message=""):
            super().__init__(message or error)
            self.status = int(status)
            self.error = str(error)
            self.message = str(message)


# 라파4 실시간 대시보드 통계 모듈(분리). 없으면 /dash는 비활성.
try:
    from pi_dash import DASH_HTML, get_dash_stats
except Exception:  # pragma: no cover - 선택 모듈
    DASH_HTML = None
    get_dash_stats = None


BASE_DIR = Path(__file__).resolve().parent

DATA_DIR = BASE_DIR / "data"
STATUS_FILE = DATA_DIR / "status.json"
DEVICE_CALENDAR_FILE = DATA_DIR / "device_calendar.json"
CONFIG_FILE = BASE_DIR / "config.json"
ENV_FILE = BASE_DIR / ".env"

HOST = "0.0.0.0"
DEFAULT_PORT = 8787

MAX_BODY_SIZE = 1024 * 1024
REQUEST_TIMEOUT = 15

KST = timezone(timedelta(hours=9))

FILE_LOCK = threading.Lock()
LOG_LOCK = threading.Lock()

# ============================================================
# 온디맨드 라이브 CCTV 상태
# ============================================================

LIVE_DEFAULT_TTL = 45
LIVE_MAX_TTL = 300
LIVE_MAX_FRAME_BYTES = 512 * 1024

LIVE_LOCK = threading.Lock()

LIVE_STATE = {
    "deadline": 0.0,
    "requestedAt": None,
    "viewer": "",
    "frame": None,
    "lastFrameAt": None,
    "note": "",
    "frames": 0,
}

# 거치대의 최신 감시 상태는 서버 메모리에서만 유지한다.
CCTV_STATE_LOCK = threading.Lock()
CCTV_STATE_TTL = 12 * 60 * 60
CCTV_STATE = None
CCTV_STATE_RECEIVED = 0.0

API_TOKEN = ""

# ============================================================
# Windows PC 상태 수집
# ============================================================

class MEMORYSTATUSEX(ctypes.Structure):
    _fields_ = [
        ("dwLength", wintypes.DWORD),
        ("dwMemoryLoad", wintypes.DWORD),
        ("ullTotalPhys", ctypes.c_ulonglong),
        ("ullAvailPhys", ctypes.c_ulonglong),
        ("ullTotalPageFile", ctypes.c_ulonglong),
        ("ullAvailPageFile", ctypes.c_ulonglong),
        ("ullTotalVirtual", ctypes.c_ulonglong),
        ("ullAvailVirtual", ctypes.c_ulonglong),
        ("ullAvailExtendedVirtual", ctypes.c_ulonglong),
    ]


def _pc_kernel32():
    """Windows kernel32 라이브러리를 반환한다."""

    if os.name != "nt":
        raise OSError("Windows API unavailable")

    return ctypes.WinDLL(
        "kernel32",
        use_last_error=True
    )


def _pc_filetime_int(value):
    """FILETIME 구조체의 상위·하위 DWORD를 정수로 합친다."""

    return (
        (int(value.dwHighDateTime) << 32)
        | int(value.dwLowDateTime)
    )


def _pc_cpu_times():
    """Windows 누적 idle/kernel/user CPU 시간을 반환한다."""

    kernel32 = _pc_kernel32()
    function = kernel32.GetSystemTimes

    function.argtypes = [
        ctypes.POINTER(wintypes.FILETIME),
        ctypes.POINTER(wintypes.FILETIME),
        ctypes.POINTER(wintypes.FILETIME),
    ]

    function.restype = wintypes.BOOL

    idle = wintypes.FILETIME()
    kernel = wintypes.FILETIME()
    user = wintypes.FILETIME()

    success = function(
        ctypes.byref(idle),
        ctypes.byref(kernel),
        ctypes.byref(user)
    )

    if not success:
        raise ctypes.WinError(
            ctypes.get_last_error()
        )

    return (
        _pc_filetime_int(idle),
        _pc_filetime_int(kernel),
        _pc_filetime_int(user)
    )


def pc_cpu_percent():
    """두 시점 사이의 CPU 사용률을 계산한다."""

    try:
        idle1, kernel1, user1 = _pc_cpu_times()

        time.sleep(0.15)

        idle2, kernel2, user2 = _pc_cpu_times()

        idle_delta = idle2 - idle1
        kernel_delta = kernel2 - kernel1
        user_delta = user2 - user1

        # GetSystemTimes의 kernel 시간에는 idle 시간이 포함된다.
        total_delta = kernel_delta + user_delta

        if total_delta <= 0 or idle_delta < 0:
            return None

        busy_delta = total_delta - idle_delta

        percent = (
            busy_delta / total_delta * 100
        )

        return round(
            max(0.0, min(100.0, percent)),
            1
        )

    except Exception:
        return None


def pc_memory_status():
    """전체 및 가용 물리 메모리를 조회한다."""

    result = {
        "ramTotalMb": None,
        "ramFreeMb": None,
        "ramUsedPercent": None
    }

    try:
        kernel32 = _pc_kernel32()
        function = kernel32.GlobalMemoryStatusEx

        function.argtypes = [
            ctypes.POINTER(MEMORYSTATUSEX)
        ]

        function.restype = wintypes.BOOL

        memory = MEMORYSTATUSEX()
        memory.dwLength = ctypes.sizeof(
            MEMORYSTATUSEX
        )

        success = function(
            ctypes.byref(memory)
        )

        if not success:
            return result

        total = int(memory.ullTotalPhys)
        available = int(memory.ullAvailPhys)

        result["ramTotalMb"] = round(
            total / (1024 ** 2),
            1
        )

        result["ramFreeMb"] = round(
            available / (1024 ** 2),
            1
        )

        if total > 0:
            result["ramUsedPercent"] = round(
                max(
                    0.0,
                    min(
                        100.0,
                        (total - available) / total * 100
                    )
                ),
                1
            )

    except Exception:
        pass

    return result


def pc_disk_status():
    """server.py가 위치한 디스크의 여유 공간을 조회한다."""

    result = {
        "diskFreeGb": None,
        "diskUsedPercent": None
    }

    try:
        kernel32 = _pc_kernel32()
        function = kernel32.GetDiskFreeSpaceExW

        uint64_pointer = ctypes.POINTER(
            ctypes.c_ulonglong
        )

        function.argtypes = [
            wintypes.LPCWSTR,
            uint64_pointer,
            uint64_pointer,
            uint64_pointer
        ]

        function.restype = wintypes.BOOL

        available = ctypes.c_ulonglong()
        total = ctypes.c_ulonglong()
        free = ctypes.c_ulonglong()

        target = str(
            BASE_DIR.anchor or BASE_DIR
        )

        success = function(
            target,
            ctypes.byref(available),
            ctypes.byref(total),
            ctypes.byref(free)
        )

        if not success:
            return result

        total_bytes = int(total.value)
        free_bytes = int(free.value)

        result["diskFreeGb"] = round(
            free_bytes / (1024 ** 3),
            2
        )

        if total_bytes > 0:
            result["diskUsedPercent"] = round(
                max(
                    0.0,
                    min(
                        100.0,
                        (total_bytes - free_bytes)
                        / total_bytes * 100
                    )
                ),
                1
            )

    except Exception:
        pass

    return result


def pc_uptime_seconds():
    """Windows 부팅 이후의 가동시간을 초 단위로 반환한다."""

    try:
        kernel32 = _pc_kernel32()
        function = kernel32.GetTickCount64

        function.argtypes = []
        function.restype = ctypes.c_ulonglong

        return int(
            function() // 1000
        )

    except Exception:
        return None


def pc_status():
    """PC 상태를 클라이언트용 단일 JSON 객체로 구성한다."""

    try:
        hostname = platform.node() or None

    except Exception:
        hostname = None

    result = {
        "ok": True,
        "online": True,
        "hostname": hostname,
        "cpuPercent": pc_cpu_percent()
    }

    result.update(
        pc_memory_status()
    )

    result.update(
        pc_disk_status()
    )

    result["uptimeSeconds"] = pc_uptime_seconds()
    result["updatedAt"] = now_iso()

    return result


# ============================================================
# Windows PC 전용 원격 제어
# ============================================================

def pc_monitor_off():
    import ctypes
    import threading
    from ctypes import wintypes

    errors = []

    def send():
        try:
            user32 = ctypes.WinDLL("user32", use_last_error=True)
            f = user32.SendMessageTimeoutW
            f.argtypes = [
                wintypes.HWND,
                wintypes.UINT,
                wintypes.WPARAM,
                wintypes.LPARAM,
                wintypes.UINT,
                wintypes.UINT,
                ctypes.POINTER(ctypes.c_size_t),
            ]
            f.restype = ctypes.c_ssize_t

            result = ctypes.c_size_t()
            ctypes.set_last_error(0)
            ok = f(
                0xFFFF,  # HWND_BROADCAST
                0x0112,  # WM_SYSCOMMAND
                0xF170,  # SC_MONITORPOWER
                2,       # OFF
                0x0002 | 0x0001,  # SMTO_ABORTIFHUNG | SMTO_BLOCK
                2000,
                ctypes.byref(result),
            )
            if not ok:
                error = ctypes.get_last_error()
                if error == 1460:  # ERROR_TIMEOUT: best-effort success
                    return
                if error:
                    raise ctypes.WinError(error)
                raise OSError("SendMessageTimeoutW failed without a Win32 error code")
        except Exception as exc:
            errors.append(exc)

    try:
        # HWND_BROADCAST's timeout is per window, not per call.
        # Limit the HTTP handler's wait independently of the Win32 call.
        worker = threading.Thread(target=send, name="monitor-off", daemon=True)
        worker.start()
        worker.join(timeout=2.0)
        if errors:
            raise errors[0]
    except Exception as exc:
        raise RemoteError(500, "monitor_off_failed", str(exc)) from exc

    # Success means the request was attempted, not that the display is off.
    return {"ok": True, "action": "monitor_off"}


def pc_restart(payload):
    """명시적인 확인을 받은 경우에만 Windows를 재시작한다."""

    if payload.get("confirm") != "RESTART":
        raise RemoteError(
            400,
            "confirmation_required"
        )

    delay = payload.get("delay", 3)
    dry_run = payload.get("dryRun", True)

    if (
        type(delay) is not int
        or not 0 <= delay <= 3600
    ):
        raise RemoteError(
            400,
            "invalid_delay"
        )

    if type(dry_run) is not bool:
        raise RemoteError(
            400,
            "invalid_dry_run"
        )

    command = "shutdown /r /t {}".format(delay)

    # 기본값은 dryRun=True이다.
    # 실제 bool False가 전달되어야 재시작을 실행한다.
    if dry_run:
        return {
            "ok": True,
            "dryRun": True,
            "command": command
        }

    if os.name != "nt":
        raise RemoteError(
            501,
            "windows_only"
        )

    system_root = Path(
        os.environ.get(
            "SystemRoot",
            r"C:\Windows"
        )
    )

    shutdown_exe = (
        system_root
        / "System32"
        / "shutdown.exe"
    )

    argv = [
        str(shutdown_exe),
        "/r",
        "/t",
        str(delay)
    ]

    try:
        completed = subprocess.run(
            argv,
            shell=False,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            creationflags=subprocess.CREATE_NO_WINDOW,
            timeout=10,
            check=False
        )

    except (OSError, subprocess.SubprocessError) as error:
        raise RemoteError(
            500,
            "restart_failed",
            str(error)
        ) from error

    if completed.returncode != 0:
        raise RemoteError(
            500,
            "restart_failed",
            "shutdown.exe exit code: {}".format(
                completed.returncode
            )
        )

    return {
        "ok": True,
        "dryRun": False,
        "action": "restart",
        "delay": delay,
        "command": command
    }


READ_PATHS = {
    "/status.json",
    "/api/status",
    "/health",
}

# 원격 PC 브리지: 모든 요청에 Bearer 토큰 인증이 필요하다.
REMOTE_GET_PATHS = {
    "/api/info",
    "/api/system",
    "/api/files",
    "/api/file",
    "/api/file/read",
    "/api/commands",
    "/api/screenshot",
}

REMOTE_POST_PATHS = {
    "/api/file",
    "/api/file/write",
    "/api/run",
    "/api/shell",
    "/api/cctv/event",
}

# ============================================================
# 라이브 CCTV 및 PC 전용 API 경로
# ============================================================

NEW_REMOTE_GET_PATHS = {
    "/api/cctv/live/status",
    "/api/cctv/live/latest.jpg",
    "/api/pc/status",
    "/api/cctv/events",
    "/api/cctv/state",
}

NEW_REMOTE_POST_PATHS = {
    "/api/cctv/live/request",
    "/api/cctv/live/stop",
    "/api/cctv/live/frame",
    "/api/pc/monitor/off",
    "/api/pc/restart",
    "/api/cctv/state",
    "/api/calendar/device",
    "/api/wake-alarm",
}

NEW_REMOTE_PATHS = (
    NEW_REMOTE_GET_PATHS | NEW_REMOTE_POST_PATHS
)

REMOTE_GET_PATHS.update(NEW_REMOTE_GET_PATHS)
REMOTE_POST_PATHS.update(NEW_REMOTE_POST_PATHS)

# 본문이 없는 POST 요청도 허용하는 경로
OPTIONAL_BODY_POST_PATHS = {
    "/api/cctv/live/request",
    "/api/cctv/live/stop",
    "/api/pc/monitor/off",
}

ALL_PATHS = {
    "/status.json",
    "/api/status",
    "/api/checklist",
    "/health",
} | REMOTE_GET_PATHS | REMOTE_POST_PATHS

CCTV_SNAPSHOT_PREFIX = "/api/cctv/snapshot/"
CCTV_SNAPSHOT_PATTERN = re.compile(
    r"([0-9]{4}-[0-9]{2}-[0-9]{2})/"
    r"((?:[01][0-9]|2[0-3])[0-5][0-9][0-5][0-9]"
    r"_[0-9]{3}(?:_[1-9][0-9]{0,8})?)\.jpg"
)

# 원격 브리지 인스턴스(서버 시작 시 한 번 생성)
REMOTE_BRIDGE = None


# ============================================================
# 콘솔 및 시간 처리
# ============================================================

def configure_console():
    """Windows 콘솔에서 한글 출력이 깨지는 현상을 방지한다."""

    try:
        sys.stdout.reconfigure(
            encoding="utf-8",
            errors="replace"
        )
    except (AttributeError, OSError, ValueError):
        pass

    try:
        sys.stderr.reconfigure(
            encoding="utf-8",
            errors="replace"
        )
    except (AttributeError, OSError, ValueError):
        pass


def now_kst():
    """현재 한국 표준시를 반환한다."""

    return datetime.now(KST)


def now_iso():
    """현재 한국 표준시를 ISO8601 문자열로 반환한다."""

    return now_kst().isoformat(timespec="seconds")


# ============================================================
# 온디맨드 라이브 CCTV
# ============================================================

def _live_clear_locked():
    """LIVE_LOCK을 획득한 상태에서 현재 라이브 세션을 초기화한다."""

    LIVE_STATE["deadline"] = 0.0
    LIVE_STATE["requestedAt"] = None
    LIVE_STATE["viewer"] = ""
    LIVE_STATE["frame"] = None
    LIVE_STATE["lastFrameAt"] = None
    LIVE_STATE["note"] = ""

    # frames는 서버 실행 이후 누적 수이므로 초기화하지 않는다.


def _live_remaining_locked():
    """라이브 요청의 남은 TTL을 초 단위로 반환한다."""

    remaining = (
        LIVE_STATE["deadline"] - time.monotonic()
    )

    if remaining <= 0:
        _live_clear_locked()
        return 0

    return math.ceil(remaining)


def cctv_live_request(payload):
    """라이브 요청을 시작하거나 기존 요청의 TTL을 갱신한다."""

    ttl = payload.get("ttl", LIVE_DEFAULT_TTL)
    viewer = payload.get("viewer", "")

    if (
        type(ttl) is not int
        or not 1 <= ttl <= LIVE_MAX_TTL
    ):
        raise RemoteError(
            400,
            "invalid_ttl"
        )

    if not isinstance(viewer, str):
        raise RemoteError(
            400,
            "invalid_viewer"
        )

    with LIVE_LOCK:
        # 이전 요청이 만료되었다면 이전 JPEG를 제거한다.
        _live_remaining_locked()

        requested_at = now_kst().isoformat(
            timespec="milliseconds"
        )

        LIVE_STATE["deadline"] = (
            time.monotonic() + ttl
        )

        LIVE_STATE["requestedAt"] = requested_at
        LIVE_STATE["viewer"] = viewer.strip()[:200]

        return {
            "ok": True,
            "active": True,
            "expiresIn": ttl,
            "requestedAt": requested_at
        }


def cctv_live_stop():
    """현재 라이브 요청을 즉시 종료한다."""

    with LIVE_LOCK:
        _live_clear_locked()

    return {
        "ok": True,
        "active": False
    }


def cctv_live_status():
    """라이브 요청 및 최신 프레임 상태를 반환한다."""

    with LIVE_LOCK:
        remaining = _live_remaining_locked()
        frame = LIVE_STATE["frame"]

        return {
            "ok": True,
            "active": remaining > 0,
            "expiresIn": remaining,
            "hasFrame": frame is not None,
            "lastFrameAt": LIVE_STATE["lastFrameAt"],
            "frames": LIVE_STATE["frames"],
            "frameBytes": (
                len(frame)
                if frame is not None
                else 0
            )
        }


def _live_frame_timestamp(timestamp):
    """epoch 밀리초를 한국 표준시 ISO8601 문자열로 변환한다."""

    if timestamp is None:
        return now_kst().isoformat(
            timespec="milliseconds"
        )

    if type(timestamp) not in (int, float):
        raise RemoteError(
            400,
            "invalid_timestamp"
        )

    try:
        epoch = timestamp / 1000

        if not math.isfinite(epoch) or epoch <= 0:
            raise ValueError("invalid timestamp")

        return datetime.fromtimestamp(
            epoch,
            KST
        ).isoformat(
            timespec="milliseconds"
        )

    except (ValueError, OSError, OverflowError):
        raise RemoteError(
            400,
            "invalid_timestamp"
        )


def cctv_live_frame(payload):
    """라이브 요청이 활성 상태일 때 최신 JPEG 한 장을 저장한다."""

    with LIVE_LOCK:
        remaining = _live_remaining_locked()

        if remaining <= 0:
            raise RemoteError(
                409,
                "live_not_requested"
            )

        encoded = payload.get("imageBase64")
        timestamp = payload.get("timestamp")
        note = payload.get("note", "")

        if not isinstance(encoded, str) or not encoded.strip():
            raise RemoteError(
                400,
                "image_required"
            )

        if not isinstance(note, str):
            raise RemoteError(
                400,
                "invalid_note"
            )

        encoded = encoded.strip()

        prefix = "data:image/jpeg;base64,"

        if encoded.startswith(prefix):
            encoded = encoded[len(prefix):]

        # Base64 인코딩 상태에서 허용 가능한 최대 길이
        max_encoded_bytes = (
            (LIVE_MAX_FRAME_BYTES + 2) // 3 * 4
        )

        if len(encoded) > max_encoded_bytes:
            raise RemoteError(
                413,
                "image_too_large"
            )

        try:
            frame = base64.b64decode(
                encoded,
                validate=True
            )

        except (binascii.Error, ValueError):
            raise RemoteError(
                400,
                "invalid_image"
            )

        if len(frame) > LIVE_MAX_FRAME_BYTES:
            raise RemoteError(
                413,
                "image_too_large"
            )

        # JPEG SOI 및 EOI 시그니처 검증
        if (
            len(frame) < 5
            or not frame.startswith(b"\xff\xd8\xff")
            or not frame.endswith(b"\xff\xd9")
        ):
            raise RemoteError(
                400,
                "invalid_jpeg"
            )

        frame_at = _live_frame_timestamp(timestamp)

        # 디코딩 및 검증 도중 TTL이 만료됐는지 다시 확인한다.
        remaining = _live_remaining_locked()

        if remaining <= 0:
            raise RemoteError(
                409,
                "live_not_requested"
            )

        # 이전 프레임을 덮어쓰므로 저장 목록이 증가하지 않는다.
        LIVE_STATE["frame"] = frame
        LIVE_STATE["lastFrameAt"] = frame_at
        LIVE_STATE["note"] = note.strip()[:500]
        LIVE_STATE["frames"] += 1

        return {
            "ok": True,
            "active": True,
            "expiresIn": remaining,
            "bytes": len(frame)
        }


def cctv_live_latest():
    """현재 라이브 세션의 최신 JPEG 바이트를 반환한다."""

    with LIVE_LOCK:
        remaining = _live_remaining_locked()
        frame = LIVE_STATE["frame"]

        if remaining <= 0 or frame is None:
            raise RemoteError(
                404,
                "frame_not_found"
            )

        return frame


def update_timestamp(data):
    """서버 기준으로 최종 갱신 시각을 설정한다."""

    current = now_kst()

    data["updated_at"] = current.isoformat(
        timespec="seconds"
    )

    data["updated_label"] = (
        f"{current.month}/{current.day} "
        f"{current.strftime('%H:%M')}"
    )

    return data


def get_port():
    """환경변수 PORT를 읽고 유효성을 검사한다."""
    raw_port = os.environ.get(
        "PORT",
        str(DEFAULT_PORT)
    )

    try:
        port = int(raw_port)
    except ValueError:
        raise ValueError(
            "PORT 환경변수는 정수여야 합니다."
        )

    if not 1 <= port <= 65535:
        raise ValueError(
            "PORT는 1부터 65535 사이여야 합니다."
        )

    return port


# ============================================================
# CCTV 이벤트 피드
# ============================================================

CCTV_EVENT_FIELDS = (
    "timestamp",
    "score",
    "note",
    "image",
    "bytes",
    "snapshot_id",
    "image_url"
)


def snapshot_id_from_image(image):
    """저장 상대경로를 검증하고 스냅샷 식별자를 반환한다."""

    if not isinstance(image, str) or not image.startswith("cctv/"):
        return None

    match = CCTV_SNAPSHOT_PATTERN.fullmatch(image[5:])

    if match is None:
        return None

    date_text, stem = match.groups()

    try:
        datetime.strptime(date_text, "%Y-%m-%d")
    except ValueError:
        return None

    # 동일 밀리초에 저장된 파일의 충돌 방지 접미사도 유지한다.
    return "{}/{}".format(date_text, stem)


def cctv_snapshot(path):
    """CCTV 저장 루트 내부의 JPEG만 바이너리로 반환한다."""

    snapshot_id = snapshot_id_from_image(
        "cctv/" + path[len(CCTV_SNAPSHOT_PREFIX):]
    )

    if snapshot_id is None:
        raise RemoteError(404, "snapshot_not_found")

    bridge_lock = getattr(REMOTE_BRIDGE, "_write_lock", None)

    try:
        with bridge_lock if bridge_lock is not None else nullcontext():
            # 루트 자체의 디렉터리 정션 및 심볼릭 링크는 허용한다.
            root_resolved = (BASE_DIR / "cctv").resolve()
            target = (
                root_resolved / (snapshot_id + ".jpg")
            ).resolve()
            # 해석된 실제 루트 외부를 가리키는 경로는 거부한다.
            # relative_to 실패 시 ValueError가 발생하여 404를 반환한다.
            target.relative_to(root_resolved)

            if not target.is_file():
                raise RemoteError(404, "snapshot_not_found")

            with target.open("rb") as source:
                frame = source.read(2 * 1024 * 1024 + 1)

    except (FileNotFoundError, NotADirectoryError, ValueError, RuntimeError):
        raise RemoteError(404, "snapshot_not_found")
    except PermissionError:
        raise RemoteError(403, "snapshot_access_denied")
    except OSError:
        raise RemoteError(500, "snapshot_read_failed")

    if len(frame) > 2 * 1024 * 1024:
        raise RemoteError(413, "image_too_large")

    if len(frame) < 4 or not frame.startswith(b"\xff\xd8"):
        raise RemoteError(404, "snapshot_not_found")

    return frame

CCTV_EVENT_DEFAULT_LIMIT = 20
CCTV_EVENT_MAX_LIMIT = 50
CCTV_EVENT_LOOKBACK_DAYS = 3


def _parse_event_timestamp(value):
    """
    ISO8601 또는 epoch 초/ms를 datetime으로 변환한다.
    시간대가 없는 ISO 문자열은 KST로 해석한다.
    """

    if isinstance(value, bool):
        raise ValueError("invalid timestamp")

    if isinstance(value, str):
        text = value.strip()

        if not text:
            raise ValueError("empty timestamp")

        try:
            numeric = float(text)

        except ValueError:
            parsed = datetime.fromisoformat(text)

            if parsed.tzinfo is None:
                parsed = parsed.replace(tzinfo=KST)

            return parsed.astimezone(KST)

    elif isinstance(value, (int, float)):
        numeric = float(value)

    else:
        raise ValueError("invalid timestamp")

    if not math.isfinite(numeric):
        raise ValueError("invalid timestamp")

    # 기존 remote_api.py의 epoch 밀리초 판별 기준과 호환
    if abs(numeric) > 100000000000:
        numeric /= 1000.0

    return datetime.fromtimestamp(
        numeric,
        KST
    )


def _iter_cctv_events(today, since_at):
    """최근 3일치 JSONL에서 유효한 이벤트만 순회한다."""

    for offset in range(CCTV_EVENT_LOOKBACK_DAYS):

        date = today - timedelta(days=offset)

        events_file = (
            BASE_DIR
            / "cctv"
            / date.isoformat()
            / "events.jsonl"
        )

        try:
            source = events_file.open("rb")

        except FileNotFoundError:
            continue

        with source:
            for raw_line in source:

                if not raw_line.strip():
                    continue

                try:
                    event = json.loads(
                        raw_line,
                        parse_constant=reject_json_constant
                    )

                    if not isinstance(event, dict):
                        continue

                    timestamp = _parse_event_timestamp(
                        event.get("timestamp")
                    )

                    if (
                        since_at is not None
                        and timestamp <= since_at
                    ):
                        continue

                    item = {
                        key: event.get(key)
                        for key in CCTV_EVENT_FIELDS
                    }

                    snapshot_id = snapshot_id_from_image(
                        item.get("image")
                    )

                    item["snapshot_id"] = snapshot_id
                    item["image_url"] = (
                        CCTV_SNAPSHOT_PREFIX + snapshot_id + ".jpg"
                        if snapshot_id is not None
                        else None
                    )

                    # 잘못된 유니코드, NaN 등 응답 불가 값도 제외한다.
                    encode_json(item)

                except (
                    ValueError,
                    TypeError,
                    OSError,
                    OverflowError,
                    RecursionError
                ):
                    continue

                yield timestamp, item


def cctv_events(since=None, limit=None):
    """최근 CCTV 이벤트를 최신순으로 반환한다."""

    since_at = None

    if since is not None:
        try:
            since_at = _parse_event_timestamp(since)

        except (
            ValueError,
            TypeError,
            OSError,
            OverflowError
        ):
            raise RemoteError(
                400,
                "invalid_since"
            )

    if limit is None:
        limit = CCTV_EVENT_DEFAULT_LIMIT

    else:
        try:
            if isinstance(limit, bool):
                raise ValueError("invalid limit")

            limit = int(limit)

        except (
            TypeError,
            ValueError,
            OverflowError
        ):
            raise RemoteError(
                400,
                "invalid_limit"
            )

    if limit <= 0:
        raise RemoteError(
            400,
            "invalid_limit"
        )

    limit = min(
        limit,
        CCTV_EVENT_MAX_LIMIT
    )

    today = now_kst().date()

    # remote_api.py의 CCTV 이벤트 쓰기와 동기화한다.
    # Windows에서 events.jsonl 읽기와 os.replace가 충돌하는 것을
    # 방지하기 위해 기존 브리지 인스턴스의 잠금을 공유한다.
    bridge_lock = getattr(
        REMOTE_BRIDGE,
        "_write_lock",
        None
    )

    read_lock = (
        bridge_lock
        if bridge_lock is not None
        else nullcontext()
    )

    with read_lock:
        # 전체 이벤트를 메모리에 저장하지 않고
        # 최신 limit+1개의 항목만 유지한다.
        newest = heapq.nlargest(
            limit + 1,
            _iter_cctv_events(
                today,
                since_at
            ),
            key=lambda row: row[0]
        )

    has_more = len(newest) > limit

    events = [
        item
        for _, item in newest[:limit]
    ]

    return {
        "ok": True,
        "events": events,
        "serverTime": now_kst().isoformat(
            timespec="milliseconds"
        ),
        "hasMore": has_more
    }


def int_query(value, default):
    """쿼리 문자열 숫자를 안전하게 정수로 변환한다."""

    if value is None or value == "":
        return default

    try:
        return int(value)

    except (TypeError, ValueError):
        return default


# ============================================================
# JSON 처리 및 원자적 파일 저장
# ============================================================

def reject_json_constant(value):
    """표준 JSON에서 허용하지 않는 숫자 표현을 거부한다."""

    raise ValueError(
        f"허용되지 않는 JSON 값: {value}"
    )


def encode_json(data):
    """딕셔너리를 UTF-8 JSON 바이트로 변환한다."""

    return json.dumps(
        data,
        ensure_ascii=False,
        indent=2,
        allow_nan=False
    ).encode("utf-8")


def load_json_file(path):
    """JSON 파일을 읽고 최상위 객체를 검사한다."""

    with path.open(
        "r",
        encoding="utf-8-sig"
    ) as file:
        data = json.load(
            file,
            parse_constant=reject_json_constant
        )

    if not isinstance(data, dict):
        raise ValueError(
            f"{path.name}의 최상위 JSON은 객체여야 합니다."
        )

    # 유효하지 않은 유니코드나 숫자 값도 사전에 검사한다.
    encode_json(data)

    return data


def atomic_write_json(path, data):
    """
    같은 디렉터리에 임시 파일을 작성한 후
    os.replace를 사용해 기존 파일을 원자적으로 교체한다.

    status.json의 임시 파일은 status.json.tmp이다.
    """

    payload = encode_json(data) + b"\n"

    path.parent.mkdir(
        parents=True,
        exist_ok=True
    )

    temp_path = path.with_name(
        path.name + ".tmp"
    )

    try:
        with temp_path.open("wb") as file:
            file.write(payload)
            file.flush()
            os.fsync(file.fileno())

        os.replace(
            str(temp_path),
            str(path)
        )

    except OSError:
        try:
            temp_path.unlink()
        except OSError:
            pass

        raise


# ============================================================
# 초기 관제탑 데이터
# ============================================================

def create_default_status():
    """status.json이 없을 때 사용할 초기 데이터를 생성한다."""

    data = {
        "updated_label": "",
        "updated_at": "",
        "hero_status": "오늘도 정상 운영 중",

        "ddays": [
            {
                "label": "새해",
                "sub": "새로운 한 해의 시작",
                "date": "2027-01-01"
            },
            {
                "label": "프로젝트 마감",
                "sub": "개인 프로젝트 완료 목표",
                "date": "2027-02-15"
            },
            {
                "label": "봄맞이",
                "sub": "새로운 계절 준비",
                "date": "2027-03-01"
            }
        ],

        "watches": [
            {
                "name": "이메일 확인",
                "desc": "새로운 메일 및 중요 공지 확인",
                "freq": "매일"
            },
            {
                "name": "서버 상태 확인",
                "desc": "홈서버 및 외부 접속 상태 점검",
                "freq": "매일"
            },
            {
                "name": "데이터 백업",
                "desc": "중요 파일 및 설정 백업",
                "freq": "매주"
            }
        ],

        "money": [
            {
                "label": "이번 달 생활비",
                "value": "300,000원"
            },
            {
                "label": "비상금",
                "value": "500,000원"
            },
            {
                "label": "저축 목표",
                "value": "1,000,000원"
            }
        ],

        "schedule": [
            {
                "date": "2026-12-15",
                "title": "정기 일정 확인",
                "sub": "다가오는 일정과 할 일 정리"
            },
            {
                "date": "2026-12-20",
                "title": "홈서버 점검",
                "sub": "시스템 상태 및 데이터 백업 확인"
            },
            {
                "date": "2026-12-31",
                "title": "연말 정리",
                "sub": "한 해의 기록 및 다음 목표 정리"
            }
        ],

        "checklist": [
            {
                "key": "desk_chk_example1",
                "title": "오늘의 일정 확인",
                "sub": "캘린더와 예정된 일정 확인",
                "checked": False
            },
            {
                "key": "desk_chk_example2",
                "title": "이메일 확인",
                "sub": "읽지 않은 중요 이메일 확인",
                "checked": False
            },
            {
                "key": "desk_chk_example3",
                "title": "홈서버 상태 점검",
                "sub": "서버 연결 및 데이터 동기화 확인",
                "checked": True
            }
        ],

        "music": [
            {
                "title": "오늘의 플레이리스트",
                "artist": "다양한 아티스트",
                "cover": "",
                "spotify_url": "https://open.spotify.com/"
            },
            {
                "title": "집중을 위한 음악",
                "artist": "다양한 아티스트",
                "cover": "",
                "spotify_url": "https://open.spotify.com/"
            }
        ]
    }

    return update_timestamp(data)


SCHEDULE_KST = schedule_dt.timezone(
    schedule_dt.timedelta(hours=9)
)


def prune_past_schedule(data, now=None) -> int:
    """이미 종료된 일정을 제거하고 제거 건수를 반환한다."""

    if not isinstance(data, dict):
        return 0

    items = data.get("schedule")

    if not isinstance(items, list) or not items:
        return 0

    if now is None:
        now = schedule_dt.datetime.now(
            SCHEDULE_KST
        )

    elif now.tzinfo is None:
        now = now.replace(tzinfo=SCHEDULE_KST)

    else:
        now = now.astimezone(SCHEDULE_KST)

    today = now.date()

    clock = r"(?:[01]?\d|2[0-3]):[0-5]\d"

    time_range_pattern = re.compile(
        r"(?<!\d)(" + clock + r")"
        r"\s*[~～–—-]\s*"
        r"(" + clock + r")(?!\d)"
    )

    single_time_pattern = re.compile(
        r"(?<!\d)(" + clock + r")(?!\d)"
    )

    def resolve_year(month, day):
        candidates = []


        for year in (
            today.year - 1,
            today.year,
            today.year + 1
        ):
            try:
                candidate = schedule_dt.date(
                    year, month, day
                )
                candidates.append(candidate)
            except ValueError:
                continue


        if not candidates:
            raise ValueError("유효하지 않은 일정 날짜")


        return min(
            candidates,
            key=lambda candidate: abs(
                schedule_dt.datetime.combine(
                    candidate,
                    schedule_dt.time.min,
                    tzinfo=SCHEDULE_KST
                ) - now
            )
        )


    def end_of_day(day):
        return schedule_dt.datetime.combine(
            day,
            schedule_dt.time(
                23, 59, 59, 999000
            ),
            tzinfo=SCHEDULE_KST
        )

    def at_clock(day, value):
        hour, minute = map(
            int,
            value.split(":")
        )

        return schedule_dt.datetime.combine(
            day,
            schedule_dt.time(
                hour,
                minute
            ),
            tzinfo=SCHEDULE_KST
        )

    def effective_end(item):
        raw_date = item.get("date")

        if not isinstance(raw_date, str):
            return None

        # 12/14 월, 12/14 (월), 12/14 월요일
        raw_date = re.sub(
            r"\s*(?:"
            r"\([월화수목금토일](?:요일)?\)"
            r"|[월화수목금토일](?:요일)?"
            r")\s*$",
            "",
            raw_date.strip()
        ).strip()

        # 날짜 범위: M/d~d, M/d~M/d
        match = re.fullmatch(
            r"(\d{1,2})/(\d{1,2})"
            r"\s*[~～]\s*"
            r"(?:(\d{1,2})/)?(\d{1,2})",
            raw_date
        )

        if match:
            start_month, start_day, \
                end_month, end_day = match.groups()

            start_month = int(start_month)
            start_day = int(start_day)
            end_month = int(end_month or start_month)
            end_day = int(end_day)

            start_date = resolve_year(
                start_month,
                start_day
            )

            end_year = start_date.year

            if end_month < start_month:
                end_year += 1

            end_date = schedule_dt.date(
                end_year, end_month, end_day
            )

            if end_date < start_date:
                return None

            return end_of_day(end_date)

        # 연도가 없는 단일 날짜: M/d
        match = re.fullmatch(
            r"(\d{1,2})/(\d{1,2})",
            raw_date
        )

        embedded_time = None

        if match:
            month, day = map(int, match.groups())
            date_value = resolve_year(month, day)

        else:
            # YYYY-MM-DD, YYYY.MM.DD, YYYY/MM/DD
            match = re.fullmatch(
                r"(\d{4})([-./])"
                r"(\d{1,2})\2(\d{1,2})",
                raw_date
            )

            if match:
                year, _, month, day = match.groups()

                date_value = schedule_dt.date(
                    int(year), int(month), int(day)
                )

            else:
                formats = (
                    "%Y-%m-%dT%H:%M:%S.%f%z",
                    "%Y-%m-%dT%H:%M:%S%z",
                    "%Y-%m-%dT%H:%M%z",
                    "%Y-%m-%dT%H:%M:%S.%f",
                    "%Y-%m-%dT%H:%M:%S",
                    "%Y-%m-%dT%H:%M",
                    "%Y-%m-%d %H:%M:%S",
                    "%Y-%m-%d %H:%M",
                    "%Y.%m.%d %H:%M:%S",
                    "%Y.%m.%d %H:%M",
                    "%Y/%m/%d %H:%M:%S",
                    "%Y/%m/%d %H:%M"
                )

                for fmt in formats:
                    try:
                        embedded_time = (
                            schedule_dt.datetime.strptime(
                                raw_date, fmt
                            )
                        )
                        break
                    except ValueError:
                        continue

                if embedded_time is None:
                    return None

                if embedded_time.tzinfo is None:
                    embedded_time = (
                        embedded_time.replace(
                            tzinfo=SCHEDULE_KST
                        )
                    )
                else:
                    embedded_time = (
                        embedded_time.astimezone(
                            SCHEDULE_KST
                        )
                    )

                date_value = embedded_time.date()

        # 제목과 부제를 합쳐 시각을 검색한다.
        text = " ".join(
            str(item.get(key) or "")
            for key in ("title", "sub")
        )

        match = time_range_pattern.search(text)

        # 우선순위 1: HH:MM~HH:MM
        if match:
            begin = at_clock(
                date_value,
                match.group(1)
            )

            end = at_clock(
                date_value,
                match.group(2)
            )

            if end < begin:
                end += schedule_dt.timedelta(
                    days=1
                )

            return end

        # 우선순위 2: 단일 HH:MM
        match = single_time_pattern.search(text)

        if match:
            return at_clock(
                date_value, match.group(1)
            )

        # 우선순위 3: ISO 날짜에 포함된 시각
        if embedded_time is not None:
            return embedded_time

        # 우선순위 4: 해당 날짜의 마지막 시각
        return end_of_day(date_value)

    kept_items = []

    for item in items:
        if not isinstance(item, dict):
            kept_items.append(item)
            continue

        try:
            end = effective_end(item)

        except (
            ValueError,
            OverflowError,
            TypeError
        ):
            # 파싱 실패 항목은 삭제하지 않는다.
            end = None

        if end is None or end >= now:
            kept_items.append(item)

    removed_count = (
        len(items) - len(kept_items)
    )

    if removed_count > 0:
        items[:] = kept_items

        print(
            f"[일정 정리] "
            f"지난 일정 {removed_count}건 제거"
        )

    return removed_count


def initialize_status_file():
    """
    데이터 디렉터리와 초기 상태 파일을 준비한다.
    이미 종료된 일정도 시작 시 정리한다.
    """

    with FILE_LOCK:

        DATA_DIR.mkdir(
            parents=True,
            exist_ok=True
        )

        if not STATUS_FILE.exists():

            data = create_default_status()

            prune_past_schedule(data)

            atomic_write_json(
                STATUS_FILE,
                data
            )

            return True

        # 기존 파일의 JSON 검증 및 데이터 로드
        data = load_json_file(
            STATUS_FILE
        )

        # 이미 종료된 일정 정리
        removed_count = prune_past_schedule(
            data
        )

        # 제거된 항목이 있을 때만 파일 갱신
        if removed_count > 0:

            update_timestamp(data)

            atomic_write_json(
                STATUS_FILE,
                data
            )

        return False


def update_cctv_state(payload):
    """거치대의 최신 감시 상태를 검증하여 메모리에 저장한다."""

    global CCTV_STATE, CCTV_STATE_RECEIVED

    fields = (
        "monitoring", "cameraRunning", "autoEnabled", "liveActive"
    )
    state = {}

    for key in fields:
        value = payload.get(key)
        if type(value) is not bool:
            raise RemoteError(400, "invalid_" + key)
        state[key] = value

    name = payload.get("targetDeviceName")
    if not isinstance(name, str) or len(name) > 200:
        raise RemoteError(400, "invalid_targetDeviceName")

    phone = payload.get("phoneAtHome")
    if "phoneAtHome" not in payload or (
        phone is not None and type(phone) is not bool
    ):
        raise RemoteError(400, "invalid_phoneAtHome")

    state["targetDeviceName"] = name
    state["phoneAtHome"] = phone

    with CCTV_STATE_LOCK:
        state["receivedAt"] = now_iso()
        CCTV_STATE_RECEIVED = time.monotonic()
        CCTV_STATE = state

    return {"ok": True, "state": state.copy()}


def read_cctv_state():
    """12시간이 지난 감시 상태는 반환하지 않는다."""

    global CCTV_STATE, CCTV_STATE_RECEIVED

    with CCTV_STATE_LOCK:
        if (
            CCTV_STATE is not None
            and time.monotonic() - CCTV_STATE_RECEIVED >= CCTV_STATE_TTL
        ):
            CCTV_STATE = None
            CCTV_STATE_RECEIVED = 0.0

        return {
            "ok": True,
            "state": CCTV_STATE.copy() if CCTV_STATE is not None else None
        }


def _parse_device_calendar_time(value, all_day):
    """ISO8601 날짜를 검증한다. 시간대가 없으면 KST로 해석한다."""

    if not isinstance(value, str) or len(value) > 64:
        raise ValueError("invalid calendar time")

    if all_day and re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}", value):
        parsed = datetime.strptime(value, "%Y-%m-%d")
    else:
        if not re.fullmatch(
            r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}"
            r"(?::[0-9]{2}(?:\.[0-9]{1,6})?)?"
            r"(?:Z|[+-](?:[01][0-9]|2[0-3]):[0-5][0-9])?",
            value
        ):
            raise ValueError("invalid calendar time")

        text = value[:-1] + "+00:00" if value.endswith("Z") else value

        # Python 3.8에서도 임의의 1~6자리 소수 초를 처리한다.
        text = re.sub(
            r"\.([0-9]{1,6})",
            lambda match: "." + match.group(1).ljust(6, "0"),
            text
        )
        parsed = datetime.fromisoformat(text)

    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=KST)

    return parsed.astimezone(KST)


def replace_device_calendar(payload):
    """기기 캘린더 전체를 검증하고 원자적으로 교체한다."""

    device = payload.get("device")
    items = payload.get("items")

    if (
        not isinstance(device, str)
        or not device.strip()
        or len(device) > 200
    ):
        raise RemoteError(400, "invalid_device")

    if not isinstance(items, list) or len(items) > 200:
        raise RemoteError(400, "invalid_calendar_items")

    # 문자열 필드별 최대 길이를 제한한다.
    limits = {
        "key": 200,
        "title": 500,
        "calendarName": 200,
        "notes": 2000
    }
    valid_items = []

    for item in items:
        if not isinstance(item, dict):
            raise RemoteError(400, "invalid_calendar_item")

        all_day = item.get("allDay")

        if type(all_day) is not bool:
            raise RemoteError(400, "invalid_allDay")

        clean = {}

        for key, limit in limits.items():
            value = item.get(key)

            if not isinstance(value, str) or len(value) > limit:
                raise RemoteError(400, "invalid_calendar_" + key)

            clean[key] = value

        if not clean["key"].strip():
            raise RemoteError(400, "invalid_calendar_key")

        begin = item.get("begin")
        end = item.get("end")

        try:
            begin_at = _parse_device_calendar_time(begin, all_day)
            end_at = _parse_device_calendar_time(end, all_day)

            if end_at < begin_at:
                continue

        except (ValueError, OverflowError, OSError):
            # 날짜를 해석할 수 없는 항목만 제외한다.
            continue

        clean.update(begin=begin, end=end, allDay=all_day)
        valid_items.append(clean)

    with FILE_LOCK:
        data = {
            "device": device,
            "items": valid_items,
            "updatedAt": now_iso()
        }
        atomic_write_json(DEVICE_CALENDAR_FILE, data)

    return {
        "ok": True,
        "count": len(valid_items),
        "skipped": len(items) - len(valid_items),
        "updatedAt": data["updatedAt"]
    }


def read_device_calendar():
    """저장된 기기 캘린더를 읽는다. 파일이 없으면 빈 목록을 반환한다."""

    with FILE_LOCK:
        try:
            data = load_json_file(DEVICE_CALENDAR_FILE)
        except FileNotFoundError:
            return []

    items = data.get("items")

    return items if isinstance(items, list) else []


def read_cctv_ntfy_topic():
    """config.json의 유효한 ntfy 토픽만 반환한다."""

    with FILE_LOCK:
        try:
            config = load_json_file(CONFIG_FILE)
        except (OSError, ValueError, RecursionError):
            return None

    topic = config.get("cctv_ntfy_topic")

    if isinstance(topic, str):
        topic = topic.strip()

        if re.fullmatch(r"[-_A-Za-z0-9]{1,64}", topic):
            return topic

    return None


WAKE_DATE_PATTERN = re.compile(r"^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
WAKE_TIME_PATTERN = re.compile(r"^(?:[01][0-9]|2[0-3]):[0-5][0-9]$")


def _is_valid_iso_date(value):
    try:
        schedule_dt.date.fromisoformat(value)
        return True
    except ValueError:
        return False


def normalize_wake_alarm(data):
    """
    wakeAlarm 객체의 선택 필드(departureDate/departureTime/departMillis/
    skippedDate)를 검증해 보존한다.

    enabled·prepMinutes 기존 필드는 100% 하위 호환을 유지한다.
    건너뛴 날짜(skippedDate)가 있으면 같은 날의 출발 예약 필드는 지운다.
    """

    if not isinstance(data, dict):
        return

    alarm = data.get("wakeAlarm")

    if not isinstance(alarm, dict):
        return

    enabled = alarm.get("enabled", True)

    if type(enabled) is not bool:
        alarm["enabled"] = bool(enabled)

    prep = alarm.get("prepMinutes", 60)

    if type(prep) is bool or not isinstance(prep, (int, float)):
        prep = 60

    try:
        prep = int(prep)
    except (TypeError, ValueError, OverflowError):
        prep = 60

    alarm["prepMinutes"] = max(1, min(240, prep))

    departure_date = alarm.get("departureDate")

    if isinstance(departure_date, str):
        departure_date = departure_date.strip()

    if (
        isinstance(departure_date, str)
        and WAKE_DATE_PATTERN.match(departure_date)
        and _is_valid_iso_date(departure_date)
    ):
        alarm["departureDate"] = departure_date
    else:
        alarm.pop("departureDate", None)

    departure_time = alarm.get("departureTime")

    if (
        isinstance(departure_time, str)
        and WAKE_TIME_PATTERN.match(departure_time.strip())
    ):
        alarm["departureTime"] = departure_time.strip()
    else:
        alarm.pop("departureTime", None)

    depart_millis = alarm.get("departMillis")

    if (
        type(depart_millis) is bool
        or not isinstance(depart_millis, (int, float))
        or depart_millis < 0
        or depart_millis > 10**16
    ):
        alarm.pop("departMillis", None)
    else:
        alarm["departMillis"] = int(depart_millis)

    skipped_date = alarm.get("skippedDate")

    if isinstance(skipped_date, str):
        skipped_date = skipped_date.strip()
    else:
        skipped_date = ""

    if skipped_date and WAKE_DATE_PATTERN.match(skipped_date) and _is_valid_iso_date(skipped_date):
        alarm["skippedDate"] = skipped_date
        alarm.pop("departureDate", None)
        alarm.pop("departureTime", None)
        alarm.pop("departMillis", None)
    else:
        alarm.pop("skippedDate", None)

    updated_millis = alarm.get("updatedAtMillis")

    if (
        type(updated_millis) is bool
        or not isinstance(updated_millis, (int, float))
        or updated_millis < 0
        or updated_millis > 10**16
    ):
        alarm.pop("updatedAtMillis", None)
    else:
        alarm["updatedAtMillis"] = int(updated_millis)


def update_wake_alarm(payload):
    """
    POST /api/wake-alarm

    wakeAlarm 객체만 원자적으로 병합한다. S25U·토스 프론트 어느 쪽에서
    출발 시각을 입력하거나 건너뛰어도 전체 status.json을 갈아엎지 않는다.

    요청 예 (알람 설정):
      {"departureDate":"2026-12-22","departureTime":"08:50",
       "departMillis":1797897000000,"skippedDate":"","updatedBy":"..."}
    요청 예 (오늘 필요 없음):
      {"departureDate":"","departureTime":"","departMillis":0,
       "skippedDate":"2026-12-22","updatedBy":"..."}
    """

    if not isinstance(payload, dict):
        raise RemoteError(400, "invalid_payload")

    def parse_date_field(key):
        value = payload.get(key)
        if value is None:
            return None
        if not isinstance(value, str):
            raise RemoteError(400, "invalid_" + key)
        value = value.strip()
        if value:
            if not WAKE_DATE_PATTERN.match(value):
                raise RemoteError(400, "invalid_" + key)
            if not _is_valid_iso_date(value):
                raise RemoteError(400, "invalid_" + key)
        return value

    def parse_time_field(key):
        value = payload.get(key)
        if value is None:
            return None
        if not isinstance(value, str):
            raise RemoteError(400, "invalid_" + key)
        value = value.strip()
        if value and not WAKE_TIME_PATTERN.match(value):
            raise RemoteError(400, "invalid_" + key)
        return value

    departure_date = parse_date_field("departureDate")
    departure_time = parse_time_field("departureTime")
    skipped_date = parse_date_field("skippedDate")

    depart_millis = payload.get("departMillis")

    if depart_millis is not None:
        if (
            type(depart_millis) is bool
            or not isinstance(depart_millis, (int, float))
            or depart_millis < 0
            or depart_millis > 10**16
        ):
            raise RemoteError(400, "invalid_departMillis")
        depart_millis = int(depart_millis)

    enabled = payload.get("enabled")

    if enabled is not None and type(enabled) is not bool:
        raise RemoteError(400, "invalid_enabled")

    prep = payload.get("prepMinutes")

    if prep is not None:
        if type(prep) is bool or not isinstance(prep, int) or not (1 <= prep <= 240):
            raise RemoteError(400, "invalid_prepMinutes")

    updated_by = payload.get("updatedBy")

    if updated_by is not None:
        if (
            not isinstance(updated_by, str)
            or not updated_by.strip()
            or len(updated_by) > 100
        ):
            raise RemoteError(400, "invalid_updatedBy")
        updated_by = updated_by.strip()

    has_departure_fields = any(
        key in payload
        for key in (
            "departureDate",
            "departureTime",
            "departMillis",
            "skippedDate",
        )
    )

    with FILE_LOCK:
        data = load_json_file(STATUS_FILE)

        if not isinstance(data, dict):
            data = {}

        alarm = data.get("wakeAlarm")

        if not isinstance(alarm, dict):
            alarm = {}

        if enabled is not None:
            alarm["enabled"] = enabled

        if prep is not None:
            alarm["prepMinutes"] = prep

        if has_departure_fields:
            if skipped_date:
                alarm.pop("departureDate", None)
                alarm.pop("departureTime", None)
                alarm.pop("departMillis", None)
                alarm["skippedDate"] = skipped_date
            else:
                alarm.pop("skippedDate", None)

                if depart_millis is not None and depart_millis > 0:
                    if departure_date:
                        alarm["departureDate"] = departure_date
                    else:
                        alarm.pop("departureDate", None)
                    if departure_time:
                        alarm["departureTime"] = departure_time
                    else:
                        alarm.pop("departureTime", None)
                    alarm["departMillis"] = depart_millis
                else:
                    alarm.pop("departureDate", None)
                    alarm.pop("departureTime", None)
                    alarm.pop("departMillis", None)

        alarm.setdefault("enabled", True)
        alarm.setdefault("prepMinutes", 60)

        if updated_by:
            alarm["updatedBy"] = updated_by

        alarm["updatedAt"] = now_iso()
        alarm["updatedAtMillis"] = int(time.time() * 1000)

        data["wakeAlarm"] = alarm

        update_timestamp(data)
        atomic_write_json(STATUS_FILE, data)

    return {
        "ok": True,
        "wakeAlarm": alarm,
        "updatedAt": data.get("updated_at"),
        "time": now_iso(),
    }


def read_status():
    """파일 잠금을 획득한 후 현재 상태를 읽는다."""

    with FILE_LOCK:
        return load_json_file(STATUS_FILE)


def read_status_for_response():
    """
    GET 응답용 상태 데이터를 반환한다.
    지난 일정은 메모리에서만 제거하며,
    실제 status.json 파일에는 저장하지 않는다.
    """

    data = read_status()

    try:
        prune_past_schedule(data)

    except Exception as error:
        print(
            "[경고] GET 일정 정리 실패: "
            f"{error}"
        )

    return data


def replace_status(data):
    """
    전체 관제탑 데이터를 교체하고
    갱신된 상태를 반환한다.
    """

    with FILE_LOCK:

        prune_past_schedule(data)

        normalize_wake_alarm(data)

        update_timestamp(data)

        atomic_write_json(
            STATUS_FILE,
            data
        )

        return data


def update_checklist(key, checked=None, toggle=False):
    """
    체크리스트 항목 하나를 수정한다.

    읽기, 수정, 저장 전체를 하나의 잠금 범위에서 처리하여
    여러 기기의 동시 요청으로 인한 데이터 유실을 방지한다.
    """

    with FILE_LOCK:
        data = load_json_file(STATUS_FILE)

        checklist = data.get("checklist")

        if not isinstance(checklist, list):
            return None

        target = None

        for item in checklist:
            if not isinstance(item, dict):
                continue

            if item.get("key") == key:
                target = item
                break

        if target is None:
            return None

        if toggle:
            current_checked = target.get(
                "checked",
                False
            )

            target["checked"] = (
                current_checked is not True
            )

        else:
            target["checked"] = checked

        update_timestamp(data)

        atomic_write_json(
            STATUS_FILE,
            data
        )

        return data


# ============================================================
# API 토큰 관리
# ============================================================

def read_env_file():
    """
    스크립트와 같은 폴더의 .env 파일을 읽는다.

    지원 형식:
    API_TOKEN=사용자설정토큰
    API_TOKEN="사용자설정토큰"
    API_TOKEN='사용자설정토큰'
    """

    values = {}

    if not ENV_FILE.exists():
        return values

    with ENV_FILE.open(
        "r",
        encoding="utf-8-sig"
    ) as file:
        for raw_line in file:
            line = raw_line.strip()

            if not line:
                continue

            if line.startswith("#"):
                continue

            if "=" not in line:
                continue

            key, value = line.split(
                "=",
                1
            )

            key = key.strip()
            value = value.strip()

            if not key:
                continue

            if len(value) >= 2:
                if (
                    value[0] == value[-1]
                    and value[0] in ("'", '"')
                ):
                    value = value[1:-1]

            values[key] = value

    return values


def load_api_token():
    """
    다음 우선순위로 API 토큰을 결정한다.

    1. 환경변수 API_TOKEN
    2. .env 파일 API_TOKEN
    3. config.json의 api_token
    4. 신규 보안 토큰 생성 및 config.json 저장

    반환값:
    (토큰, 토큰 출처, 신규 생성 여부)
    """

    env_token = os.environ.get(
        "API_TOKEN",
        ""
    ).strip()

    if env_token:
        return (
            env_token,
            "환경변수 API_TOKEN",
            False
        )

    env_values = read_env_file()

    file_token = env_values.get(
        "API_TOKEN",
        ""
    ).strip()

    if file_token:
        return (
            file_token,
            ".env 파일",
            False
        )

    with FILE_LOCK:
        config = {}

        if CONFIG_FILE.exists():
            config = load_json_file(
                CONFIG_FILE
            )

        config_token = config.get(
            "api_token",
            ""
        )

        if isinstance(config_token, str):
            config_token = config_token.strip()

            if config_token:
                return (
                    config_token,
                    "config.json",
                    False
                )

        new_token = secrets.token_urlsafe(32)

        config["api_token"] = new_token

        atomic_write_json(
            CONFIG_FILE,
            config
        )

        return (
            new_token,
            "config.json",
            True
        )


def verify_authorization(header):
    """Bearer 토큰을 상수 시간 비교 방식으로 검증한다."""

    if not isinstance(header, str):
        return False

    parts = header.strip().split()

    if len(parts) != 2:
        return False

    scheme, token = parts

    if scheme.lower() != "bearer":
        return False

    if not token or not API_TOKEN:
        return False

    return hmac.compare_digest(
        token.encode("utf-8"),
        API_TOKEN.encode("utf-8")
    )


# ============================================================
# HTTP 요청 처리
# ============================================================

class PickleRequestHandler(BaseHTTPRequestHandler):

    server_version = "PickleHomeServer/1.0"
    sys_version = ""

    protocol_version = "HTTP/1.0"

    def setup(self):
        super().setup()

        self.connection.settimeout(
            REQUEST_TIMEOUT
        )

    def request_path(self):
        """
        쿼리 문자열을 제외한 요청 경로를 반환한다.

        파일 시스템 경로로 변환하지 않고,
        허용된 API 경로와만 비교한다.
        """

        raw_path = getattr(
            self,
            "path",
            ""
        )

        return raw_path.partition("?")[0]

    def request_query(self):
        """쿼리 문자열을 딕셔너리로 해석한다."""

        raw_path = getattr(self, "path", "")

        _, _, raw_query = raw_path.partition("?")

        if not raw_query:
            return {}

        try:
            return parse_qs(
                raw_query,
                keep_blank_values=True,
                max_num_fields=50
            )

        except ValueError:
            return {}

    def query_value(self, query, name, default=None):
        """쿼리에서 첫 번째 값을 문자열로 돌려준다."""

        values = query.get(name)

        if not values:
            return default

        return values[0]

    def end_headers(self):
        """모든 HTTP 응답에 공통 CORS 헤더를 추가한다."""

        # /api/dash 전용 CORS. 이 요청에만 특정 Origin을 허용하고 나머지 경로는 기존 그대로 둔다.
        if getattr(self, "_dash_cors_only", False):
            self._dash_cors_only = False
            self.send_header(
                "Access-Control-Allow-Origin",
                "https://chorong0130.github.io"
            )
            self.send_header(
                "Vary",
                "Origin"
            )
            self.send_header(
                "Access-Control-Allow-Methods",
                "GET, OPTIONS"
            )
            self.send_header(
                "Access-Control-Allow-Headers",
                "Content-Type"
            )
            super().end_headers()
            return

        self.send_header(
            "Access-Control-Allow-Origin",
            "*"
        )

        self.send_header(
            "Access-Control-Allow-Methods",
            "GET, POST, PATCH, OPTIONS"
        )

        self.send_header(
            "Access-Control-Allow-Headers",
            "Authorization, Content-Type"
        )

        self.send_header(
            "Access-Control-Max-Age",
            "86400"
        )

        super().end_headers()

    def log_request(self, code="-", size="-"):
        """요청 시각, 메서드, 경로, 상태코드를 기록한다."""

        timestamp = now_kst().strftime(
            "%Y-%m-%d %H:%M:%S"
        )

        method = getattr(
            self,
            "command",
            "-"
        ) or "-"

        path = self.request_path() or "-"

        # 제어 문자를 제거하여 로그 위조를 방지한다.
        safe_method = "".join(
            char if char.isprintable() else "?"
            for char in method
        )

        safe_path = "".join(
            char if char.isprintable() else "?"
            for char in path
        )

        with LOG_LOCK:
            print(
                f"[{timestamp}] "
                f"{safe_method} "
                f"{safe_path} "
                f"-> {code}",
                flush=True
            )

    def log_message(self, format, *args):
        """
        기본 HTTP 서버 로그를 비활성화한다.

        요청 로그는 log_request에서 한 줄로 출력한다.
        """

        pass

    def send_json(self, status_code, data, headers=None):
        """JSON 응답을 공통 형식으로 전송한다."""

        payload = encode_json(data)

        try:
            self.send_response(status_code)

            self.send_header(
                "Content-Type",
                "application/json; charset=utf-8"
            )

            self.send_header(
                "Content-Length",
                str(len(payload))
            )

            self.send_header(
                "Cache-Control",
                "no-store"
            )

            if headers:
                for name, value in headers.items():
                    self.send_header(
                        name,
                        value
                    )

            self.end_headers()

            if getattr(self, "command", "") != "HEAD":
                self.wfile.write(payload)
                self.wfile.flush()

        except OSError:
            # 응답 도중 클라이언트가 연결을 종료한 경우이다.
            self.close_connection = True

    def send_live_jpeg(self, frame):
        """최신 라이브 JPEG를 HTTP 바이너리 응답으로 전송한다."""

        if not isinstance(frame, bytes) or not frame:
            self.send_api_error(
                404,
                "frame_not_found"
            )

            return

        try:
            self.send_response(200)

            self.send_header(
                "Content-Type",
                "image/jpeg"
            )

            self.send_header(
                "Content-Length",
                str(len(frame))
            )

            self.send_header(
                "Cache-Control",
                "no-store"
            )

            self.end_headers()

            if getattr(self, "command", "") != "HEAD":
                self.wfile.write(frame)
                self.wfile.flush()

        except OSError:
            self.close_connection = True

    def send_api_error(
        self,
        status_code,
        error,
        headers=None
    ):
        """공통 오류 JSON을 반환한다."""

        self.send_json(
            status_code,
            {
                "ok": False,
                "error": error
            },
            headers
        )

    def send_error(
        self,
        code,
        message=None,
        explain=None
    ):
        """
        http.server의 기본 HTML 오류 응답을
        JSON 오류 응답으로 대체한다.
        """

        self.close_connection = True

        if code == 501:
            path = self.request_path()

            if (
                path not in ALL_PATHS
                and not path.startswith(CCTV_SNAPSHOT_PREFIX)
            ):
                self.send_api_error(
                    404,
                    "not found"
                )
            else:
                self.send_api_error(
                    405,
                    "method not allowed",
                    {
                        "Allow": (
                            "GET, POST, PATCH, OPTIONS"
                        )
                    }
                )

            return

        error_messages = {
            400: "bad request",
            401: "unauthorized",
            403: "forbidden",
            404: "not found",
            405: "method not allowed",
            408: "request timeout",
            411: "length required",
            413: "payload too large",
            414: "uri too long",
            431: "request header too large",
            500: "internal server error",
            505: "http version not supported"
        }

        error = error_messages.get(
            code,
            "http error"
        )

        self.send_api_error(
            code,
            error
        )

    def has_valid_authorization(self):
        """오류 응답 없이 Bearer 인증의 유효성만 검사한다."""

        authorization_headers = self.headers.get_all(
            "Authorization",
            []
        )

        return (
            len(authorization_headers) == 1
            and verify_authorization(authorization_headers[0])
        )

    def require_authentication(self):
        """보호된 요청의 Authorization 헤더를 검증한다."""

        if self.has_valid_authorization():
            return True

        self.send_api_error(
            401,
            "unauthorized",
            {
                "WWW-Authenticate": "Bearer"
            }
        )

        return False

    def read_json_body(self):
        """
        HTTP 요청 본문을 읽고 검증한다.

        실패하면 적절한 오류 응답을 전송하고 None을 반환한다.
        """

        transfer_encoding = self.headers.get(
            "Transfer-Encoding"
        )

        if transfer_encoding is not None:
            self.close_connection = True

            self.send_api_error(
                400,
                "transfer encoding is not supported"
            )

            return None

        content_lengths = self.headers.get_all(
            "Content-Length",
            []
        )

        if len(content_lengths) != 1:
            self.close_connection = True

            self.send_api_error(
                400,
                "invalid content length"
            )

            return None

        raw_length = content_lengths[0].strip()

        if (
            not raw_length
            or not raw_length.isascii()
            or not raw_length.isdecimal()
        ):
            self.send_api_error(
                400,
                "invalid content length"
            )

            return None

        # 비정상적으로 긴 Content-Length 숫자로 인한
        # 정수 변환 오류를 방지한다.
        normalized_length = (
            raw_length.lstrip("0") or "0"
        )

        max_length_text = str(MAX_BODY_SIZE)

        if (
            len(normalized_length)
            > len(max_length_text)
        ):
            self.close_connection = True

            self.send_api_error(
                413,
                "payload too large"
            )

            return None

        content_length = int(
            normalized_length
        )

        if content_length > MAX_BODY_SIZE:
            self.close_connection = True

            self.send_api_error(
                413,
                "payload too large"
            )

            return None

        if content_length == 0:
            self.send_api_error(
                400,
                "empty request body"
            )

            return None

        try:
            raw_body = self.rfile.read(
                content_length
            )

        except TimeoutError:
            self.close_connection = True

            self.send_api_error(
                408,
                "request timeout"
            )

            return None

        except OSError:
            self.close_connection = True

            self.send_api_error(
                400,
                "failed to read request body"
            )

            return None

        if len(raw_body) != content_length:
            self.close_connection = True

            self.send_api_error(
                400,
                "incomplete request body"
            )

            return None

        try:
            decoded_body = raw_body.decode(
                "utf-8-sig"
            )

            data = json.loads(
                decoded_body,
                parse_constant=reject_json_constant
            )

            # UTF-8 인코딩 가능 여부와 JSON 값의 유효성을
            # 실제 파일 저장 전에 검사한다.
            encode_json(data)

        except (
            ValueError,
            UnicodeError,
            RecursionError
        ):
            self.send_api_error(
                400,
                "invalid json"
            )

            return None

        if not isinstance(data, dict):
            self.send_api_error(
                400,
                "json root must be an object"
            )

            return None

        return data

    # --------------------------------------------------------
    # 원격 PC 브리지
    #   GET  /api/info /api/system /api/files /api/file(/read)
    #        /api/commands /api/screenshot
    #   POST /api/file(/write) /api/run /api/shell
    # 모든 경로가 Bearer 토큰을 요구한다.
    # --------------------------------------------------------

    def handle_remote_request(self, path, query):
        """원격 API 요청을 인증·본문 검증 후 실행한다."""

        if not self.require_authentication():
            return

        # 신규 전용 API는 RemoteBridge 인스턴스가 없어도 동작한다.
        # 기존 브리지 API의 동작은 그대로 유지한다.
        if (
            REMOTE_BRIDGE is None
            and path not in NEW_REMOTE_PATHS
        ):
            self.send_api_error(
                501,
                "remote_api_missing"
            )

            return

        body = None

        if getattr(self, "command", "GET") == "POST":

            content_lengths = self.headers.get_all(
                "Content-Length",
                []
            )

            transfer_encoding = self.headers.get(
                "Transfer-Encoding"
            )

            empty_body = (
                not content_lengths
                or (
                    len(content_lengths) == 1
                    and bool(content_lengths[0].strip())
                    and all(
                        char == "0"
                        for char in content_lengths[0].strip()
                    )
                )
            )

            if (
                path in OPTIONAL_BODY_POST_PATHS
                and transfer_encoding is None
                and empty_body
            ):
                body = {}

            else:
                body = self.read_json_body()

                if body is None:
                    return

        try:
            data = self.dispatch_remote(
                path=path,
                query=query,
                body=body
            )

        except RemoteError as error:

            # 신규 API에서 message가 없는 오류는
            # {"ok": false, "error": "..."} 형식으로 반환한다.
            if (
                path in NEW_REMOTE_PATHS
                and not error.message
            ):
                self.send_api_error(
                    error.status,
                    error.error
                )

            else:
                self.send_json(
                    error.status,
                    {
                        "ok": False,
                        "error": error.error,
                        "message": error.message
                    }
                )

            return

        except (OSError, ValueError, RecursionError) as error:
            self.send_json(
                500,
                {
                    "ok": False,
                    "error": "internal_error",
                    "message": str(error)
                }
            )

            return

        # 라이브 JPEG는 JSON으로 인코딩하지 않고 직접 전송한다.
        if path == "/api/cctv/live/latest.jpg":
            self.send_live_jpeg(data)
            return

        self.send_json(
            200,
            data
        )

    def dispatch_remote(self, path, query, body):
        """경로별로 원격 브리지 함수를 호출한다."""

        payload = body if isinstance(body, dict) else {}

        # ----------------------------------------------------
        # 온디맨드 라이브 CCTV
        # ----------------------------------------------------

        if path == "/api/cctv/live/request":
            return cctv_live_request(payload)

        if path == "/api/cctv/live/stop":
            return cctv_live_stop()

        if path == "/api/cctv/live/status":
            return cctv_live_status()

        if path == "/api/cctv/live/frame":
            return cctv_live_frame(payload)

        if path == "/api/cctv/live/latest.jpg":
            return cctv_live_latest()

        # ----------------------------------------------------
        # 집 PC 상태 및 전용 원격 제어
        # ----------------------------------------------------

        if path == "/api/pc/status":
            if platform.system() != "Windows":
                import homepc_bridge
                return homepc_bridge.pc_status_remote()
            return pc_status()

        if path == "/api/pc/monitor/off":
            if platform.system() != "Windows":
                import homepc_bridge
                return homepc_bridge.pc_monitor_off_remote()
            return pc_monitor_off()

        if path == "/api/pc/restart":
            if platform.system() != "Windows":
                import homepc_bridge
                return homepc_bridge.pc_restart_remote(payload)
            return pc_restart(payload)

        # ----------------------------------------------------
        # CCTV 이벤트 피드
        # ----------------------------------------------------

        if path == "/api/cctv/events":
            return cctv_events(
                since=self.query_value(
                    query,
                    "since"
                ),
                limit=self.query_value(
                    query,
                    "limit"
                )
            )

        if path == "/api/cctv/state":
            if self.command == "POST":
                return update_cctv_state(payload)

            return read_cctv_state()

        if path == "/api/calendar/device":
            return replace_device_calendar(payload)

        if path == "/api/wake-alarm":
            return update_wake_alarm(payload)

        # 아래부터 기존 RemoteBridge 분기 유지

        if path == "/api/info":
            return REMOTE_BRIDGE.info()

        if path == "/api/system":
            return REMOTE_BRIDGE.system()

        if path == "/api/commands":
            return REMOTE_BRIDGE.commands()

        if path == "/api/screenshot":
            return REMOTE_BRIDGE.screenshot()

        if path == "/api/files":
            return REMOTE_BRIDGE.list_files(
                path=self.query_value(
                    query,
                    "path",
                    "."
                ),
                limit=int_query(
                    self.query_value(query, "limit"),
                    500
                )
            )

        if path in ("/api/file", "/api/file/read"):
            if path == "/api/file" and payload:
                return self.remote_write_file(payload)

            return REMOTE_BRIDGE.read_file(
                path=self.query_value(
                    query,
                    "path",
                    ""
                ),
                encoding=self.query_value(
                    query,
                    "encoding",
                    "auto"
                ),
                max_bytes=int_query(
                    self.query_value(query, "max_bytes"),
                    1048576
                )
            )

        if path == "/api/file/write":
            return self.remote_write_file(payload)

        if path == "/api/run":
            return REMOTE_BRIDGE.run(
                name=payload.get("name"),
                extra_args=payload.get("extra_args"),
                timeout=payload.get("timeout")
            )

        if path == "/api/shell":
            return REMOTE_BRIDGE.shell(
                command=payload.get("command"),
                timeout=payload.get("timeout"),
                cwd=payload.get("cwd")
            )

        if path == "/api/cctv/event":
            return REMOTE_BRIDGE.cctv_event(
                timestamp=payload.get("timestamp"),
                score=payload.get("score"),
                note=payload.get("note"),
                image_base64=payload.get("imageBase64"),
                test=payload.get("test", False)
            )

        raise RemoteError(
            404,
            "not found",
            "알 수 없는 원격 API 경로입니다."
        )

    def remote_write_file(self, payload):
        """파일 쓰기 요청 본문을 브리지 함수로 전달한다."""

        return REMOTE_BRIDGE.write_file(
            path=payload.get("path"),
            content=payload.get("content"),
            encoding=payload.get(
                "encoding",
                "utf-8"
            ) or "utf-8",
            create_dirs=payload.get(
                "create_dirs",
                False
            ),
            overwrite=payload.get(
                "overwrite",
                True
            )
        )

    # --------------------------------------------------------
    # OPTIONS
    # --------------------------------------------------------

    def do_OPTIONS(self):
        """브라우저의 CORS 사전 요청에 즉시 응답한다."""

        if self.request_path() == "/api/dash":
            self._dash_cors_only = True

        try:
            self.send_response(204)

            self.send_header(
                "Cache-Control",
                "no-store"
            )

            self.end_headers()

        except OSError:
            self.close_connection = True

    # --------------------------------------------------------
    # GET
    # --------------------------------------------------------

    def do_GET(self):
        path = self.request_path()

        # 라파4 실시간 대시보드 (인증 없이 열림, 민감 정보 미노출)
        if path in ("/dash", "/dash/"):
            if DASH_HTML is None:
                self.send_api_error(404, "not found")
                return
            payload = DASH_HTML.encode("utf-8")
            try:
                self.send_response(200)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Content-Length", str(len(payload)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                if getattr(self, "command", "") != "HEAD":
                    self.wfile.write(payload)
                    self.wfile.flush()
            except OSError:
                self.close_connection = True
            return

        if path == "/api/dash":
            self._dash_cors_only = True
            if get_dash_stats is None:
                self.send_api_error(500, "dash unavailable")
                return
            try:
                data = get_dash_stats()
            except Exception:  # noqa: BLE001
                self.send_api_error(500, "dash stats error")
                return
            self.send_json(200, data)
            return

        # 동적 스냅샷 경로는 정확 매칭 경로와 별도로 처리한다.
        if path.startswith(CCTV_SNAPSHOT_PREFIX):
            if not self.require_authentication():
                return

            try:
                frame = cctv_snapshot(path)

            except RemoteError as error:
                self.send_api_error(error.status, error.error)
                return

            self.send_live_jpeg(frame)
            return

        if path in REMOTE_GET_PATHS:
            self.handle_remote_request(
                path=path,
                query=self.request_query()
            )

            return

        if path not in READ_PATHS:
            self.send_api_error(
                404,
                "not found"
            )

            return

        try:
            data = read_status_for_response()

            # 저장된 status.json에 포함된 민감한 확장 항목도 제거한다.
            data.pop("cctv", None)
            data.pop("deviceSchedule", None)

            if self.has_valid_authorization():
                data["deviceSchedule"] = read_device_calendar()
                data["cctv"] = {
                    "ntfyTopic": read_cctv_ntfy_topic()
                }

        except (
            OSError,
            ValueError,
            RecursionError
        ):
            self.send_api_error(
                500,
                "status file error"
            )

            return

        if path == "/health":
            self.send_json(
                200,
                {
                    "ok": True,
                    "updatedAt": data.get(
                        "updated_at"
                    ),
                    "time": now_iso()
                }
            )

            return

        if path in (
            "/status.json",
            "/api/status"
        ):
            self.send_json(
                200,
                data
            )

            return

    # --------------------------------------------------------
    # POST /api/status
    # --------------------------------------------------------

    def do_POST(self):
        path = self.request_path()

        if path in REMOTE_POST_PATHS:
            self.handle_remote_request(
                path=path,
                query=self.request_query()
            )

            return

        if path != "/api/status":
            self.send_api_error(
                404,
                "not found"
            )

            return

        if not self.require_authentication():
            return

        data = self.read_json_body()

        if data is None:
            return

        try:
            updated_data = replace_status(
                data
            )

        except (
            OSError,
            ValueError,
            RecursionError
        ):
            self.send_api_error(
                500,
                "failed to save status"
            )

            return

        self.send_json(
            200,
            updated_data
        )

    # --------------------------------------------------------
    # PATCH /api/checklist
    # --------------------------------------------------------

    def do_PATCH(self):
        path = self.request_path()

        if path != "/api/checklist":
            self.send_api_error(
                404,
                "not found"
            )

            return

        if not self.require_authentication():
            return

        body = self.read_json_body()

        if body is None:
            return

        key = body.get("key")

        if (
            not isinstance(key, str)
            or not key.strip()
        ):
            self.send_api_error(
                400,
                "invalid checklist key"
            )

            return

        has_checked = "checked" in body
        has_toggle = "toggle" in body

        # checked와 toggle 중 하나만 사용할 수 있다.
        if has_checked == has_toggle:
            self.send_api_error(
                400,
                "provide either checked or toggle"
            )

            return

        checked = None
        toggle = False

        if has_checked:
            checked = body["checked"]

            if not isinstance(
                checked,
                bool
            ):
                self.send_api_error(
                    400,
                    "checked must be a boolean"
                )

                return

        if has_toggle:
            if body["toggle"] is not True:
                self.send_api_error(
                    400,
                    "toggle must be true"
                )

                return

            toggle = True

        try:
            updated_data = update_checklist(
                key=key,
                checked=checked,
                toggle=toggle
            )

        except (
            OSError,
            ValueError,
            RecursionError
        ):
            self.send_api_error(
                500,
                "failed to update checklist"
            )

            return

        if updated_data is None:
            self.send_api_error(
                404,
                "unknown key"
            )

            return

        self.send_json(
            200,
            updated_data
        )


# ============================================================
# 서버 실행
# ============================================================

def print_startup_info(
    port,
    token_source,
    token_created,
    status_created
):
    """서버 시작 정보를 한국어로 출력한다."""

    separator = "=" * 64

    print()
    print(separator)
    print("             피클 관제탑 홈서버")
    print("             PICKLE HOME SERVER")
    print(separator)
    print()
    print("서버가 정상적으로 시작되었습니다.")
    print()
    print(f"  로컬 주소   : http://localhost:{port}")
    print(f"  상태 데이터 : http://localhost:{port}/status.json")
    print(f"  상태 확인   : http://localhost:{port}/health")
    print(f"  전체 갱신   : http://localhost:{port}/api/status")
    print(f"  체크리스트  : http://localhost:{port}/api/checklist")
    print()
    print(f"  데이터 파일 : {STATUS_FILE}")
    print(f"  토큰 출처   : {token_source}")

    if status_created:
        print("  데이터 상태 : 초기 샘플 데이터 생성 완료")
    else:
        print("  데이터 상태 : 기존 데이터 불러오기 완료")

    print()
    print("  읽기 요청   : 토큰 없이 접근 가능")
    print("  쓰기 요청   : Bearer 토큰 인증 필요")
    print("  CORS        : 활성화")
    print("  최대 본문   : 1MB")
    print()

    if token_created:
        print(separator)
        print("              신규 API 토큰 생성 완료")
        print(separator)
        print()
        print(API_TOKEN)
        print()
        print("위 토큰을 관제탑 앱의 API 토큰 설정에 입력하세요.")
        print(f"저장 위치: {CONFIG_FILE}")
        print("API 토큰을 다른 사람에게 공개하지 마세요.")
        print(separator)

    else:
        print("기존 API 토큰을 정상적으로 불러왔습니다.")

        if token_source == "config.json":
            print(f"토큰 확인 위치: {CONFIG_FILE}")

        elif token_source == ".env 파일":
            print(f"토큰 확인 위치: {ENV_FILE}")

        else:
            print("토큰 확인 위치: Windows API_TOKEN 환경변수")

    print()
    print("외부 접속이 필요하면 start-tunnel.bat을 실행하세요.")
    print("GET 요청은 공개되므로 개인정보 저장에 주의하세요.")
    print("서버를 종료하려면 Ctrl+C를 누르세요.")
    print()
    print(separator)
    print("요청 로그")
    print(separator)
    print()


def print_remote_info(bridge, port):
    """원격 PC 브리지 설정 상태를 출력한다."""

    separator = "=" * 64

    print(separator)

    if bridge is None:
        print("원격 PC 브리지 : 사용 안 함 (remote_api.py 없음)")
        print("  관제탑 기능만 동작합니다.")
        print()

        return

    print("원격 PC 브리지 : 사용 중 (모든 요청에 Bearer 토큰 필요)")

    if bridge.allow_shell:
        print("  모드       : ⚠ 자유 실행 모드 (allow_shell = true)")
        print("  경로 범위  : 제한 없음 (드라이브 전체)")
        print("  /api/shell : 활성 — 임의 셸 명령 실행 가능")
    else:
        print("  모드       : 안전 모드 (allow_shell = false)")

        root = bridge.allowed_root

        if root is None:
            print("  경로 범위  : 미설정 — 파일 API 사용 불가")
            print("               config.json의 allowed_root 또는")
            print("               PICKLE_ALLOWED_ROOT를 설정하세요.")
        else:
            print(f"  경로 범위  : {root}")

        print("  /api/shell : 비활성")

    print(f"  명령 목록  : {len(bridge.commands().get('commands', []))}개")
    print(f"  정보 조회  : http://localhost:{port}/api/info")
    print(f"  PC 상태    : http://localhost:{port}/api/system")
    print(f"  파일 목록  : http://localhost:{port}/api/files?path=.")
    print(f"  파일 읽기  : http://localhost:{port}/api/file?path=메모.txt")
    print(f"  파일 쓰기  : POST http://localhost:{port}/api/file/write")
    print(f"  명령 실행  : POST http://localhost:{port}/api/run")
    print(f"  화면 캡처  : http://localhost:{port}/api/screenshot")
    print()
    print("  원격 API는 status.json 읽기와 달리 토큰 없이는 거부됩니다.")
    print("  자유 실행 모드는 config.json의 allow_shell 또는")
    print("  PICKLE_ALLOW_SHELL=true 로만 켭니다 (기본값 꺼짐).")
    print()


def main():
    global API_TOKEN
    global REMOTE_BRIDGE

    configure_console()

    try:
        port = get_port()

        (
            API_TOKEN,
            token_source,
            token_created
        ) = load_api_token()

        status_created = initialize_status_file()

    except (
        OSError,
        ValueError,
        RecursionError
    ) as error:
        print()
        print("[오류] 서버 초기화에 실패했습니다.")
        print(f"상세 내용: {error}")
        print()

        return 1

    # 원격 브리지는 config.json·commands.json·환경변수를 읽어 초기화한다.
    # 여기서 실패해도 관제탑(status.json) 기능은 그대로 동작한다.
    if RemoteBridge is not None:
        try:
            REMOTE_BRIDGE = RemoteBridge(BASE_DIR)

        except RemoteError as error:
            REMOTE_BRIDGE = None

            print()
            print("[경고] 원격 브리지를 초기화하지 못했습니다.")
            print(f"상세 내용: {error.message or error.error}")
            print("config.json / commands.json 설정을 확인하세요.")
            print()

    try:
        with ThreadingHTTPServer(
            (HOST, port),
            PickleRequestHandler
        ) as server:

            print_startup_info(
                port=port,
                token_source=token_source,
                token_created=token_created,
                status_created=status_created
            )

            print_remote_info(REMOTE_BRIDGE, port)

            try:
                server.serve_forever(
                    poll_interval=0.5
                )

            except KeyboardInterrupt:
                print()
                print("서버 종료 요청을 받았습니다.")

        print("피클 관제탑 홈서버가 정상적으로 종료되었습니다.")

        return 0

    except KeyboardInterrupt:
        print()
        print("서버가 종료되었습니다.")

        return 0

    except OSError as error:
        print()
        print("[오류] HTTP 서버를 시작할 수 없습니다.")
        print(f"사용 포트: {port}")
        print(f"상세 내용: {error}")
        print()
        print("다른 프로그램이 해당 포트를 사용 중인지 확인하세요.")

        return 1


if __name__ == "__main__":
    sys.exit(main())