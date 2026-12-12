#!/bin/zsh
# Applink Android: testes unitários + AAB callsTest 1.0.14-calls3 (20) assinado. Sem upload.
set -e
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ANDROID_HOME="$HOME/Library/Android/sdk"
cd /Volumes/External/m9build/applink-android
echo "HEAD $(/usr/bin/git rev-parse --short HEAD)"
./gradlew --no-daemon :talk:testDebugUnitTest :app:testM9boxDebugUnitTest
./gradlew --no-daemon :app:bundleM9boxCallsTest
OUT=/Users/emiliofonseca/m9-talk/build-out/applink-android
mkdir -p $OUT
AAB=$OUT/m9box-1.0.14-calls3-build20.aab
rm -f $AAB
cp app/build/outputs/bundle/m9boxCallsTest/app-m9box-callsTest.aab $AAB
M=$(ls app/build/outputs/mapping/m9boxCallsTest/mapping.txt 2>/dev/null || true)
[[ -n "$M" ]] && gzip -c "$M" > $OUT/m9box-1.0.14-calls3-build20-mapping.txt.gz
M9_KS_PASS=$(security find-generic-password -s m9box-upload-keystore -a upload -w) \
  jarsigner -storepass:env M9_KS_PASS -sigalg SHA256withRSA -digestalg SHA-256 \
  -keystore /Volumes/External/Repos/Meile/Box/signing/m9box-upload.jks $AAB upload >/dev/null
jarsigner -verify $AAB | tail -1
java -jar /Users/emiliofonseca/m9-talk/tools/bundletool.jar dump manifest --bundle=$AAB | grep -oE 'versionCode="[0-9]+"|versionName="[^"]+"|FOREGROUND_SERVICE_[A-Z]+|USE_FULL_SCREEN_INTENT|foregroundServiceType="[^"]+"' | sort -u
java -jar /Users/emiliofonseca/m9-talk/tools/bundletool.jar dump resources --bundle=$AAB --resource=bool/talk_native_calls_enabled --values 2>/dev/null | grep -iE 'talk_native_calls_enabled|true|false' | head -5
ls -la $OUT
echo "AAB OK"
