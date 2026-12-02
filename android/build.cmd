@echo off
rem StudyFlow 一条命令构建（Windows）：编译 Debug APK
cd /d %~dp0
if not exist "%JAVA_HOME%\bin\java.exe" if exist "C:\Program Files\Android\openjdk\jdk-21.0.8\bin\java.exe" set "JAVA_HOME=C:\Program Files\Android\openjdk\jdk-21.0.8"
if not defined GRADLE_USER_HOME set "GRADLE_USER_HOME=C:\Android\.gradle"
if not defined ANDROID_HOME if exist "C:\Android\sdk\platforms\android-35" set "ANDROID_HOME=C:\Android\sdk"
call gradlew.bat assembleDebug
if errorlevel 1 (
  echo [FAIL] 构建失败
  exit /b 1
)
echo [OK] 产物: C:\Android\build\studyflow\app\outputs\apk\debug\app-debug.apk
