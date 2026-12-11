@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

title Pickle Home Server - Cloudflare Tunnel

echo.
echo ================================================================
echo                   피클 관제탑 외부 연결
echo                     CLOUDFLARE TUNNEL
echo ================================================================
echo.
echo 주의: start-server.bat이 먼저 실행되어 있어야 합니다.
echo.
echo 로컬 서버 주소:
echo http://localhost:8787
echo.
echo 로컬 서버 상태 확인 주소:
echo http://localhost:8787/health
echo.

echo [1/2] cloudflared 설치 상태를 확인합니다.
echo.

where cloudflared >nul 2>&1

if errorlevel 1 goto cloudflared_missing

echo cloudflared 실행 환경 확인 완료
echo.

cloudflared --version

echo.
echo [2/2] Cloudflare Tunnel을 시작합니다.
echo.
echo ================================================================
echo 실행 후 trycloudflare.com으로 끝나는 HTTPS 주소를 확인하세요.
echo 해당 주소를 휴대폰이나 관제탑 앱에서 사용할 수 있습니다.
echo.
echo 터널을 유지하려면 이 창을 닫지 마세요.
echo 종료하려면 Ctrl+C를 누르세요.
echo ================================================================
echo.

cloudflared tunnel --url http://localhost:8787

set "TUNNEL_EXIT_CODE=%ERRORLEVEL%"

if "%TUNNEL_EXIT_CODE%"=="0" goto normal_exit

echo.
echo ================================================================
echo [오류] Cloudflare Tunnel이 비정상적으로 종료되었습니다.
echo 종료 코드: %TUNNEL_EXIT_CODE%
echo ================================================================
echo.
echo 인터넷 연결과 홈서버 실행 상태를 확인하세요.
echo.

pause
endlocal & exit /b %TUNNEL_EXIT_CODE%

:cloudflared_missing

echo.
echo [오류] cloudflared가 설치되어 있지 않습니다.
echo.
echo Windows PowerShell 또는 명령 프롬프트를 열고
echo 다음 명령어를 실행하세요.
echo.
echo winget install --id Cloudflare.cloudflared
echo.
echo 설치 완료 후 새 명령 프롬프트에서 다음 명령어로 확인하세요.
echo.
echo cloudflared --version
echo.
echo 설치가 완료되면 이 배치 파일을 다시 실행하세요.
echo.

pause
endlocal
exit /b 1

:normal_exit

echo.
echo Cloudflare Tunnel이 종료되었습니다.
echo 홈서버 자체는 계속 실행될 수 있습니다.

endlocal
exit /b 0