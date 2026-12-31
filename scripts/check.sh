#!/bin/sh
# 验证打包后的库和命令行分发目录。支持 --list、--core 和 --suite，末尾可追加字体路径。
set -eu
cd "$(dirname "$0")/.."
# JDK 17 及以上。与 Maven 使用同一 JAVA_HOME，避免 PATH 指向另一个运行时。
java_cmd=java
if [ -n "${JAVA_HOME:-}" ]; then java_cmd="$JAVA_HOME/bin/java"; fi
mvn -q -DskipTests package
exec "$java_cmd" -Djava.awt.headless=true -cp 'target/docplum-docx.jar:target/lib/*:target/test-classes' org.docplum.docx.cli.RenderChecks "$@"
