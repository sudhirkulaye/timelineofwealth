@echo off
title EOD fixes 20261209 - apply to the database
cd /d "%~dp0"
echo This replaces all 16 stored procedures in the timelineofwealth database
echo (login from JupyterProjects\DataBaseAccess\db_config.ini) with the 20261209 versions.
echo Do not run it while an EOD is running.
echo.
set /p ok=Apply now? [y/N]
if /i not "%ok%"=="y" goto end

python apply_sql.py 01_all_procedures.sql
if errorlevel 1 (
    echo.
    echo *** PATCH FAILED - see the message above. ***
    goto end
)
echo.
echo Checking the database against the procedure files ...
python ..\..\procedures\check_procs_in_sync.py
if errorlevel 1 (
    echo.
    echo *** Procedures do not match the files - see above. ***
    goto end
)
echo.
echo Patch applied. Next: copy the new site jar and restart the site (see README.md), then run EOD as usual.

:end
echo.
pause
