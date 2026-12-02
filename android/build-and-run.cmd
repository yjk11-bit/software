@echo off
rem StudyFlow 一条命令构建 + 装进模拟器并启动（需先启动 AVD，且 adb 在 PATH 中）
cd /d %~dp0
if not exist "%JAVA_HOME%\bin\java.exe" if exist "C:\Program Files\Android\openjdk\jdk-21.0.8\bin\java.exe" set "JAVA_HOME=C:\Program Files\Android\openjdk\jdk-21.0.8"
if not defined GRADLE_USER_HOME set "GRADLE_USER_HOME=C:\Android\.gradle"
if not defined ANDROID_HOME if exist "C:\Android\sdk\platforms\android-35" set "ANDROID_HOME=C:\Android\sdk"
if exist "C:\Android\sdk\platform-tools\adb.exe" set "PATH=C:\Android\sdk\platform-tools;%PATH%"
call gradlew.bat assembleDebug
if errorlevel 1 (
  echo [FAIL] 构建失败
  exit /b 1
)
adb install -r C:\Android\build\studyflow\app\outputs\apk\debug\app-debug.apk
if errorlevel 1 (
  echo [FAIL] 安装失败，请确认模拟器已启动（adb devices 应看到 emulator-5554）
  exit /b 1
)
adb shell am start -n cn.csu.studyflow/.MainActivity
echo [OK] StudyFlow 已在设备上启动
