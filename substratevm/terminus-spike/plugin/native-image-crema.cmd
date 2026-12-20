@echo off
rem Runs native-image-crema (a Python 3 script) on Windows. See README.md.
setlocal
set "PY=python"
where py >nul 2>nul && set "PY=py -3"
%PY% "%~dp0native-image-crema" %*
exit /b %ERRORLEVEL%
