"""
피클 관제탑(Pickle Desk) 원격 PC 브리지 모듈.

Python 3.8 이상 및 표준 라이브러리만 사용한다.

주요 기능:
    - PC 시스템 상태 조회
    - 디렉터리 및 파일 조회
    - UTF-8/Base64 파일 읽기 및 쓰기
    - 화이트리스트 기반 명령 실행
    - Windows 화면 캡처
    - 선택적 자유 명령 실행

기본값은 안전 모드(allow_shell=False)이며,
네트워크 라우팅 및 인증은 외부 server.py에서 담당한다.

환경변수:
    PICKLE_ALLOWED_ROOT
    PICKLE_COMMANDS_FILE
    PICKLE_ALLOW_SHELL

안전 모드에서는 commands.json에 등록된 고정 명령만 실행한다.
PowerShell 등의 인터프리터를 통한 안전 모드 우회를 방지하기 위해
안전 모드에서 임의의 extra_args 전달을 제한한다.
"""

import base64
import binascii
import ctypes
import json
import locale
import ntpath
import os
import platform
import shutil
import stat
import string
import struct
import subprocess
import tempfile
import threading
import time

from datetime import datetime, timedelta, timezone
from pathlib import Path
from cctv_notify import CctvNotifier


KST = timezone(timedelta(hours=9))

MAX_PATH_LENGTH = 4096
MAX_FILE_BYTES = 1048576
MAX_OUTPUT_BYTES = 65536
MAX_LIST_LIMIT = 2000
MAX_COMMAND_LENGTH = 8000

DEFAULT_LIST_LIMIT = 500
DEFAULT_RUN_TIMEOUT = 15
MAX_RUN_TIMEOUT = 60

DEFAULT_SHELL_TIMEOUT = 60
MAX_SHELL_TIMEOUT = 120

TRUE_VALUES = {"true", "1", "yes", "on"}
OUTPUT_TRUNCATED_MARKER = "\n…(생략)"


class RemoteError(Exception):
    """원격 PC 브리지의 HTTP 상태 코드 기반 예외."""

    def __init__(
        self,
        status: int,
        error: str,
        message: str = ""
    ) -> None:
        """HTTP 상태 코드, 오류 식별자 및 상세 메시지를 저장한다."""
        self.status = int(status)
        self.error = str(error)
        self.message = str(message)

        super().__init__(self.message or self.error)


def _now_iso() -> str:
    """현재 한국 표준시를 ISO8601 문자열로 반환한다."""
    return datetime.now(KST).isoformat()


def _timestamp_iso(timestamp) -> str:
    """UNIX 타임스탬프를 한국 표준시 ISO8601로 변환한다."""
    return datetime.fromtimestamp(timestamp, KST).isoformat()


def _safe_value(function, default=None):
    """시스템 정보 수집 중 실패한 항목에 한해 기본값을 반환한다."""
    try:
        return function()
    except Exception:
        return default


def _bounded_int(value, default, maximum, field_name):
    """양의 정수를 검증하고 지정된 최댓값을 적용한다."""
    if value is None:
        return default

    if isinstance(value, bool):
        raise RemoteError(
            400,
            "invalid_parameter",
            "{} 값은 양의 정수여야 합니다.".format(field_name)
        )

    try:
        if isinstance(value, float) and not value.is_integer():
            raise ValueError("정수가 아닙니다.")

        result = int(value)

    except (TypeError, ValueError, OverflowError):
        raise RemoteError(
            400,
            "invalid_parameter",
            "{} 값은 양의 정수여야 합니다.".format(field_name)
        )

    if result <= 0:
        raise RemoteError(
            400,
            "invalid_parameter",
            "{} 값은 1 이상이어야 합니다.".format(field_name)
        )

    return min(result, maximum)


def _decode_output(data: bytes) -> str:
    """프로세스 출력 바이트를 운영체제에 적합한 문자열로 변환한다."""
    if not data:
        return ""

    encodings = ["utf-8"]

    if os.name == "nt":
        encodings.extend([
            "cp949",
            locale.getpreferredencoding(False),
            "mbcs"
        ])
    else:
        encodings.append(locale.getpreferredencoding(False))

    checked = set()

    for encoding in encodings:
        if not encoding or encoding in checked:
            continue

        checked.add(encoding)

        try:
            return data.decode(encoding)
        except (UnicodeDecodeError, LookupError):
            continue

    return data.decode("utf-8", errors="replace")


def _raise_os_error(exc, path=None):
    """파일 시스템 예외를 RemoteError로 변환한다."""
    message = str(exc)

    if path is not None:
        message = "{}: {}".format(path, message)

    if isinstance(exc, FileNotFoundError):
        raise RemoteError(404, "not_found", message) from exc

    if isinstance(exc, PermissionError):
        raise RemoteError(403, "permission_denied", message) from exc

    if isinstance(exc, FileExistsError):
        raise RemoteError(409, "already_exists", message) from exc

    if isinstance(exc, NotADirectoryError):
        raise RemoteError(400, "not_directory", message) from exc

    if isinstance(exc, IsADirectoryError):
        raise RemoteError(400, "is_directory", message) from exc

    raise RemoteError(500, "filesystem_error", message) from exc


class _BoundedOutput:
    """프로세스 출력을 제한된 크기의 메모리 버퍼에 저장한다."""

    def __init__(self, maximum=MAX_OUTPUT_BYTES):
        """출력 버퍼와 동기화 잠금을 초기화한다."""
        self.maximum = maximum
        self.buffer = bytearray()
        self.truncated = False
        self.error = None
        self.lock = threading.Lock()

    def consume(self, stream):
        """파이프를 계속 소비하되 지정된 크기까지만 저장한다."""
        try:
            while True:
                if hasattr(stream, "read1"):
                    chunk = stream.read1(8192)
                else:
                    chunk = stream.read(8192)

                if not chunk:
                    break

                with self.lock:
                    remaining = self.maximum - len(self.buffer)

                    if remaining > 0:
                        self.buffer.extend(chunk[:remaining])

                    if len(chunk) > max(remaining, 0):
                        self.truncated = True

        except Exception as exc:
            with self.lock:
                self.error = str(exc)

        finally:
            try:
                stream.close()
            except OSError:
                pass

    def text(self, incomplete=False):
        """저장된 출력을 문자열로 변환하고 생략 여부를 표시한다."""
        with self.lock:
            result = _decode_output(bytes(self.buffer))
            truncated = self.truncated or incomplete
            error = self.error

        if error:
            result += "\n[출력 읽기 오류: {}]".format(error)

        if truncated:
            result += OUTPUT_TRUNCATED_MARKER

        return result


