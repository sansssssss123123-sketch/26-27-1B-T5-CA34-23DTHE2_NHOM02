#!/usr/bin/env bash
# Biên dịch mã nguồn và chạy kiểm thử. Yêu cầu JDK 17 trở lên.
set -e
cd "$(dirname "$0")"
rm -rf out && mkdir -p out
javac -encoding UTF-8 -d out $(find src/main/java -name '*.java')
javac -encoding UTF-8 -d out -cp out $(find src/test/java -name '*.java')
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Djava.awt.headless=true -cp out rda.TestAll
