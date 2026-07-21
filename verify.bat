@echo off
setlocal
set CPLEX_HOME=D:\Application_install\Cplex
if defined CPLEX_STUDIO_DIR set CPLEX_HOME=%CPLEX_STUDIO_DIR%
set PATH=%CPLEX_HOME%\cplex\bin\x64_win64;%PATH%
java -cp "target\classes;%CPLEX_HOME%\cplex\lib\cplex.jar" pdp.Verify %*
