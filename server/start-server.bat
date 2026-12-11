@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

title Pickle Home Server

echo.
echo ================================================================
echo                     피클 관제탑 홈서버
echo                     PICKLE HOME SERVER
echo ================================================================
echo.
echo [1/3] Python 설치 상태를 확인합니다.
echo.

where python >nul 2>&1
if errorlevel 1 goto check_py

python -c "import sys; sys.exit(0 if sys.version_info >= (3, 8) else 1)" >nul 2>&1
if errorlevel 1 goto check_py

goto run_python

:check_py

where py >nul 2>&1
if errorlevel 1 goto python_missing

py -3 -c "import sys; sys.exit(0 if sys.version_info >= (3, 8) else 1)" >nul 2>&1
if errorlevel 1 goto python_missing

goto run_py

:run_python

echo [2/3] Python 실행 환경 확인 완료
python --version
echo.
echo [3/3] 피클 관제탑 홈서버를 시작합니다.
echo.

python -u "%~dp0server.py"

set "SERVER_EXIT_CODE=%ERRORLEVEL%"
goto server_finished

:run_py

echo [2/3] Python Launcher 실행 환경 확인 완료
py -3 --version
echo.
echo [3/3] 피클 관제탑 홈서버를 시작합니다.
echo.

py -3 -u "%~dp0server.py"

set "SERVER_EXIT_CODE=%ERRORLEVEL%"
goto server_finished

:python_missing

echo.
echo [오류] Python 3.8 이상의 실행 환경을 찾을 수 없습니다.
echo.
echo 아래 공식 홈페이지에서 Python을 설치해 주세요.
echo https://www.python.org/downloads/windows/
echo.
echo 설치할 때 Add Python to PATH 항목을 반드시 체크하세요.
echo 설치가 완료되면 이 배치 파일을 다시 실행하세요.
echo.

pause
endlocal
exit /b 1

:server_finished

if "%SERVER_EXIT_CODE%"=="0" goto normal_exit

echo.
echo ================================================================
echo [오류] 서버가 비정상적으로 종료되었습니다.
echo 종료 코드: %SERVER_EXIT_CODE%
echo ================================================================
echo.
echo 위에 출력된 오류 메시지를 확인하세요.
echo 다른 프로그램이 8787 포트를 사용하고 있는지도 확인하세요.
echo.

pause
endlocal & exit /b %SERVER_EXIT_CODE%

:normal_exit

echo.
echo 피클 관제탑 홈서버가 종료되었습니다.

endlocal
exit /b 0