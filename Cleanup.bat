@echo off
rem Mio Terminal: deletes the build output and the project's caches, so only the source is left.
rem Everything it deletes is created again by the next build.
rem
rem   Cleanup.bat            build output and caches
rem   Cleanup.bat /all       also the adb that scripts\fetch-bundled-adb.ps1 downloaded
rem   Cleanup.bat /nopause   do not wait for a key at the end
rem
rem Not touched: the source, local.properties, and Gradle's download cache in %GRADLE_USER_HOME%
rem (or %USERPROFILE%\.gradle), which other projects share.

setlocal EnableExtensions EnableDelayedExpansion

rem Opened from Explorer (double-click): wait at the end so the window does not just vanish.
set "launch=%cmdcmdline%"
set "waitAtEnd="
if /i not "!launch:%~nx0=!"=="!launch!" set "waitAtEnd=1"

set "removeAdb="
for %%A in (%*) do (
    if /i "%%~A"=="/all" set "removeAdb=1"
    if /i "%%~A"=="/nopause" set "waitAtEnd="
)

set "failed="
set "exitCode=0"
cd /d "%~dp0"
if not exist "settings.gradle.kts" (
    echo Cleanup.bat must stay in the Mio Terminal project folder; nothing was deleted.
    set "exitCode=1"
    goto :done
)

echo Cleaning %CD%
for %%D in (".gradle" ".kotlin" "build" "captures" "app\build" "app\.cxx" "app\captures") do call :removeDir "%%~D"

if defined removeAdb (
    call :removeDir "app\src\main\jniLibs"
    call :removeDir "app\src\main\assets\licenses\adb"
    call :removeFile "app\src\main\assets\bundled-adb.json"
    rem Only goes when empty.
    rd "app\src\main\assets\licenses" 2>nul
)

echo.
if defined failed (
    echo Some files could not be deleted. If Gradle or Android Studio is running, stop it
    echo ^(gradlew --stop^) and run Cleanup.bat again.
    set "exitCode=1"
) else (
    echo Done.
)

:done
if defined waitAtEnd pause
endlocal & exit /b %exitCode%

rem ---------------------------------------------------------------------------------------------
rem :removeDir FOLDER - deletes a folder and everything in it, if it exists.
:removeDir
if not exist "%~1\" exit /b 0
rd /s /q "%~1" 2>nul
if exist "%~1\" (
    echo   could not delete %~1
    set "failed=1"
) else (
    echo   deleted %~1
)
exit /b 0

rem :removeFile FILE - deletes one file, if it exists.
:removeFile
if not exist "%~1" exit /b 0
del /f /q "%~1" 2>nul
if exist "%~1" (
    echo   could not delete %~1
    set "failed=1"
) else (
    echo   deleted %~1
)
exit /b 0
