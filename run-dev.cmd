@echo off
chcp 65001 >nul
setlocal
set "JAVA_HOME=C:\dev\jdk-17"
set "PATH=%JAVA_HOME%\bin;%PATH%"
cd /d "%~dp0"

echo ========================================
echo  AIoT 控制平台 1.0.0
echo  JDK : %JAVA_HOME%
echo  地址: http://localhost:8080/login.html
echo ========================================
echo.

if not exist "target\aiot-platform-1.0.0.jar" (
    echo 还没打包，先执行 mvn package 一次...
    call mvn -s settings.xml -B -DskipTests package || goto :fail
)

java -jar target\aiot-platform-1.0.0.jar
goto :eof

:fail
echo 构建失败，看上面的报错。
pause
