#!/usr/bin/env bash
set -e
export JAVA_HOME="C:/Program Files/Java/jdk-25.0.5.0.2"
# 让 Spring Boot 从 .env 读取数据源配置（不把口令写进代码或仓库）
if [ -f .env ]; then set -a; . ./.env; set +a; fi
MVN="C:/Program Files/Java/apache-maven-3.9.16/bin/mvn.cmd"
"$MVN" "$@"
