@echo off
set "ADB=%LOCALAPPDATA%\Microsoft\WinGet\Packages\Google.PlatformTools_Microsoft.Winget.Source_8wekyb3d8bbwe\platform-tools\adb.exe"
"%ADB%" shell pm enable com.google.android.youtube
"%ADB%" shell pm enable com.google.android.googlequicksearchbox
"%ADB%" shell pm enable com.android.vending
"%ADB%" shell pm enable com.android.egg
"%ADB%" shell pm enable com.android.dreams.basic
"%ADB%" shell pm enable com.android.printspooler
"%ADB%" shell pm enable android.rockchip.update.service
"%ADB%" shell pm enable com.android.stk
pause
