@echo off
setlocal
title Frostline watch installer
cd /d "%~dp0"
echo.
echo   Frostline watch installer
echo.
if not exist "Frostline-Watch.apk" goto noapk
if exist "platform-tools\adb.exe" goto have
echo   Getting Google's watch tools, one time only...
powershell -NoProfile -Command "Invoke-WebRequest https://dl.google.com/android/repository/platform-tools-latest-windows.zip -OutFile pt.zip; Expand-Archive pt.zip -DestinationPath . -Force; Remove-Item pt.zip"
if not exist "platform-tools\adb.exe" goto notools
:have
set "ADB=platform-tools\adb.exe"

:start
set "PAIR="
set "CODE="
set "CONN="
echo.
echo   -------------------------------------------------------------
echo   STEP 1  On the watch: Settings, Developer options, Wireless debugging
echo           Tap "Pair new device" and LEAVE THAT SCREEN OPEN.
echo           Keep tapping the watch so it doesn't go to sleep.
echo.
echo   (Already paired this watch with this PC? Just press Enter.)
echo.
set /p "PAIR=  Address on the PAIRING screen, like 192.168.1.23:41235 : "
if not defined PAIR goto connect
set "PAIR=%PAIR: =%"
set "GOOD="
for /f "tokens=1-6 delims=.:" %%a in ("%PAIR%") do if not "%%e"=="" if "%%f"=="" set "GOOD=1"
if not defined GOOD goto badaddr
set /p "CODE=  6-digit code on the same screen : "
if not defined CODE goto start
set "CODE=%CODE: =%"

echo.
echo   Restarting the connection helper...
"%ADB%" kill-server >nul 2>nul
taskkill /f /im adb.exe >nul 2>nul
"%ADB%" start-server >nul 2>nul
echo   Pairing...
"%ADB%" pair %PAIR% %CODE%
if not errorlevel 1 goto connect
echo.
echo   Trying once more...
"%ADB%" kill-server >nul 2>nul
"%ADB%" start-server >nul 2>nul
"%ADB%" pair %PAIR% %CODE%
if not errorlevel 1 goto connect
echo.
echo   Couldn't pair. Almost always it is one of these:
echo     1. The pairing screen closed. Open "Pair new device" again: the number
echo        AND the code are new every time.
echo     2. The number came from the main Wireless debugging screen. Use the one
echo        on the pairing screen, next to the 6-digit code.
echo     3. The watch and this PC are on different Wi-Fi, or a VPN is on.
echo        Guest Wi-Fi often blocks this. A phone hotspot for both works.
echo     4. Still stuck: turn Wireless debugging off and on, or restart the watch.
goto start

:badaddr
echo.
echo   That doesn't look right. Type it with the dots and the colon,
echo   like 192.168.1.23:41235
goto start

:connect
echo.
echo   -------------------------------------------------------------
echo   STEP 2  Go BACK one screen on the watch, to Wireless debugging.
echo           It shows a DIFFERENT number after the colon.
echo.
set "CONN="
set /p "CONN=  Address on the MAIN screen : "
if not defined CONN goto connect
set "CONN=%CONN: =%"
if "%CONN%"=="%PAIR%" goto samenumber
set "GOOD="
for /f "tokens=1-6 delims=.:" %%a in ("%CONN%") do if not "%%e"=="" if "%%f"=="" set "GOOD=1"
if not defined GOOD goto badmain
"%ADB%" connect %CONN%
"%ADB%" -s %CONN% shell true >nul 2>nul
if not errorlevel 1 goto install
echo.
echo   Couldn't connect. Check the number: it changes when Wireless debugging
echo   turns off, so read it from the watch again.
set "AGAIN="
set /p "AGAIN=  Press Enter to try again, or type p to pair again : "
if /i "%AGAIN%"=="p" goto start
goto connect

:badmain
echo.
echo   That needs the dots and the number after the colon too,
echo   like 192.168.1.23:37099
goto connect

:samenumber
echo.
echo   That's the pairing number again. Go back one screen on the watch first:
echo   the main Wireless debugging screen shows a different one.
goto connect

:install
echo.
echo   Installing Frostline. This can take a minute or two, keep the watch awake...
"%ADB%" -s %CONN% install -r Frostline-Watch.apk
if errorlevel 1 goto failed
echo.
echo   Frostline is installed on this watch.
rem Lets Frostline install its own updates from the phone app, so this PC is not needed again.
"%ADB%" -s %CONN% shell appops set com.frostline.radio REQUEST_INSTALL_PACKAGES allow
"%ADB%" -s %CONN% shell am start -n com.frostline.radio/.MainActivity >nul 2>nul
goto more

:failed
echo.
echo   The install didn't finish. If it says INCOMPATIBLE or SIGNATURES, remove the
echo   old Frostline or Blue Radio from the watch and run this again.
echo   Otherwise send a photo of this window.

:more
"%ADB%" disconnect %CONN% >nul 2>nul
echo.
set "MORE="
set /p "MORE=  Do another watch? (y/n) : "
if /i "%MORE%"=="y" goto start
"%ADB%" kill-server >nul 2>nul
echo.
echo   All done. Turn Wireless debugging off on the watch to save battery.
pause
exit /b 0

:noapk
echo   Frostline-Watch.apk isn't in this folder. Put it next to this file and try again.
pause
exit /b 1

:notools
echo   Couldn't download the watch tools. Check the internet and try again.
pause
exit /b 1
