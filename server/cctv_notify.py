"""
피클 관제탑(Pickle Desk) CCTV ntfy 푸시 발송 모듈.

Python 3.8 이상 및 표준 라이브러리만 사용한다.

설정 우선순위:
    환경변수 > config.json > 기본값

환경변수:
    PICKLE_CCTV_NTFY_TOPIC
    PICKLE_CCTV_NTFY_SERVER
    PICKLE_CCTV_NTFY_MIN_INTERVAL
    PICKLE_CCTV_NTFY_TOKEN

특징:
    - CCTV 이벤트 저장 완료 후 비동기 푸시 발송
    - 데몬 스레드를 이용한 HTTP 응답 지연 방지
    - monotonic clock 기반 최소 발송 간격 제한
    - 동시 요청에 대한 스레드 안전성 보장
    - RFC 2047 제목 인코딩
    - Bearer 토큰 인증 지원
    - 테스트 알림 지원
    - 네트워크 오류의 외부 전파 방지
    - 토픽 및 인증 토큰 로그 노출 방지
"""

import base64
import math
import os
import re
import threading
import time

from datetime import datetime, timedelta, timezone
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import (
    Request,
    HTTPRedirectHandler,
    build_opener
)


KST = timezone(timedelta(hours=9))

DEFAULT_NTFY_SERVER = "https://ntfy.sh"
DEFAULT_MIN_INTERVAL = 15.0
NTFY_TIMEOUT = 5.0
MAX_ATTACHMENT_BYTES = 1024 * 1024

NOTIFICATION_TITLE = "🚨 CCTV 움직임 감지"

TOPIC_PATTERN = re.compile(
    r"[-_A-Za-z0-9]{1,64}"
)


# ============================================================
# 설정 및 공통 함수
# ============================================================

def _log(message):
    """토픽 및 토큰을 포함하지 않는 stdout 로그를 출력한다."""
    try:
        print(
            "[CCTV-NOTIFY] {}".format(message),
            flush=True
        )
    except Exception:
        # pythonw 등 stdout을 사용할 수 없는 환경에서도
        # 알림 처리 및 CCTV 저장을 중단하지 않는다.
        pass


def _resolve_setting(
    config,
    config_key,
    env_key,
    default=None
):
    """환경변수 > 설정 파일 > 기본값 순서로 해석한다."""

    if env_key in os.environ:
        return os.environ[env_key]

    if config_key in config:
        return config[config_key]

    return default


def _normalize_text(value):
    """문자열 설정값의 앞뒤 공백을 제거한다."""

    if not isinstance(value, str):
        return ""

    return value.strip()


def _normalize_interval(value):
    """유효하지 않은 발송 간격은 기본값으로 대체한다."""

    if isinstance(value, bool):
        return DEFAULT_MIN_INTERVAL

    try:
        interval = float(value)

        if not math.isfinite(interval):
            return DEFAULT_MIN_INTERVAL

        if interval < 0:
            return DEFAULT_MIN_INTERVAL

        return interval

    except (TypeError, ValueError, OverflowError):
        return DEFAULT_MIN_INTERVAL


def _encode_title(title):
    """비ASCII HTTP 제목을 RFC 2047 Base64로 인코딩한다."""

    encoded = base64.b64encode(
        title.encode("utf-8")
    ).decode("ascii")

    return "=?UTF-8?B?{}?=".format(encoded)


def _format_capture_time(captured_at):
    """촬영 시각을 한국 표준시 문자열로 변환한다."""

    if not isinstance(captured_at, datetime):
        captured_at = datetime.now(KST)

    elif captured_at.tzinfo is None:
        captured_at = captured_at.replace(
            tzinfo=KST
        )

    else:
        captured_at = captured_at.astimezone(KST)

    return captured_at.strftime(
        "%Y-%m-%d %H:%M:%S"
    )