class RemoteBridge:
    """PC 상태, 파일 및 명령 실행 기능을 제공하는 원격 브리지."""

    def __init__(
        self,
        base_dir,
        allowed_root=None,
        commands_path=None,
        allow_shell=None
    ) -> None:
        """환경변수와 설정 파일을 읽어 원격 브리지를 초기화한다."""
        try:
            self._base_dir = Path(base_dir).expanduser().resolve()
        except (OSError, RuntimeError, TypeError, ValueError) as exc:
            raise RemoteError(
                500,
                "invalid_base_dir",
                str(exc)
            ) from exc

        self._config_path = self._base_dir / "config.json"
        self._config = self._load_config()

        self._allow_shell = self._resolve_allow_shell(allow_shell)
        self._allowed_root = self._resolve_allowed_root(allowed_root)
        self._commands_path = self._resolve_commands_path(commands_path)

        self._commands = self._load_commands()

        # 동일 브리지 인스턴스 내 파일 쓰기 작업의 동시 충돌을 방지한다.
        self._write_lock = threading.RLock()

        # CCTV 이벤트 비동기 푸시 알림 관리자
        self._cctv_notifier = CctvNotifier(
            config=self._config
        )

    @property
    def allow_shell(self) -> bool:
        """자유 실행 모드 활성화 여부를 반환한다."""
        return self._allow_shell

    @property
    def allowed_root(self):
        """안전 모드에서 접근 가능한 루트 경로를 반환한다."""
        return self._allowed_root

    def _response(self, **fields) -> dict:
        """공통 응답 필드를 포함한 JSON 호환 딕셔너리를 생성한다."""
        result = {
            "ok": True,
            "allowShell": self._allow_shell
        }

        result.update(fields)

        return result

    def _load_config(self) -> dict:
        """base_dir/config.json 설정 파일을 읽는다."""
        if not self._config_path.exists():
            return {}

        try:
            with self._config_path.open(
                "r",
                encoding="utf-8-sig"
            ) as file:
                config = json.load(file)

            if not isinstance(config, dict):
                raise ValueError(
                    "config.json 최상위 값은 객체여야 합니다."
                )

            return config

        except (OSError, ValueError) as exc:
            raise RemoteError(
                500,
                "invalid_config",
                "config.json을 읽을 수 없습니다: {}".format(exc)
            ) from exc

    def _resolve_config_path(self, value):
        """설정에 지정된 상대 경로를 base_dir 기준으로 해석한다."""
        if value is None or value == "":
            return None

        try:
            path = Path(value).expanduser()

            if not path.is_absolute():
                path = self._base_dir / path

            return path.resolve()

        except (OSError, RuntimeError, TypeError, ValueError) as exc:
            raise RemoteError(
                500,
                "invalid_config_path",
                str(exc)
            ) from exc

    def _resolve_allow_shell(self, explicit_value) -> bool:
        """우선순위에 따라 자유 실행 모드를 결정한다."""
        if explicit_value is not None:
            if not isinstance(explicit_value, bool):
                raise RemoteError(
                    500,
                    "invalid_config",
                    "allow_shell 인자는 bool이어야 합니다."
                )

            return explicit_value

        env_value = os.environ.get("PICKLE_ALLOW_SHELL")

        if env_value is not None:
            return env_value.strip().lower() in TRUE_VALUES

        config_value = self._config.get("allow_shell")

        if isinstance(config_value, bool):
            return config_value

        # 명시적으로 활성화되지 않았다면 항상 안전 모드이다.
        return False

    def _resolve_allowed_root(self, explicit_value):
        """인자, 환경변수, 설정 파일 순으로 허용 루트를 결정한다."""
        if explicit_value is not None:
            value = explicit_value
        else:
            value = os.environ.get("PICKLE_ALLOWED_ROOT")

            if not value:
                value = self._config.get("allowed_root")

        return self._resolve_config_path(value)

    def _resolve_commands_path(self, explicit_value):
        """명령 정의 파일의 경로를 우선순위에 따라 결정한다."""
        if explicit_value is not None:
            return self._resolve_config_path(explicit_value)

        env_value = os.environ.get("PICKLE_COMMANDS_FILE")

        if env_value:
            return self._resolve_config_path(env_value)

        candidates = [
            self._base_dir / "commands.json",
            self._base_dir / "data" / "commands.json"
        ]

        for candidate in candidates:
            if candidate.is_file():
                return candidate.resolve()

        return None

    def _load_commands(self) -> dict:
        """commands.json을 읽고 명령 정의의 유효성을 검사한다."""
        if self._commands_path is None:
            return {}

        try:
            with self._commands_path.open(
                "r",
                encoding="utf-8-sig"
            ) as file:
                payload = json.load(file)

            if not isinstance(payload, dict):
                raise ValueError(
                    "commands.json 최상위 값은 객체여야 합니다."
                )

            raw_commands = payload.get("commands")

            if not isinstance(raw_commands, dict):
                raise ValueError(
                    "commands 항목은 객체여야 합니다."
                )

            commands = {}

            for name, definition in raw_commands.items():
                if not isinstance(name, str) or not name.strip():
                    raise ValueError("명령 이름이 올바르지 않습니다.")

                if not isinstance(definition, dict):
                    raise ValueError(
                        "{} 명령의 정의가 객체가 아닙니다.".format(name)
                    )

                description = definition.get("description", "")
                argv = definition.get("argv")
                timeout = definition.get(
                    "timeout",
                    DEFAULT_RUN_TIMEOUT
                )

                if not isinstance(description, str):
                    raise ValueError(
                        "{} 명령의 description이 올바르지 않습니다."
                        .format(name)
                    )

                if (
                    not isinstance(argv, list)
                    or not argv
                    or not all(
                        isinstance(argument, str)
                        and "\x00" not in argument
                        for argument in argv
                    )
                    or not argv[0].strip()
                ):
                    raise ValueError(
                        "{} 명령의 argv가 올바르지 않습니다."
                        .format(name)
                    )

                timeout = _bounded_int(
                    timeout,
                    DEFAULT_RUN_TIMEOUT,
                    MAX_RUN_TIMEOUT,
                    "timeout"
                )

                commands[name] = {
                    "name": name,
                    "description": description,
                    "argv": list(argv),
                    "timeout": timeout
                }

            return commands

        except (OSError, ValueError, RemoteError) as exc:
            raise RemoteError(
                500,
                "invalid_commands_file",
                "commands.json을 읽을 수 없습니다: {}".format(exc)
            ) from exc

    def _require_allowed_root(self):
        """안전 모드에서 허용 루트가 설정되었는지 검사한다."""
        if not self._allow_shell and self._allowed_root is None:
            raise RemoteError(
                503,
                "no_allowed_root",
                "파일 접근 허용 루트가 설정되지 않았습니다."
            )

    def _validate_path_string(self, path):
        """파일 경로의 자료형, 길이 및 NUL 문자 포함 여부를 검사한다."""
        if not isinstance(path, str):
            raise RemoteError(
                400,
                "invalid_path",
                "path는 문자열이어야 합니다."
            )

        if len(path) > MAX_PATH_LENGTH:
            raise RemoteError(
                403,
                "path_denied",
                "경로의 길이가 4096자를 초과했습니다."
            )

        if "\x00" in path:
            raise RemoteError(
                403,
                "path_denied",
                "경로에 NUL 문자를 사용할 수 없습니다."
            )

    def _is_within_root(self, path) -> bool:
        """실제 경로가 허용 루트 내부에 존재하는지 검사한다."""
        if self._allowed_root is None:
            return False

        try:
            root_real = os.path.normcase(
                os.path.realpath(str(self._allowed_root))
            )

            target_real = os.path.normcase(
                os.path.realpath(str(path))
            )

            common = os.path.commonpath([
                root_real,
                target_real
            ])

            return os.path.normcase(common) == root_real

        except (OSError, ValueError):
            return False

    def _assert_within_root(self, path):
        """안전 모드에서 루트 외부를 가리키는 경로를 거부한다."""
        if self._allow_shell:
            return

        if not self._is_within_root(path):
            raise RemoteError(
                403,
                "path_denied",
                "허용된 루트 디렉터리 밖으로 접근할 수 없습니다."
            )

    def _resolve_path(self, path: str):
        """사용자 경로를 검증하고 실제 파일 시스템 경로로 변환한다."""
        self._require_allowed_root()
        self._validate_path_string(path)

        # 자유 실행 모드에서는 루트 제한을 해제한다.
        if self._allow_shell:
            try:
                if path in ("", "."):
                    if os.name == "nt":
                        home = Path.home()

                        if home.drive:
                            return Path(home.drive + "\\")

                        return Path(
                            self._base_dir.anchor
                        ).resolve()

                    return Path("/")

                target = Path(path)

                if not target.is_absolute():
                    target = self._base_dir / target

                return Path(
                    os.path.realpath(str(target))
                )

            except (OSError, RuntimeError, ValueError) as exc:
                raise RemoteError(
                    400,
                    "invalid_path",
                    str(exc)
                ) from exc

        # Linux에서도 Windows 형식의 절대 경로 및 UNC를 거부한다.
        windows_drive, _ = ntpath.splitdrive(path)

        if (
            os.path.isabs(path)
            or ntpath.isabs(path)
            or windows_drive
            or path.startswith(("/", "\\"))
        ):
            raise RemoteError(
                403,
                "path_denied",
                "안전 모드에서는 상대 경로만 사용할 수 있습니다."
            )

        # Windows 및 POSIX 구분자를 모두 고려하여 검사한다.
        components = path.replace("\\", "/").split("/")

        reserved_windows_names = {
            "CON",
            "PRN",
            "AUX",
            "NUL",
            "CONIN$",
            "CONOUT$"
        }

        reserved_windows_names.update(
            "COM{}".format(number)
            for number in range(1, 10)
        )

        reserved_windows_names.update(
            "LPT{}".format(number)
            for number in range(1, 10)
        )

        reserved_windows_names.update({
            "COM¹", "COM²", "COM³",
            "LPT¹", "LPT²", "LPT³"
        })

        for component in components:
            if component == "..":
                raise RemoteError(
                    403,
                    "path_denied",
                    "상위 디렉터리 이동(..)은 허용되지 않습니다."
                )

            if os.name == "nt" and component not in ("", "."):
                # Windows ADS 및 특수 경로의 우회 접근을 방지한다.
                if (
                    ":" in component
                    or component.endswith(".")
                    or component.endswith(" ")
                    or any(
                        ord(character) < 32
                        for character in component
                    )
                ):
                    raise RemoteError(
                        403,
                        "path_denied",
                        "허용되지 않는 Windows 경로입니다."
                    )

                device_name = (
                    component.split(".")[0].rstrip(" ").upper()
                )

                if device_name in reserved_windows_names:
                    raise RemoteError(
                        403,
                        "path_denied",
                        "Windows 예약 장치에는 접근할 수 없습니다."
                    )

        relative_path = os.path.join(
            *[part for part in components if part]
        ) if any(components) else "."

        try:
            root_real = os.path.realpath(
                str(self._allowed_root)
            )

            target_real = os.path.realpath(
                os.path.join(root_real, relative_path)
            )

            normalized_root = os.path.normcase(root_real)
            normalized_target = os.path.normcase(target_real)

            common = os.path.commonpath([
                normalized_root,
                normalized_target
            ])

            if os.path.normcase(common) != normalized_root:
                raise RemoteError(
                    403,
                    "path_denied",
                    "허용된 루트 밖의 경로에는 접근할 수 없습니다."
                )

            return Path(target_real)

        except RemoteError:
            raise

        except (OSError, ValueError) as exc:
            raise RemoteError(
                403,
                "path_denied",
                "경로 검증에 실패했습니다: {}".format(exc)
            ) from exc

    def _display_path(self, path) -> str:
        """응답용 경로를 안전 모드에서는 상대 경로로 변환한다."""
        if self._allow_shell:
            return str(path)

        self._assert_within_root(path)

        try:
            relative = os.path.relpath(
                str(path),
                str(self._allowed_root)
            )

            return relative.replace(os.sep, "/")

        except (OSError, ValueError) as exc:
            raise RemoteError(
                403,
                "path_denied",
                str(exc)
            ) from exc

    def _memory_info(self) -> dict:
        """운영체제별 전체 메모리와 가용 메모리를 수집한다."""
        result = {
            "totalBytes": None,
            "availableBytes": None,
            "usedPercent": None
        }

        try:
            if os.name == "nt":

                class MEMORYSTATUSEX(ctypes.Structure):
                    """Windows GlobalMemoryStatusEx 구조체."""

                    _fields_ = [
                        ("dwLength", ctypes.c_ulong),
                        ("dwMemoryLoad", ctypes.c_ulong),
                        ("ullTotalPhys", ctypes.c_ulonglong),
                        ("ullAvailPhys", ctypes.c_ulonglong),
                        ("ullTotalPageFile", ctypes.c_ulonglong),
                        ("ullAvailPageFile", ctypes.c_ulonglong),
                        ("ullTotalVirtual", ctypes.c_ulonglong),
                        ("ullAvailVirtual", ctypes.c_ulonglong),
                        ("ullAvailExtendedVirtual", ctypes.c_ulonglong)
                    ]

                memory = MEMORYSTATUSEX()
                memory.dwLength = ctypes.sizeof(MEMORYSTATUSEX)

                function = ctypes.windll.kernel32.GlobalMemoryStatusEx

                function.argtypes = [
                    ctypes.POINTER(MEMORYSTATUSEX)
                ]

                function.restype = ctypes.c_int

                success = function(ctypes.byref(memory))

                if success:
                    result["totalBytes"] = int(
                        memory.ullTotalPhys
                    )

                    result["availableBytes"] = int(
                        memory.ullAvailPhys
                    )

                    result["usedPercent"] = float(
                        memory.dwMemoryLoad
                    )

            elif platform.system() == "Linux":
                values = {}

                with open(
                    "/proc/meminfo",
                    "r",
                    encoding="utf-8"
                ) as file:
                    for line in file:
                        key, separator, value = line.partition(":")

                        if not separator:
                            continue

                        parts = value.strip().split()

                        if not parts:
                            continue

                        try:
                            number = int(parts[0])
                        except ValueError:
                            continue

                        if (
                            len(parts) > 1
                            and parts[1].lower() == "kb"
                        ):
                            number *= 1024

                        values[key] = number

                total = values.get("MemTotal")
                available = values.get("MemAvailable")

                if available is None:
                    free = values.get("MemFree")

                    if free is not None:
                        available = (
                            free
                            + values.get("Buffers", 0)
                            + values.get("Cached", 0)
                        )

                if total is not None:
                    result["totalBytes"] = total

                if available is not None:
                    if total is not None:
                        available = min(available, total)

                    result["availableBytes"] = max(available, 0)

                if total and available is not None:
                    result["usedPercent"] = round(
                        max(
                            0.0,
                            min(
                                100.0,
                                (total - available) / total * 100
                            )
                        ),
                        2
                    )

        except Exception:
            # system() 계약에 따라 수집 실패 항목만 None으로 유지한다.
            pass

        return result

    def _disk_info(self) -> dict:
        """허용 루트 또는 base_dir이 위치한 디스크 정보를 반환한다."""
        target = self._allowed_root or self._base_dir

        result = {
            "path": str(target),
            "totalBytes": None,
            "usedBytes": None,
            "freeBytes": None,
            "usedPercent": None
        }

        try:
            usage = shutil.disk_usage(str(target))

            result["totalBytes"] = int(usage.total)
            result["usedBytes"] = int(usage.used)
            result["freeBytes"] = int(usage.free)

            if usage.total > 0:
                result["usedPercent"] = round(
                    usage.used / usage.total * 100,
                    2
                )

        except (OSError, ValueError):
            pass

        return result

    def _uptime_info(self):
        """시스템 가동 시간과 부팅 시간을 반환한다."""
        uptime = None
        boot_time = None

        try:
            if os.name == "nt":
                function = ctypes.windll.kernel32.GetTickCount64

                function.argtypes = []
                function.restype = ctypes.c_ulonglong

                uptime = int(function() // 1000)

            elif platform.system() == "Linux":
                with open(
                    "/proc/uptime",
                    "r",
                    encoding="utf-8"
                ) as file:
                    value = file.read().strip().split()[0]

                uptime = int(float(value))

            if uptime is not None:
                boot_time = (
                    datetime.now(KST)
                    - timedelta(seconds=uptime)
                ).isoformat()

        except Exception:
            pass

        return uptime, boot_time

    def info(self) -> dict:
        """브리지의 설정 상태 및 지원 기능 정보를 반환한다."""
        return self._response(
            allowedRoot=(
                str(self._allowed_root)
                if self._allowed_root is not None
                else None
            ),
            commandsFile=(
                str(self._commands_path)
                if self._commands_path is not None
                else None
            ),
            commandCount=len(self._commands),
            os=_safe_value(platform.system),
            serverTime=_now_iso()
        )

    def system(self) -> dict:
        """운영체제, CPU, 메모리, 디스크 및 가동 시간을 반환한다."""
        load1 = None
        load5 = None
        load15 = None

        if hasattr(os, "getloadavg"):
            try:
                loads = os.getloadavg()

                load1 = round(float(loads[0]), 2)
                load5 = round(float(loads[1]), 2)
                load15 = round(float(loads[2]), 2)

            except (OSError, ValueError):
                pass

        uptime, boot_time = self._uptime_info()

        return self._response(
            os={
                "system": _safe_value(platform.system),
                "release": _safe_value(platform.release),
                "version": _safe_value(platform.version),
                "machine": _safe_value(platform.machine),
                "hostname": _safe_value(platform.node),
                "python": _safe_value(platform.python_version)
            },
            cpu={
                "count": _safe_value(os.cpu_count),
                "load1": load1,
                "load5": load5,
                "load15": load15,
                "percent": None
            },
            memory=self._memory_info(),
            disk=self._disk_info(),
            uptimeSeconds=uptime,
            bootTime=boot_time,
            time=_now_iso()
        )

    def _list_windows_drives(self, limit: int) -> dict:
        """자유 실행 모드에서 사용 가능한 Windows 드라이브를 조회한다."""
        entries = []

        for letter in string.ascii_uppercase:
            drive = "{}:\\".format(letter)

            if os.path.exists(drive):
                entries.append({
                    "name": drive,
                    "type": "drive",
                    "size": None,
                    "modified": None
                })

        return self._response(
            path=".",
            entries=entries[:limit],
            truncated=len(entries) > limit
        )

    def list_files(
        self,
        path: str = ".",
        limit: int = 500
    ) -> dict:
        """디렉터리의 파일과 하위 디렉터리 목록을 반환한다."""
        self._require_allowed_root()
        self._validate_path_string(path)

        limit = _bounded_int(
            limit,
            DEFAULT_LIST_LIMIT,
            MAX_LIST_LIMIT,
            "limit"
        )

        if (
            self._allow_shell
            and os.name == "nt"
            and path in ("", ".")
        ):
            return self._list_windows_drives(limit)

        target = self._resolve_path(path)

        try:
            self._assert_within_root(target)

            target_stat = target.stat()

            if not stat.S_ISDIR(target_stat.st_mode):
                raise RemoteError(
                    400,
                    "not_directory",
                    "지정된 경로가 디렉터리가 아닙니다."
                )

            entries = []

            with os.scandir(str(target)) as iterator:
                for entry in iterator:
                    # 루트 외부를 가리키는 링크의 정보도 노출하지 않는다.
                    if (
                        not self._allow_shell
                        and not self._is_within_root(entry.path)
                    ):
                        continue

                    try:
                        entry_stat = entry.stat(
                            follow_symlinks=True
                        )

                    except FileNotFoundError:
                        # 목록 조회 중 삭제된 항목은 제외한다.
                        continue

                    if stat.S_ISDIR(entry_stat.st_mode):
                        entry_type = "dir"
                        entry_size = 0

                    elif stat.S_ISREG(entry_stat.st_mode):
                        entry_type = "file"
                        entry_size = int(entry_stat.st_size)

                    else:
                        # 소켓, FIFO 및 장치 파일은 목록에서 제외한다.
                        continue

                    entries.append({
                        "name": entry.name,
                        "type": entry_type,
                        "size": entry_size,
                        "modified": _timestamp_iso(
                            entry_stat.st_mtime
                        )
                    })

            # 디렉터리를 먼저 표시하고 이름 오름차순으로 정렬한다.
            entries.sort(
                key=lambda item: (
                    item["type"] != "dir",
                    item["name"].casefold(),
                    item["name"]
                )
            )

            return self._response(
                path=self._display_path(target),
                entries=entries[:limit],
                truncated=len(entries) > limit
            )

        except RemoteError:
            raise

        except OSError as exc:
            _raise_os_error(exc, target)

    def read_file(
        self,
        path: str,
        encoding: str = "auto",
        max_bytes: int = 1048576
    ) -> dict:
        """파일을 지정된 최대 크기까지 읽어 UTF-8 또는 Base64로 반환한다."""
        self._require_allowed_root()

        target = self._resolve_path(path)

        if encoding not in ("auto", "utf-8", "base64"):
            raise RemoteError(
                400,
                "invalid_encoding",
                "encoding은 auto, utf-8, base64 중 하나여야 합니다."
            )

        max_bytes = _bounded_int(
            max_bytes,
            MAX_FILE_BYTES,
            MAX_FILE_BYTES,
            "max_bytes"
        )

        try:
            self._assert_within_root(target)

            target_stat = target.stat()

            if stat.S_ISDIR(target_stat.st_mode):
                raise RemoteError(
                    400,
                    "is_directory",
                    "디렉터리는 파일로 읽을 수 없습니다."
                )

            if not stat.S_ISREG(target_stat.st_mode):
                raise RemoteError(
                    400,
                    "invalid_file_type",
                    "일반 파일만 읽을 수 있습니다."
                )

            with target.open("rb") as file:
                file_stat = os.fstat(file.fileno())

                if not stat.S_ISREG(file_stat.st_mode):
                    raise RemoteError(
                        400,
                        "invalid_file_type",
                        "일반 파일만 읽을 수 있습니다."
                    )

                self._assert_within_root(target)

                # 1바이트를 추가로 읽어 실제 잘림 여부를 확인한다.
                raw = file.read(max_bytes + 1)

            truncated = (
                len(raw) > max_bytes
                or file_stat.st_size > max_bytes
            )

            raw = raw[:max_bytes]

            if encoding == "base64":
                result_encoding = "base64"
                content = base64.b64encode(raw).decode("ascii")

            elif encoding == "utf-8":
                try:
                    content = raw.decode("utf-8")
                    result_encoding = "utf-8"

                except UnicodeDecodeError as exc:
                    raise RemoteError(
                        400,
                        "invalid_utf8",
                        "파일을 UTF-8로 디코딩할 수 없습니다."
                    ) from exc

            else:
                try:
                    content = raw.decode("utf-8")
                    result_encoding = "utf-8"

                except UnicodeDecodeError:
                    content = base64.b64encode(raw).decode("ascii")
                    result_encoding = "base64"

            return self._response(
                path=self._display_path(target),
                size=int(file_stat.st_size),
                modified=_timestamp_iso(file_stat.st_mtime),
                encoding=result_encoding,
                content=content,
                truncated=truncated
            )

        except RemoteError:
            raise

        except OSError as exc:
            _raise_os_error(exc, target)

    def _decode_file_content(
        self,
        content: str,
        encoding: str
    ) -> bytes:
        """UTF-8 또는 Base64 입력을 파일 쓰기용 바이트로 변환한다."""
        if not isinstance(content, str):
            raise RemoteError(
                400,
                "invalid_content",
                "content는 문자열이어야 합니다."
            )

        if encoding == "utf-8":
            if len(content) > MAX_FILE_BYTES:
                raise RemoteError(
                    413,
                    "content_too_large",
                    "파일 크기는 최대 1MB입니다."
                )

            try:
                raw = content.encode("utf-8")

            except UnicodeEncodeError as exc:
                raise RemoteError(
                    400,
                    "invalid_content",
                    "UTF-8로 인코딩할 수 없는 문자열입니다."
                ) from exc

        elif encoding == "base64":
            maximum_encoded_length = (
                (MAX_FILE_BYTES + 2) // 3
            ) * 4

            if len(content) > maximum_encoded_length:
                raise RemoteError(
                    413,
                    "content_too_large",
                    "파일 크기는 최대 1MB입니다."
                )

            try:
                raw = base64.b64decode(
                    content.encode("ascii"),
                    validate=True
                )

            except (
                ValueError,
                UnicodeEncodeError,
                binascii.Error
            ) as exc:
                raise RemoteError(
                    400,
                    "invalid_base64",
                    "올바르지 않은 Base64 데이터입니다."
                ) from exc

        else:
            raise RemoteError(
                400,
                "invalid_encoding",
                "encoding은 utf-8 또는 base64여야 합니다."
            )

        if len(raw) > MAX_FILE_BYTES:
            raise RemoteError(
                413,
                "content_too_large",
                "디코딩된 파일 크기는 최대 1MB입니다."
            )

        return raw

    def write_file(
        self,
        path: str,
        content: str,
        encoding: str = "utf-8",
        create_dirs: bool = False,
        overwrite: bool = True
    ) -> dict:
        """임시 파일 및 원자적 교체를 이용해 파일을 저장한다."""
        self._require_allowed_root()

        if not isinstance(create_dirs, bool):
            raise RemoteError(
                400,
                "invalid_parameter",
                "create_dirs는 bool이어야 합니다."
            )

        if not isinstance(overwrite, bool):
            raise RemoteError(
                400,
                "invalid_parameter",
                "overwrite는 bool이어야 합니다."
            )

        target = self._resolve_path(path)
        raw = self._decode_file_content(content, encoding)

        temporary_path = None

        with self._write_lock:
            try:
                self._assert_within_root(target)

                parent = target.parent

                self._assert_within_root(parent)

                existed = target.exists()

                if existed:
                    target_stat = target.stat()

                    if stat.S_ISDIR(target_stat.st_mode):
                        raise RemoteError(
                            400,
                            "is_directory",
                            "디렉터리를 파일로 덮어쓸 수 없습니다."
                        )

                    if not stat.S_ISREG(target_stat.st_mode):
                        raise RemoteError(
                            400,
                            "invalid_file_type",
                            "일반 파일만 덮어쓸 수 있습니다."
                        )

                    if not overwrite:
                        raise RemoteError(
                            409,
                            "already_exists",
                            "이미 존재하는 파일입니다."
                        )

                if not parent.exists():
                    if not create_dirs:
                        raise RemoteError(
                            404,
                            "parent_not_found",
                            "상위 디렉터리가 존재하지 않습니다."
                        )

                    parent.mkdir(
                        parents=True,
                        exist_ok=True
                    )

                if not parent.is_dir():
                    raise RemoteError(
                        400,
                        "not_directory",
                        "상위 경로가 디렉터리가 아닙니다."
                    )

                self._assert_within_root(parent)
                self._assert_within_root(target)

                # 원자적 교체를 위해 대상 파일과 동일한 디렉터리에
                # 임시 파일을 생성한다.
                with tempfile.NamedTemporaryFile(
                    mode="wb",
                    prefix=".pickle-",
                    suffix=".tmp",
                    dir=str(parent),
                    delete=False
                ) as temporary_file:
                    temporary_path = Path(
                        temporary_file.name
                    )

                    temporary_file.write(raw)
                    temporary_file.flush()

                    os.fsync(temporary_file.fileno())

                self._assert_within_root(temporary_path)
                self._assert_within_root(parent)
                self._assert_within_root(target)

                if target.exists() and target.is_dir():
                    raise RemoteError(
                        400,
                        "is_directory",
                        "디렉터리를 파일로 덮어쓸 수 없습니다."
                    )

                if overwrite:
                    # 기존 파일이 있더라도 원자적으로 교체한다.
                    existed = target.exists()

                    os.replace(
                        str(temporary_path),
                        str(target)
                    )

                    temporary_path = None

                else:
                    # os.replace는 다른 프로세스가 생성한 파일까지
                    # 덮어쓸 수 있으므로, 덮어쓰기 금지 모드에서는
                    # 원자적인 하드링크 생성을 이용한다.
                    os.link(
                        str(temporary_path),
                        str(target)
                    )

                    existed = False

                    temporary_path.unlink()
                    temporary_path = None

                result_stat = target.stat()

                return self._response(
                    path=self._display_path(target),
                    size=int(result_stat.st_size),
                    modified=_timestamp_iso(
                        result_stat.st_mtime
                    ),
                    created=not existed
                )

            except RemoteError:
                raise

            except OSError as exc:
                _raise_os_error(exc, target)

            finally:
                # 실패한 경우에도 임시 파일을 최대한 정리한다.
                if temporary_path is not None:
                    try:
                        temporary_path.unlink()

                    except FileNotFoundError:
                        pass

                    except OSError:
                        pass

    def commands(self) -> dict:
        """실행 가능한 화이트리스트 명령 목록을 반환한다."""
        entries = []

        for definition in self._commands.values():
            entries.append({
                "name": definition["name"],
                "description": definition["description"],
                "argv": list(definition["argv"]),
                "timeout": definition["timeout"]
            })

        return self._response(commands=entries)

    def _execute_process(
        self,
        arguments,
        timeout,
        cwd,
        use_shell=False
    ) -> dict:
        """프로세스를 실행하고 제한된 출력 및 종료 상태를 반환한다."""
        started = time.monotonic()

        stdout_buffer = _BoundedOutput()
        stderr_buffer = _BoundedOutput()

        process = None
        timed_out = False
        returncode = -1

        creation_flags = 0

        if os.name == "nt":
            creation_flags = getattr(
                subprocess,
                "CREATE_NO_WINDOW",
                0
            )

        try:
            process = subprocess.Popen(
                arguments,
                shell=use_shell,
                cwd=str(cwd) if cwd is not None else None,
                stdin=subprocess.DEVNULL,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                creationflags=creation_flags
            )

        except (OSError, ValueError, subprocess.SubprocessError) as exc:
            return {
                "returncode": -1,
                "stdout": "",
                "stderr": str(exc),
                "durationMs": int(
                    (time.monotonic() - started) * 1000
                ),
                "timedOut": False
            }

        stdout_thread = threading.Thread(
            target=stdout_buffer.consume,
            args=(process.stdout,),
            daemon=True
        )

        stderr_thread = threading.Thread(
            target=stderr_buffer.consume,
            args=(process.stderr,),
            daemon=True
        )

        stdout_thread.start()
        stderr_thread.start()

        try:
            try:
                returncode = process.wait(
                    timeout=timeout
                )

            except subprocess.TimeoutExpired:
                timed_out = True

                try:
                    process.kill()

                except ProcessLookupError:
                    pass

                try:
                    process.wait(timeout=3)

                except subprocess.TimeoutExpired:
                    pass

                returncode = (
                    process.returncode
                    if process.returncode is not None
                    else -1
                )

        except (OSError, subprocess.SubprocessError) as exc:
            with stderr_buffer.lock:
                stderr_buffer.error = str(exc)

            returncode = -1

        finally:
            # 자식 프로세스가 파이프를 상속한 경우의 무한 대기를 방지한다.
            stdout_thread.join(timeout=0.5)
            stderr_thread.join(timeout=0.5)

        stdout = stdout_buffer.text(
            incomplete=stdout_thread.is_alive()
        )

        stderr = stderr_buffer.text(
            incomplete=stderr_thread.is_alive()
        )

        if timed_out:
            stderr += (
                "\n[명령 실행 제한 시간 {}초를 초과했습니다.]"
                .format(timeout)
            )

        return {
            "returncode": int(returncode),
            "stdout": stdout,
            "stderr": stderr,
            "durationMs": int(
                (time.monotonic() - started) * 1000
            ),
            "timedOut": timed_out
        }

    def run(
        self,
        name: str,
        extra_args=None,
        timeout=None
    ) -> dict:
        """등록된 화이트리스트 명령을 shell=False 방식으로 실행한다."""
        if not isinstance(name, str) or not name.strip():
            raise RemoteError(
                400,
                "invalid_command",
                "명령 이름은 비어 있지 않은 문자열이어야 합니다."
            )

        definition = self._commands.get(name)

        if definition is None:
            raise RemoteError(
                404,
                "command_not_found",
                "등록되지 않은 명령입니다: {}".format(name)
            )

        if extra_args is None:
            extra_args = []

        if (
            not isinstance(extra_args, list)
            or not all(
                isinstance(argument, str)
                and "\x00" not in argument
                for argument in extra_args
            )
        ):
            raise RemoteError(
                400,
                "invalid_extra_args",
                "extra_args는 문자열 리스트여야 합니다."
            )

        if extra_args and not self._allow_shell:
            # shell=False만으로 PowerShell 인터프리터의 코드 실행이나
            # 개별 프로그램의 위험한 옵션 사용을 막을 수는 없다.
            # 안전 모드에서는 등록된 고정 argv만 허용한다.
            raise RemoteError(
                403,
                "extra_args_denied",
                "안전 모드에서는 임의의 추가 인자를 허용하지 않습니다."
            )

        argv = list(definition["argv"])
        argv.extend(extra_args)

        execution_timeout = _bounded_int(
            timeout,
            definition["timeout"],
            MAX_RUN_TIMEOUT,
            "timeout"
        )

        execution_argv = list(argv)

        # Windows의 배치 파일은 shell=False라도 운영체제에 의해
        # 셸에서 실행될 수 있으므로 안전 모드에서 제한한다.
        if not self._allow_shell and os.name == "nt":
            executable = shutil.which(execution_argv[0])

            if executable is not None:
                suffix = Path(executable).suffix.lower()

                if suffix not in (".exe", ".com"):
                    raise RemoteError(
                        403,
                        "unsafe_executable",
                        "안전 모드에서는 배치 및 스크립트 실행을 허용하지 않습니다."
                    )

                execution_argv[0] = executable

        result = self._execute_process(
            execution_argv,
            execution_timeout,
            self._base_dir,
            use_shell=False
        )

        return self._response(
            name=name,
            argv=argv,
            **result
        )

    def screenshot(self) -> dict:
        """Windows의 현재 사용자 세션 화면을 PNG로 캡처한다."""
        if os.name != "nt":
            raise RemoteError(
                501,
                "unsupported",
                "화면 캡처는 Windows에서만 지원합니다."
            )

        powershell = shutil.which("powershell.exe")

        if powershell is None:
            powershell = shutil.which("powershell")

        if powershell is None:
            raise RemoteError(
                501,
                "unsupported",
                "PowerShell을 찾을 수 없습니다."
            )

        script = r"""
$ErrorActionPreference = 'Stop'

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing

$bounds = [System.Windows.Forms.SystemInformation]::VirtualScreen

if ($bounds.Width -le 0 -or $bounds.Height -le 0) {
    throw 'No interactive display is available.'
}

$bitmap = $null
$graphics = $null

try {
    $bitmap = New-Object System.Drawing.Bitmap(
        $bounds.Width,
        $bounds.Height
    )

    $graphics = [System.Drawing.Graphics]::FromImage($bitmap)

    $graphics.CopyFromScreen(
        $bounds.Left,
        $bounds.Top,
        0,
        0,
        $bitmap.Size
    )

    $bitmap.Save(
        $env:PICKLE_SCREENSHOT_OUTPUT,
        [System.Drawing.Imaging.ImageFormat]::Png
    )
}
finally {
    if ($null -ne $graphics) {
        $graphics.Dispose()
    }

    if ($null -ne $bitmap) {
        $bitmap.Dispose()
    }
}
"""

        try:
            with tempfile.TemporaryDirectory(
                prefix="pickle-screenshot-"
            ) as temporary_dir:

                screenshot_path = (
                    Path(temporary_dir) / "screen.png"
                )

                environment = os.environ.copy()

                environment["PICKLE_SCREENSHOT_OUTPUT"] = str(
                    screenshot_path
                )

                creation_flags = getattr(
                    subprocess,
                    "CREATE_NO_WINDOW",
                    0
                )

                completed = subprocess.run(
                    [
                        powershell,
                        "-NoProfile",
                        "-NonInteractive",
                        "-Command",
                        script
                    ],
                    shell=False,
                    stdin=subprocess.DEVNULL,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.PIPE,
                    timeout=30,
                    env=environment,
                    creationflags=creation_flags
                )

                if completed.returncode != 0:
                    error_text = _decode_output(
                        completed.stderr[:MAX_OUTPUT_BYTES]
                    ).strip()

                    raise RemoteError(
                        501,
                        "unsupported",
                        "Windows 화면 캡처에 실패했습니다: {}".format(
                            error_text or "PowerShell 실행 실패"
                        )
                    )

                if not screenshot_path.is_file():
                    raise RemoteError(
                        501,
                        "unsupported",
                        "화면 캡처 이미지가 생성되지 않았습니다."
                    )

                image_data = screenshot_path.read_bytes()

                png_signature = b"\x89PNG\r\n\x1a\n"

                if (
                    len(image_data) < 24
                    or image_data[:8] != png_signature
                    or image_data[12:16] != b"IHDR"
                ):
                    raise RemoteError(
                        501,
                        "unsupported",
                        "생성된 이미지가 올바른 PNG 형식이 아닙니다."
                    )

                width, height = struct.unpack(
                    ">II",
                    image_data[16:24]
                )

                encoded = base64.b64encode(
                    image_data
                ).decode("ascii")

                return self._response(
                    format="png",
                    width=int(width),
                    height=int(height),
                    base64=encoded
                )

        except RemoteError:
            raise

        except subprocess.TimeoutExpired as exc:
            raise RemoteError(
                501,
                "unsupported",
                "Windows 화면 캡처 제한 시간을 초과했습니다."
            ) from exc

        except (
            OSError,
            ValueError,
            struct.error,
            subprocess.SubprocessError
        ) as exc:
            raise RemoteError(
                501,
                "unsupported",
                "화면 캡처를 실행할 수 없습니다: {}".format(exc)
            ) from exc

    def shell(
        self,
        command: str,
        timeout=None,
        cwd: str = None
    ) -> dict:
        """자유 실행 모드에서만 운영체제의 기본 셸 명령을 실행한다."""
        # 다른 매개변수 검증보다 먼저 안전 모드 여부를 검사한다.
        if not self._allow_shell:
            raise RemoteError(
                403,
                "shell_disabled",
                "자유 명령 실행이 비활성화되어 있습니다."
            )

        if (
            not isinstance(command, str)
            or not command.strip()
        ):
            raise RemoteError(
                400,
                "invalid_command",
                "command는 비어 있지 않은 문자열이어야 합니다."
            )

        if len(command) > MAX_COMMAND_LENGTH:
            raise RemoteError(
                400,
                "command_too_long",
                "명령은 최대 8000자까지 입력할 수 있습니다."
            )

        if "\x00" in command:
            raise RemoteError(
                400,
                "invalid_command",
                "명령에 NUL 문자를 사용할 수 없습니다."
            )

        execution_timeout = _bounded_int(
            timeout,
            DEFAULT_SHELL_TIMEOUT,
            MAX_SHELL_TIMEOUT,
            "timeout"
        )

        if cwd is None or cwd == "":
            try:
                home = Path.home()

                if home.is_dir():
                    working_directory = home.resolve()
                else:
                    working_directory = self._base_dir

            except (OSError, RuntimeError):
                working_directory = self._base_dir

        else:
            self._validate_path_string(cwd)

            try:
                working_directory = Path(cwd).expanduser()

                if not working_directory.is_absolute():
                    working_directory = (
                        self._base_dir / working_directory
                    )

                working_directory = Path(
                    os.path.realpath(
                        str(working_directory)
                    )
                )

            except (OSError, RuntimeError, ValueError) as exc:
                return self._response(
                    command=command,
                    cwd=cwd,
                    returncode=-1,
                    stdout="",
                    stderr=str(exc),
                    durationMs=0,
                    timedOut=False
                )

        # Windows에서는 cmd.exe, POSIX에서는 /bin/sh가 사용된다.
        # allow_shell=True인 경우에만 이 지점에 도달한다.
        result = self._execute_process(
            command,
            execution_timeout,
            working_directory,
            use_shell=True
        )

        return self._response(
            command=command,
            cwd=str(working_directory),
            **result
        )

    # ========================================================
    # 부재중 방범 감시(CCTV) 이벤트 저장
    # ========================================================

    def cctv_event(
        self,
        timestamp=None,
        score=None,
        note=None,
        image_base64=None,
        test=False
    ) -> dict:
        """CCTV 움직임 이벤트의 JPEG과 로그를 저장한다.

        저장 위치:
            {base_dir}/cctv/YYYY-MM-DD/HHMMSS_mmm.jpg
            {base_dir}/cctv/YYYY-MM-DD/events.jsonl

        Base64 원문은 events.jsonl에 남기지 않고
        이미지 상대 경로와 메타데이터만 기록한다.
        """

        import base64 as base64_module
        import binascii
        import json as json_module
        import math
        import os as os_module
        import tempfile as tempfile_module

        # ----------------------------------------------------
        # 촬영 시각
        # ----------------------------------------------------

        captured_at = None

        if isinstance(timestamp, bool):
            raise RemoteError(
                400,
                "invalid_timestamp",
                "timestamp 값이 올바르지 않습니다."
            )

        if isinstance(timestamp, (int, float)):
            epoch = float(timestamp)

            if not math.isfinite(epoch) or epoch <= 0:
                raise RemoteError(
                    400,
                    "invalid_timestamp",
                    "timestamp 값이 올바르지 않습니다."
                )

            # 밀리초 단위로 전달되면 초 단위로 변환한다.
            if epoch > 100000000000:
                epoch /= 1000.0

            try:
                captured_at = datetime.fromtimestamp(
                    epoch,
                    KST
                )
            except (OSError, OverflowError, ValueError):
                raise RemoteError(
                    400,
                    "invalid_timestamp",
                    "timestamp 값을 해석할 수 없습니다."
                )

        elif isinstance(timestamp, str) and timestamp.strip():
            text = timestamp.strip()

            if text.endswith("Z"):
                text = text[:-1] + "+00:00"

            try:
                captured_at = datetime.fromisoformat(
                    text
                ).astimezone(KST)
            except ValueError:
                raise RemoteError(
                    400,
                    "invalid_timestamp",
                    "timestamp 값을 해석할 수 없습니다."
                )

        if captured_at is None:
            captured_at = datetime.now(KST)

        # ----------------------------------------------------
        # 감지 강도
        # ----------------------------------------------------

        if isinstance(score, bool):
            raise RemoteError(
                400,
                "invalid_score",
                "score 값은 0~1 사이 숫자여야 합니다."
            )

        try:
            score_value = float(score)
        except (TypeError, ValueError):
            raise RemoteError(
                400,
                "invalid_score",
                "score 값은 0~1 사이 숫자여야 합니다."
            )

        if (
            not math.isfinite(score_value)
            or score_value < 0
            or score_value > 1
        ):
            raise RemoteError(
                400,
                "invalid_score",
                "score 값은 0~1 사이 숫자여야 합니다."
            )

        # ----------------------------------------------------
        # 메모
        # ----------------------------------------------------

        if note is None:
            note_text = ""
        elif isinstance(note, str):
            note_text = note.strip()[:500]
        else:
            raise RemoteError(
                400,
                "invalid_note",
                "note 값은 문자열이어야 합니다."
            )

        # ----------------------------------------------------
        # 이미지
        # ----------------------------------------------------

        if (
            not isinstance(image_base64, str)
            or not image_base64.strip()
        ):
            raise RemoteError(
                400,
                "image_required",
                "imageBase64 값이 필요합니다."
            )

        encoded = image_base64.strip()

        if encoded.startswith("data:"):
            encoded = encoded.split(",", 1)[-1]

        try:
            image_bytes = base64_module.b64decode(
                encoded,
                validate=True
            )
        except (binascii.Error, ValueError):
            raise RemoteError(
                400,
                "invalid_image",
                "imageBase64 값을 디코딩할 수 없습니다."
            )

        if not image_bytes:
            raise RemoteError(
                400,
                "invalid_image",
                "이미지 데이터가 비어 있습니다."
            )

        if len(image_bytes) > 2 * 1024 * 1024:
            raise RemoteError(
                413,
                "image_too_large",
                "이미지는 2MB 이하여야 합니다."
            )

        if not (
            len(image_bytes) >= 4
            and image_bytes[0:2] == b"\xff\xd8"
        ):
            raise RemoteError(
                400,
                "invalid_image",
                "유효한 JPEG 이미지가 아닙니다."
            )

        # ----------------------------------------------------
        # 저장 경로
        # ----------------------------------------------------

        date_text = captured_at.strftime("%Y-%m-%d")

        date_dir = self._base_dir / "cctv" / date_text

        try:
            date_dir.mkdir(
                parents=True,
                exist_ok=True
            )
        except OSError as exc:
            raise RemoteError(
                500,
                "cctv_storage_failed",
                "CCTV 저장 폴더를 만들 수 없습니다: {}".format(
                    exc
                )
            )

        stem = captured_at.strftime("%H%M%S") + "_" + (
            "{:03d}".format(
                captured_at.microsecond // 1000
            )
        )

        events_file = date_dir / "events.jsonl"

        with self._write_lock:

            # ------------------------------------------------
            # 파일명 충돌 방지
            # ------------------------------------------------

            file_name = "{}.jpg".format(stem)
            suffix = 1

            while (date_dir / file_name).exists():
                file_name = "{}_{}.jpg".format(
                    stem,
                    suffix
                )
                suffix += 1

            image_path = date_dir / file_name

            # ------------------------------------------------
            # JPEG 원자적 저장
            # ------------------------------------------------

            image_temp = None

            try:
                with tempfile_module.NamedTemporaryFile(
                    mode="wb",
                    prefix=".cctv-image-",
                    suffix=".tmp",
                    dir=str(date_dir),
                    delete=False
                ) as output:
                    image_temp = output.name
                    output.write(image_bytes)
                    output.flush()
                    os_module.fsync(output.fileno())

                os_module.replace(
                    image_temp,
                    image_path
                )
                image_temp = None

            except OSError as exc:
                raise RemoteError(
                    500,
                    "cctv_storage_failed",
                    "CCTV 이미지를 저장할 수 없습니다: {}".format(
                        exc
                    )
                )

            finally:
                if image_temp is not None:
                    try:
                        os_module.unlink(image_temp)
                    except OSError:
                        pass

            # ------------------------------------------------
            # events.jsonl 추가
            # ------------------------------------------------

            relative_image = image_path.relative_to(
                self._base_dir
            ).as_posix()

            event = {
                "timestamp": captured_at.isoformat(
                    timespec="milliseconds"
                ),
                "capturedAt": captured_at.isoformat(
                    timespec="milliseconds"
                ),
                "score": score_value,
                "note": note_text,
                "image": relative_image,
                "bytes": len(image_bytes),
                "receivedAt": datetime.now(KST).isoformat(
                    timespec="milliseconds"
                )
            }

            event_line = (
                json_module.dumps(
                    event,
                    ensure_ascii=False,
                    allow_nan=False,
                    separators=(",", ":")
                )
                + "\n"
            ).encode("utf-8")

            events_temp = None

            try:
                with tempfile_module.NamedTemporaryFile(
                    mode="wb",
                    prefix=".cctv-events-",
                    suffix=".tmp",
                    dir=str(date_dir),
                    delete=False
                ) as output:
                    events_temp = output.name

                    if events_file.exists():
                        with events_file.open("rb") as source:
                            shutil.copyfileobj(
                                source,
                                output
                            )

                    output.write(event_line)
                    output.flush()
                    os_module.fsync(output.fileno())

                os_module.replace(
                    events_temp,
                    events_file
                )
                events_temp = None

            except OSError as exc:
                raise RemoteError(
                    500,
                    "cctv_storage_failed",
                    "CCTV 로그를 저장할 수 없습니다: {}".format(
                        exc
                    )
                )

            finally:
                if events_temp is not None:
                    try:
                        os_module.unlink(events_temp)
                    except OSError:
                        pass

        # JPEG 및 events.jsonl 저장이 모두 성공한 경우에만
        # 별도의 데몬 스레드에서 푸시 알림을 발송한다.
        notify_result = self._cctv_notifier.enqueue(
            captured_at=captured_at,
            note=event.get("note"),
            relative_image=relative_image,
            test=(test is True),
            image_path=image_path
        )

        return self._response(
            event=event,
            saved=relative_image,
            bytes=len(image_bytes),
            eventsFile=events_file.relative_to(
                self._base_dir
            ).as_posix(),
            notify=notify_result
        )
