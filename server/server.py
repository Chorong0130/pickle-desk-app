import json
import os
import sys
import secrets
import hmac
import threading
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


BASE_DIR = Path(__file__).resolve().parent

DATA_DIR = BASE_DIR / "data"
STATUS_FILE = DATA_DIR / "status.json"
CONFIG_FILE = BASE_DIR / "config.json"
ENV_FILE = BASE_DIR / ".env"

HOST = "0.0.0.0"
DEFAULT_PORT = 8787

MAX_BODY_SIZE = 1024 * 1024
REQUEST_TIMEOUT = 15

KST = timezone(timedelta(hours=9))

FILE_LOCK = threading.Lock()
LOG_LOCK = threading.Lock()

API_TOKEN = ""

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

ALL_PATHS = {
    "/status.json",
    "/api/status",
    "/api/checklist",
    "/health",
} | REMOTE_GET_PATHS | REMOTE_POST_PATHS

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


def initialize_status_file():
    """데이터 디렉터리와 초기 상태 파일을 준비한다."""

    with FILE_LOCK:
        DATA_DIR.mkdir(
            parents=True,
            exist_ok=True
        )

        if not STATUS_FILE.exists():
            data = create_default_status()

            atomic_write_json(
                STATUS_FILE,
                data
            )

            return True

        # 기존 파일이 정상적인 JSON인지 시작 시 확인한다.
        load_json_file(STATUS_FILE)

        return False


def read_status():
    """파일 잠금을 획득한 후 현재 상태를 읽는다."""

    with FILE_LOCK:
        return load_json_file(STATUS_FILE)


def replace_status(data):
    """전체 관제탑 데이터를 교체하고 갱신된 상태를 반환한다."""

    with FILE_LOCK:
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
            if self.request_path() not in ALL_PATHS:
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

    def require_authentication(self):
        """쓰기 요청의 Authorization 헤더를 검증한다."""

        authorization_headers = self.headers.get_all(
            "Authorization",
            []
        )

        if len(authorization_headers) == 1:
            if verify_authorization(
                authorization_headers[0]
            ):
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
        """원격 브리지 요청을 인증·본문 검증 후 실행한다."""

        if not self.require_authentication():
            return

        if REMOTE_BRIDGE is None:
            self.send_api_error(
                501,
                "remote_api_missing"
            )

            return

        body = None

        if getattr(self, "command", "GET") == "POST":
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

        self.send_json(
            200,
            data
        )

    def dispatch_remote(self, path, query, body):
        """경로별로 원격 브리지 함수를 호출한다."""

        payload = body if isinstance(body, dict) else {}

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
                image_base64=payload.get("imageBase64")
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
            data = read_status()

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