class _NoRedirectHandler(HTTPRedirectHandler):
    """다른 서버로 인증 정보가 전달되는 것을 방지한다."""

    def redirect_request(
        self,
        req,
        fp,
        code,
        msg,
        headers,
        newurl
    ):
        return None


# ============================================================
# CCTV 푸시 알림 관리자
# ============================================================

class CctvNotifier:
    """CCTV 이벤트의 ntfy 푸시 발송을 관리한다."""

    def __init__(self, config=None):

        if not isinstance(config, dict):
            config = {}

        self._topic = _normalize_text(
            _resolve_setting(
                config,
                "cctv_ntfy_topic",
                "PICKLE_CCTV_NTFY_TOPIC",
                ""
            )
        )

        self._server = _normalize_text(
            _resolve_setting(
                config,
                "cctv_ntfy_server",
                "PICKLE_CCTV_NTFY_SERVER",
                DEFAULT_NTFY_SERVER
            )
        ).rstrip("/")

        self._token = _normalize_text(
            _resolve_setting(
                config,
                "cctv_ntfy_token",
                "PICKLE_CCTV_NTFY_TOKEN",
                ""
            )
        )

        self._min_interval = _normalize_interval(
            _resolve_setting(
                config,
                "cctv_ntfy_min_interval",
                "PICKLE_CCTV_NTFY_MIN_INTERVAL",
                DEFAULT_MIN_INTERVAL
            )
        )

        # 유효하지 않은 토픽을 URL에 삽입하지 않는다.
        if self._topic and not TOPIC_PATTERN.fullmatch(
            self._topic
        ):
            self._topic = ""

            _log(
                "Invalid topic configuration. "
                "Notifications disabled."
            )

        # 파일 쓰기 잠금과 별도로 푸시 발송 간격을 보호한다.
        self._lock = threading.Lock()

        # 첫 번째 이벤트는 즉시 발송할 수 있도록 초기화한다.
        self._last_queued_at = None

        if self._topic:
            _log(
                "Notifications enabled. "
                "Minimum interval: {} seconds.".format(
                    self._min_interval
                )
            )
        else:
            _log(
                "Notifications disabled: no topic."
            )

    # --------------------------------------------------------
    # 비동기 푸시 예약
    # --------------------------------------------------------

    def enqueue(
        self,
        captured_at,
        note=None,
        relative_image=None,
        test=False,
        image_path=None
    ):
        """푸시 발송을 예약하고 네트워크 완료를 기다리지 않는다."""

        if not self._topic:
            return {
                "queued": False,
                "reason": "no_topic"
            }

        try:
            with self._lock:
                now = time.monotonic()

                if self._last_queued_at is not None:
                    elapsed = (
                        now - self._last_queued_at
                    )

                    if elapsed < self._min_interval:
                        return {
                            "queued": False,
                            "reason": "min_interval"
                        }

                title = NOTIFICATION_TITLE

                # JSON의 true만 테스트 플래그로 인정한다.
                if test is True:
                    title = "[테스트] " + title

                capture_time = _format_capture_time(captured_at)
                lines = [
                    "감지 시각: {}".format(capture_time)
                ]

                if isinstance(note, str) and note.strip():
                    lines.append(
                        "메모: {}".format(
                            note.strip()
                        )
                    )

                # 기존 relative_image 인자는 호환성을 위해 유지하되
                # 알림 본문에는 로컬 경로를 포함하지 않는다.
                message = "\n".join(lines)
                attachment_title = "{} · {}".format(
                    title, capture_time[-8:]
                )

                worker = threading.Thread(
                    target=self._publish,
                    args=(title, message, image_path, attachment_title),
                    name="cctv-ntfy-publisher",
                    daemon=True
                )

                worker.start()

                # 스레드 시작 성공 시에만 발송 시각을 갱신한다.
                self._last_queued_at = now

            return {
                "queued": True,
                "reason": None
            }

        except Exception as exc:
            # 예외 메시지에는 URL이나 토큰이 포함될 수 있으므로
            # 예외 클래스 이름만 기록한다.
            _log(
                "Queue failed ({})".format(
                    type(exc).__name__
                )
            )

            return {
                "queued": False,
                "reason": None
            }

    # --------------------------------------------------------
    # ntfy HTTP 발송
    # --------------------------------------------------------

    def _read_attachment(self, image_path):
        """절대경로의 1MB 이하 JPEG만 읽고 실패하면 None을 반환한다."""

        if image_path is None:
            return None

        try:
            path = os.fspath(image_path)

            if (
                not isinstance(path, str)
                or not os.path.isabs(path)
                or not path.lower().endswith(".jpg")
                or not os.path.isfile(path)
            ):
                return None

            with open(path, "rb") as source:
                image = source.read(MAX_ATTACHMENT_BYTES + 1)

            if (
                4 <= len(image) <= MAX_ATTACHMENT_BYTES
                and image.startswith(b"\xff\xd8")
                and image.endswith(b"\xff\xd9")
            ):
                return image

        except (OSError, ValueError, TypeError):
            # 로컬 파일 경로와 오류 원문은 로그에 노출하지 않는다.
            pass

        return None

    def _publish(self, title, message, image_path=None, attachment_title=None):
        """별도 데몬 스레드에서 JPEG 첨부 또는 텍스트 알림을 발송한다."""

        try:
            parsed = urlsplit(self._server)

            if (
                parsed.scheme not in ("http", "https")
                or not parsed.hostname
                or parsed.username is not None
                or parsed.password is not None
                or parsed.query
                or parsed.fragment
            ):
                raise ValueError(
                    "Invalid ntfy server configuration"
                )

            # Bearer 토큰은 평문 HTTP로 전송하지 않는다.
            if self._token and parsed.scheme != "https":
                raise ValueError(
                    "HTTPS required for Bearer authentication"
                )

            url = "{}/{}".format(
                self._server,
                self._topic
            )

            headers = {
                "Content-Type": (
                    "text/plain; charset=utf-8"
                ),
                "Title": _encode_title(title),
                "Tags": "rotating_light",
                "Priority": "high",
                "User-Agent": "PickleDesk-CCTV/1.0"
            }

            if self._token:
                headers["Authorization"] = (
                    "Bearer " + self._token
                )

            image = self._read_attachment(image_path)

            if image is not None:
                headers["Content-Type"] = "image/jpeg"
                headers["Filename"] = "snapshot.jpg"
                # 첨부 모드에서는 감지 시각을 제목에 포함한다.
                # Message 헤더는 사용하지 않고 본문은 JPEG만 전송한다.
                headers["Title"] = _encode_title(
                    attachment_title or "{} · {}".format(
                        title, _format_capture_time(None)[-8:]
                    )
                )
                data = image
                method = "PUT"

            else:
                data = message.encode("utf-8")
                method = "POST"

            request = Request(
                url=url,
                data=data,
                headers=headers,
                method=method
            )

            opener = build_opener(
                _NoRedirectHandler()
            )

            with opener.open(
                request,
                timeout=NTFY_TIMEOUT
            ) as response:
                status = response.getcode()

                if 200 <= status < 300:
                    _log(
                        "Notification sent. "
                        "HTTP {}".format(status)
                    )
                else:
                    _log(
                        "Notification rejected. "
                        "HTTP {}".format(status)
                    )

        except HTTPError as exc:
            # HTTPError 문자열에는 전체 요청 URL이 포함될 수 있다.
            _log(
                "Notification failed. "
                "HTTP {}".format(exc.code)
            )

            try:
                exc.close()
            except Exception:
                pass

        except Exception as exc:
            # 예외 원문, 요청 URL, 헤더, 토큰은 출력하지 않는다.
            _log(
                "Notification failed ({})".format(
                    type(exc).__name__
                )
            )
