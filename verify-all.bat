@echo off
echo ============================================
echo PDPTW batch verification
echo ============================================

echo.
echo --- PDPTW_instances\RC\AA30_12.ll ---
call verify.bat PDPTW_instances\RC\AA30_12.ll

echo.
echo --- PDPTW_instances\RC\t_AA40_14.ll ---
call verify.bat PDPTW_instances\RC\t_AA40_14.ll

echo.
echo --- PDPTW_instances\RC\probe18.ll ---
call verify.bat PDPTW_instances\RC\probe18.ll

echo.
echo --- PDPTW_instances\LL\lc101.txt ---
call verify.bat PDPTW_instances\LL\lc101.txt

echo.
echo ============================================
echo Batch verification complete.
echo ============================================
