@echo off
setlocal
set CPLEX_HOME=D:\Application_install\Cplex
if defined CPLEX_STUDIO_DIR set CPLEX_HOME=%CPLEX_STUDIO_DIR%
set CPLEX_JAR=%CPLEX_HOME%\cplex\lib\cplex.jar
set CPLEX_BIN=%CPLEX_HOME%\cplex\bin\x64_win64
set PATH=%CPLEX_BIN%;%PATH%

if not exist "%CPLEX_JAR%" (
    echo ERROR: cplex.jar not found at %CPLEX_JAR%
    echo Set CPLEX_STUDIO_DIR to your CPLEX install root.
    exit /b 1
)

if not exist target\classes mkdir target\classes
dir /s /b src\main\java\*.java > sources.txt
javac -encoding UTF-8 -cp "%CPLEX_JAR%" -d target\classes @sources.txt
set ERR=%ERRORLEVEL%
del sources.txt
if %ERR% neq 0 (
    echo Build FAILED.
    exit /b %ERR%
)
echo Build done.
