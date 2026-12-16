#!/usr/bin/env bash
# Prints the latest stable version of each library the app uses, next to the version in use.
# Run on CI (the build-apk workflow does) or locally: bash scripts/check-updates.sh
G=https://dl.google.com/dl/android/maven2
M=https://repo1.maven.org/maven2
P=https://plugins.gradle.org/m2
latest() {
  curl -s --max-time 30 "$1/maven-metadata.xml" | grep -oE "<version>[^<]+</version>" | sed 's/<[^>]*>//g' \
    | grep -viE "alpha|beta|rc|dev|-M[0-9]|eap|snapshot|pre|globe" | sort -V | tail -1
}
check() { # repo group:artifact
  local path="${2%%:*}"; path="${path//.//}/${2##*:}"
  printf '%-70s latest %s\n' "$2" "$(latest "$1/$path")"
}
echo "== In use =="
grep -hoE '"[a-z0-9.\-]+:[a-z0-9.\-]+:[0-9][^"]*"|version "[^"]+"' build.gradle.kts app/build.gradle.kts
grep distributionUrl gradle/wrapper/gradle-wrapper.properties
echo "== Latest stable =="
check $G com.android.tools.build:gradle
check $M org.jetbrains.kotlin:kotlin-gradle-plugin
check $G androidx.core:core-ktx
check $G androidx.activity:activity-compose
check $G androidx.compose:compose-bom
check $G androidx.lifecycle:lifecycle-runtime-compose
check $G androidx.health.connect:connect-client
check $G com.google.android.gms:play-services-location
check $G com.google.android.gms:play-services-code-scanner
check $G com.google.android.gms:play-services-nearby
check $M org.jetbrains.kotlinx:kotlinx-coroutines-android
check $M org.maplibre.gl:android-sdk
check $M com.google.zxing:core
echo "Gradle: $(curl -s --max-time 30 https://services.gradle.org/versions/current | grep -oE '"version" *: *"[^"]+"')"
for a in actions/checkout actions/setup-java actions/upload-artifact gradle/actions; do
  echo "$a: $(curl -s --max-time 30 https://api.github.com/repos/$a/releases/latest | grep -oE '"tag_name": *"[^"]+"')"
done
