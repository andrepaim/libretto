#!/usr/bin/env bash
# Runs the importer on an Android runtime and compares its output, byte for byte, with the
# output of a desktop JVM (docs/formats.md section 1: the same bytes must give the same
# edition.json everywhere, because sentence numbers are what timings and labels refer to).
#
#   importer/scripts/android_compare.sh <android-sdk> [out-dir]
#
# Needs JAVA_HOME pointing at JDK 17, python3, and in the SDK: build-tools (d8), emulator,
# platform-tools and the system images android-29 and android-35 (google_apis, x86_64). out-dir
# defaults to data/android-compare/ (ignored by Git). LIBRETTO_DATA is the data folder (default
# data/ of this checkout; a worktree has none, so point it at the main checkout's). APIS="29 35"
# chooses the API levels, PORT_BASE=5670 the first emulator console port (one per level, two
# apart; the emulators are always addressed as -s emulator-<port>), ACCEL=off or auto the
# acceleration (off by default: this user cannot open /dev/kvm). The levels run side by side;
# without acceleration the whole comparison takes 25 to 60 minutes, depending on the host.
#
# What it does:
#  1. builds the importer jar, its test jar and their run-time jars (Gradle :importer:androidCompareJars)
#     and turns them into dex with d8 (importer.dex.jar: importer + Kotlin standard library, what
#     the app will ship; tests.dex.jar: tests, JUnit, and the test resources);
#  2. on the desktop JVM, runs the importer's command line (libretto.importer.MainKt, the entry
#     point ./gradlew :importer:run uses) on every input, and AndroidCompare's dumps of
#     testdata/n1-unicode.txt (every code point's class and form) and testdata/normalization.tsv;
#     then the whole JUnit suite (RealBooksTest over the staged texts only, never the rest of
#     data/) and a measurement of the largest text;
#  3. for each API level: creates the AVD Libretto_api<level> if it does not exist, boots it
#     headless on its own port, stops the framework once the runtime answers (see boot()), pushes
#     the dex and the inputs, runs the same commands with dalvikvm64, runs the JUnit suite there
#     (all but RealBooksTest), measures the largest text (default heap, the device's
#     dalvik.vm.heapgrowthlimit, and the smallest -Xmx that is enough), pulls the results and
#     shuts the emulator down (the AVDs stay);
#  4. compares every edition.json, the importer's printed summary, its stderr and exit status,
#     and the two dumps, and writes out-dir/summary.txt.
#
# Inputs (nothing else is read): the importer's fixtures (importer/src/test/resources/fixtures,
# source URL https://example.org/<name> as Fixtures.kt uses), the dumps of the shared vectors in
# testdata/, the seven tuning texts data/texts/{40745,36034,11,84,98,1342,1661}/source.txt and the
# 60 survey texts data/survey/2026-11-30/texts/*/source.txt, each with the source URL
# tools/libretto_tools/prepare.py gives the importer (source.json "url", else gutenberg:<id>).
#
# Found on 2026-12-01, importer 0.3.0, desktop OpenJDK 17.0.21, d8 from build-tools 35.0.0
# (--min-api 29), emulator 37.2.13 with -accel off, system images android-29 google_apis x86_64
# revision 13 (QSR1.211112.011, ART of com.android.runtime) and android-35 google_apis x86_64
# revision 9 (AE3A.240806.043, ART of com.android.art):
#  - on both levels all 71 imports give an edition.json, printed summary, stderr and exit status
#    byte-identical to the desktop's, and the dumps of every code point (136,784 lines) and of
#    testdata/normalization.tsv are identical too;
#  - the JUnit suite passes on both levels (133 tests: all but RealBooksTest) and on the desktop
#    (134 tests);
#  - the only difference was memory: before commit a7cb778 the command line ran out of memory on
#    Gutenberg 2760 (3.6 MB, 626,647 words, a 53 MB edition.json) on both levels with
#    dalvikvm64's default 256 MB heap, because EditionJson built the whole document in one
#    StringBuilder (a 203 MB allocation). Writing it in pieces fixed that without changing a
#    byte. Since then that text needs between 64 and 96 MB of heap on both levels (192 MB is
#    the API 35 image's dalvik.vm.heapgrowthlimit; the desktop JVM needs 128 to 192 MB) and,
#    without acceleration on a shared host, takes 26 to 67 s to import and 11 to 29 s to write
#    (desktop: 1 to 3 s and 0.2 to 0.5 s). A real phone should be several times faster than the
#    emulator. The last run, with the host less loaded, took 25 minutes.
set -euo pipefail

SDK=${1:?usage: android_compare.sh <android-sdk> [out-dir]}
REPO=$(cd "$(dirname "$0")/../.." && pwd)
OUT=${2:-$REPO/data/android-compare}
DATA=${LIBRETTO_DATA:-$REPO/data}
APIS=${APIS:-29 35}
PORT_BASE=${PORT_BASE:-5670}
ACCEL=${ACCEL:-off}
SURVEY=survey/2026-11-30
TEXTS="40745 36034 11 84 98 1342 1661"
: "${JAVA_HOME:?set JAVA_HOME to a JDK 17}"
JAVA=$JAVA_HOME/bin/java
ADB=$SDK/platform-tools/adb
D8=$(ls -d "$SDK"/build-tools/*/d8 | sort -V | tail -1)
DEV=/data/local/tmp/libretto
export ANDROID_SDK_ROOT=$SDK ANDROID_HOME=$SDK PATH=$JAVA_HOME/bin:$PATH  # d8 runs java from PATH

say() { echo "[$(date +%H:%M:%S)] $*"; }

# 1. Build and dex ---------------------------------------------------------------------------
say "building the importer"
(cd "$REPO" && ./gradlew -q --console=plain :importer:androidCompareJars)
JARS=$REPO/importer/build/android-compare/jars
IMPORTER_JAR=$(ls "$JARS"/importer-*.jar | grep -v -- -tests.jar)
TESTS_JAR=$(ls "$JARS"/importer-*-tests.jar)
STDLIB=$(ls "$JARS"/kotlin-stdlib-*.jar)
BUILD=$OUT/build
rm -rf "$BUILD" && mkdir -p "$BUILD/resources"
say "d8 ($D8)"
"$D8" --release --min-api 29 --output "$BUILD/importer.dex.jar" "$IMPORTER_JAR" "$STDLIB"
"$D8" --release --min-api 29 --classpath "$IMPORTER_JAR" --classpath "$STDLIB" --output "$BUILD/tests.dex.jar" \
    "$TESTS_JAR" "$JARS"/junit-*.jar "$JARS"/hamcrest-core-*.jar
(cd "$BUILD/resources" && unzip -q "$TESTS_JAR" 'fixtures/*' && "$JAVA_HOME/bin/jar" uf "$BUILD/tests.dex.jar" fixtures)
TEST_CLASSES=$(unzip -Z1 "$TESTS_JAR" | grep 'Test\.class$' | grep -v '\$' | sed 's/\.class$//; s#/#.#g' | sort | tr '\n' ' ')
# On Android, RealBooksTest (every text imported twice) would add hours without acceleration and
# checks nothing the byte comparison does not: it runs on the desktop, over the staged texts only.
DEVICE_TEST_CLASSES=$(echo "$TEST_CLASSES" | tr ' ' '\n' | grep -v RealBooksTest | tr '\n' ' ')

# The inputs, staged in a copy of the repository's layout: "<name> <path under repo/> <url>".
STAGE=$OUT/stage
rm -rf "$STAGE" && mkdir -p "$STAGE/repo/importer/src/main/kotlin/libretto/importer" "$STAGE/repo/testdata" \
    "$STAGE/repo/fixtures" "$STAGE/repo/data/texts" "$STAGE/repo/data/$SURVEY/texts"
cp "$REPO"/importer/src/main/kotlin/libretto/importer/*.kt "$STAGE/repo/importer/src/main/kotlin/libretto/importer/"
cp "$REPO"/testdata/n1-unicode.txt "$REPO"/testdata/normalization.tsv "$STAGE/repo/testdata/"
url_of() {  # the source URL prepare.run_importer passes: source.json "url", else gutenberg:<id>
    python3 -I -c 'import json,sys
try: u = json.load(open(sys.argv[1], encoding="utf-8")).get("url")
except FileNotFoundError: u = None
print(u or "gutenberg:" + sys.argv[2])' "$1" "$2"
}
INPUTS=$STAGE/inputs.txt
: > "$INPUTS"
for f in "$REPO"/importer/src/test/resources/fixtures/*.txt; do
    n=$(basename "$f")
    cp "$f" "$STAGE/repo/fixtures/$n"
    echo "fixture-${n%.txt} fixtures/$n https://example.org/$n" >> "$INPUTS"
done
for id in $TEXTS; do
    mkdir -p "$STAGE/repo/data/texts/$id"
    cp "$DATA/texts/$id/source.txt" "$STAGE/repo/data/texts/$id/"
    echo "text-$id data/texts/$id/source.txt $(url_of "$DATA/texts/$id/source.json" "$id")" >> "$INPUTS"
done
for d in "$DATA/$SURVEY"/texts/*/; do
    id=$(basename "$d")
    mkdir -p "$STAGE/repo/data/$SURVEY/texts/$id"
    cp "$d/source.txt" "$STAGE/repo/data/$SURVEY/texts/$id/"
    echo "survey-$id data/$SURVEY/texts/$id/source.txt $(url_of "$d/source.json" "$id")" >> "$INPUTS"
done
LARGEST=$(cd "$STAGE/repo" && ls -S data/texts/*/source.txt data/$SURVEY/texts/*/source.txt | head -1)
say "$(wc -l < "$INPUTS") inputs; largest $LARGEST"

# The commands, the same on both sides. $1: java or dalvikvm command, $2: class path separator
# root, run from the folder that holds repo/ and out/.
cat > "$STAGE/run.sh" <<'EOF'
# run.sh <vm> <importer class path> <test class path>: every input, then the two dumps.
VM=$1; CP=$2; TCP=$3
mkdir -p out
while read -r name path url; do
    $VM -cp "$CP" libretto.importer.MainKt "repo/$path" --source-url "$url" --out "out/$name.json" \
        > "out/$name.stdout" 2> "out/$name.stderr"
    echo $? > "out/$name.status"
done < inputs.txt
$VM -cp "$CP:$TCP" libretto.importer.AndroidCompare unicode out/unicode.txt > out/unicode.log 2>&1; echo $? >> out/unicode.log
$VM -cp "$CP:$TCP" libretto.importer.AndroidCompare norm repo/testdata/normalization.tsv out/norm.txt > out/norm.log 2>&1; echo $? >> out/norm.log
EOF
cat > "$STAGE/measure.sh" <<'EOF'
# measure.sh <vm> <class path> <largest text> [<heap growth limit>]: time and memory, for information.
VM=$1; CP=$2; BIG=$3; GROWTH=$4
echo "# default heap"
$VM -cp "$CP" libretto.importer.AndroidCompare measure "repo/$BIG" largest out/measure.json 3 2>&1; echo "exit $?"
if [ -n "$GROWTH" ]; then
    echo "# -Xmx$GROWTH (dalvik.vm.heapgrowthlimit: the heap of an app without largeHeap)"
    $VM -Xmx$GROWTH -cp "$CP" libretto.importer.AndroidCompare measure "repo/$BIG" largest out/measure.json 1 2>&1; echo "exit $?"
fi
echo "# the smallest heap that is enough"
for x in 32 48 64 96 128 192 256 384 512; do
    $VM -Xmx${x}m -cp "$CP" libretto.importer.AndroidCompare measure "repo/$BIG" largest out/measure.json 1 > out/x.txt 2>&1
    s=$?
    echo "-Xmx${x}m: exit $s $(grep -E '^run 1|OutOfMemoryError' out/x.txt | head -1 | cut -c1-160)"
    [ $s = 0 ] && break
done
rm -f out/x.txt out/measure.json
EOF

# 2. Desktop ---------------------------------------------------------------------------------
say "desktop JVM ($("$JAVA" -version 2>&1 | head -1))"
rm -rf "$OUT/desktop" && mkdir -p "$OUT/desktop"
cp -r "$STAGE/repo" "$STAGE/inputs.txt" "$STAGE/run.sh" "$OUT/desktop/"
cp "$STAGE/measure.sh" "$OUT/desktop/"
TEST_CP=$TESTS_JAR:$(ls "$JARS"/junit-*.jar):$(ls "$JARS"/hamcrest-core-*.jar)
(cd "$OUT/desktop" && sh run.sh "$JAVA -Xmx2g -Dfile.encoding=UTF-8 -Dsun.stdout.encoding=UTF-8" "$IMPORTER_JAR:$STDLIB" "$TEST_CP")
say "desktop JUnit, RealBooksTest over the staged texts only"
(cd "$OUT/desktop" && env -u LIBRETTO_DATA "$JAVA" -Xmx2g -Dlibretto.repoRoot="$OUT/desktop/repo" -cp "$IMPORTER_JAR:$STDLIB:$TEST_CP" \
    org.junit.runner.JUnitCore $TEST_CLASSES > out/junit.txt 2>&1; echo "exit $?" >> out/junit.txt)
say "desktop: measuring $LARGEST"
(cd "$OUT/desktop" && sh measure.sh "$JAVA" "$IMPORTER_JAR:$STDLIB:$TEST_CP" "$LARGEST" > out/measure.txt 2>&1)
rm -rf "$OUT/desktop/repo"

# 3. Android ---------------------------------------------------------------------------------
avd() {  # create the AVD Libretto_api$1 if it does not exist
    local api=$1 name=Libretto_api$1 home=${ANDROID_AVD_HOME:-$HOME/.android/avd}
    [ -f "$home/$name.ini" ] && return 0
    mkdir -p "$home/$name.avd"
    printf 'avd.ini.encoding=UTF-8\npath=%s\npath.rel=avd/%s.avd\ntarget=android-%s\n' "$home/$name.avd" "$name" "$api" > "$home/$name.ini"
    printf '%s\n' "avd.ini.encoding=UTF-8" "avd.name=$name" "PlayStore.enabled=no" "abi.type=x86_64" "hw.cpu.arch=x86_64" \
        "hw.cpu.ncore=4" "hw.ramSize=4096" "vm.heapSize=512" "disk.dataPartition.size=6G" "hw.lcd.width=1080" \
        "hw.lcd.height=2400" "hw.lcd.density=420" "hw.gpu.enabled=no" "hw.audioInput=no" "hw.audioOutput=no" \
        "hw.camera.back=none" "hw.camera.front=none" "hw.keyboard=yes" "fastboot.forceColdBoot=yes" \
        "image.sysdir.1=system-images/android-$api/google_apis/x86_64/" "tag.id=google_apis" "tag.display=Google APIs" \
        > "$home/$name.avd/config.ini"
}

# Without acceleration the framework never finishes booting (on android-29 system_server keeps
# dying: "Error granting/upgrading runtime permissions" times out), and it is not needed: the
# importer runs in a bare dalvikvm64 with the release's ART and core libraries. So boot() waits
# until /data is writable and dalvikvm64 answers, then stops the framework (adb root; stop) so
# that the runs get the emulator's CPU.
boot() {  # boot() <api> <port>: start the emulator unless it already runs, wait for the runtime
    local api=$1 port=$2 serial=emulator-$2
    if ! "$ADB" -s "$serial" get-state > /dev/null 2>&1; then
        say "booting Libretto_api$api on port $port"
        nohup "$SDK/emulator/emulator" -avd "Libretto_api$api" -port "$port" -no-window -no-audio -no-snapshot \
            -no-boot-anim -accel "$ACCEL" -gpu swiftshader_indirect -wipe-data > "$OUT/logs/emulator-$api.log" 2>&1 &
        sleep 30
    fi
    local waited=0
    until "$ADB" -s "$serial" shell 'touch /data/local/tmp/.libretto && dalvikvm64 -showversion > /dev/null 2>&1' > /dev/null 2>&1; do
        sleep 10; waited=$((waited + 10))
        [ $waited -lt 3600 ] || { say "Libretto_api$api: no runtime after an hour"; return 1; }
    done
    say "Libretto_api$api: runtime ready (boot_completed=$("$ADB" -s "$serial" shell getprop sys.boot_completed | tr -d '\r'))"
    "$ADB" -s "$serial" root > /dev/null
    sleep 5
    "$ADB" -s "$serial" wait-for-device
    "$ADB" -s "$serial" shell stop
    say "Libretto_api$api: framework stopped"
}

run_on() {  # run_on <api> <port>
    local api=$1 serial=emulator-$2 res=$OUT/android-$1
    local sh="$ADB -s $serial shell"
    rm -rf "$res" && mkdir -p "$res"
    $sh "rm -rf $DEV && mkdir -p $DEV/art/dalvik-cache"
    "$ADB" -s "$serial" push "$BUILD/importer.dex.jar" "$BUILD/tests.dex.jar" "$STAGE/inputs.txt" "$STAGE/run.sh" \
        "$STAGE/measure.sh" "$DEV/" > /dev/null
    "$ADB" -s "$serial" push "$STAGE/repo" "$DEV/" > /dev/null
    local vm
    vm=$($sh 'command -v dalvikvm64 || echo /apex/com.android.art/bin/dalvikvm64' | tr -d '\r')
    {
        echo "fingerprint $($sh getprop ro.build.fingerprint | tr -d '\r')"
        echo "sdk $($sh getprop ro.build.version.sdk | tr -d '\r')"
        echo "framework stopped (sys.boot_completed='$($sh getprop sys.boot_completed | tr -d '\r')'); adbd as root"
        echo "vm $vm, $($sh getprop persist.sys.dalvik.vm.lib.2 | tr -d '\r')"
        for p in dalvik.vm.heapgrowthlimit dalvik.vm.heapsize dalvik.vm.heapstartsize; do echo "$p $($sh getprop $p | tr -d '\r')"; done
        echo "locale (persist.sys.locale, ro.product.locale): '$($sh getprop persist.sys.locale | tr -d '\r')' '$($sh getprop ro.product.locale | tr -d '\r')'"
    } > "$res/device.txt"
    say "API $api: importing $(wc -l < "$STAGE/inputs.txt") inputs with $vm"
    local t0=$SECONDS
    $sh "cd $DEV && ANDROID_DATA=$DEV/art sh run.sh $vm $DEV/importer.dex.jar $DEV/tests.dex.jar"
    echo "inputs and dumps: $((SECONDS - t0)) s" >> "$res/device.txt"
    say "API $api: JUnit"
    t0=$SECONDS
    # The default heap: on the android-29 emulator dalvikvm64 -Xmx1g dies at start (SIGSEGV).
    $sh "cd $DEV && ANDROID_DATA=$DEV/art $vm -Dlibretto.repoRoot=$DEV/repo -cp $DEV/importer.dex.jar:$DEV/tests.dex.jar \
        org.junit.runner.JUnitCore $DEVICE_TEST_CLASSES > out/junit.txt 2>&1; echo exit \$? >> out/junit.txt"
    echo "junit: $((SECONDS - t0)) s" >> "$res/device.txt"
    say "API $api: measuring $LARGEST"
    local growth
    growth=$($sh getprop dalvik.vm.heapgrowthlimit | tr -d '\r')
    t0=$SECONDS
    $sh "cd $DEV && ANDROID_DATA=$DEV/art sh measure.sh $vm $DEV/importer.dex.jar:$DEV/tests.dex.jar $LARGEST $growth > out/measure.txt 2>&1"
    echo "measure: $((SECONDS - t0)) s" >> "$res/device.txt"
    "$ADB" -s "$serial" pull "$DEV/out/." "$res/" > /dev/null
}

one_level() {  # one_level <api> <port>: the whole Android side for one API level
    avd "$1"
    boot "$1" "$2"
    run_on "$1" "$2"
    say "API $1: shutting down emulator-$2"
    "$ADB" -s "emulator-$2" emu kill > /dev/null 2>&1 || true
}

# The levels run side by side, each on its own emulator.
mkdir -p "$OUT/logs"
"$ADB" start-server > /dev/null
port=$PORT_BASE
pids=""
for api in $APIS; do
    one_level "$api" "$port" > "$OUT/logs/android-$api.log" 2>&1 &
    pids="$pids $!"
    port=$((port + 2))
done
failed=0
for p in $pids; do wait "$p" || failed=1; done
[ $failed = 0 ] || say "an API level failed: see $OUT/logs/android-*.log"

# 4. Compare ---------------------------------------------------------------------------------
SUMMARY=$OUT/summary.txt
{
    echo "android_compare.sh $(date -u +%Y-%m-%dT%H:%MZ), importer $(grep -o 'VERSION = "[^"]*"' "$REPO/importer/src/main/kotlin/libretto/importer/Importer.kt")"
    echo "commit $(cd "$REPO" && git rev-parse --short HEAD)$(cd "$REPO" && git diff --quiet HEAD -- importer || echo ' (with uncommitted importer changes)')"
    echo "inputs: $(wc -l < "$STAGE/inputs.txt") command-line imports + 2 dumps (unicode, norm)"
    echo
    echo "desktop: $("$JAVA" -version 2>&1 | head -1)"
    echo "  exit status of the imports: $(cat "$OUT"/desktop/out/*.status | sort | uniq -c | tr -s ' ' | tr '\n' ' ')"
    echo "  junit (all tests, RealBooksTest over the staged texts): $(grep -E '^OK|^Tests run|^FAILURES' "$OUT/desktop/out/junit.txt" | tr '\n' ' ')"
    sed 's/^/  measure: /' "$OUT/desktop/out/measure.txt"
    for api in $APIS; do
        res=$OUT/android-$api
        same=0; differ=""
        while read -r name _ _; do
            for ext in json stdout stderr status; do
                if cmp -s "$OUT/desktop/out/$name.$ext" "$res/$name.$ext"; then :; else differ="$differ $name.$ext"; fi
            done
            cmp -s "$OUT/desktop/out/$name.json" "$res/$name.json" && same=$((same + 1))
        done < "$STAGE/inputs.txt"
        for f in unicode.txt norm.txt unicode.log norm.log; do cmp -s "$OUT/desktop/out/$f" "$res/$f" || differ="$differ $f"; done
        echo
        echo "API $api: $(grep fingerprint "$res/device.txt")"
        echo "  edition.json identical: $same of $(wc -l < "$STAGE/inputs.txt")"
        echo "  differing files: ${differ:-none}"
        echo "  junit (all tests but RealBooksTest): $(grep -E '^OK|^Tests run|^FAILURES' "$res/junit.txt" | tr '\n' ' ')"
        sed 's/^/  /' "$res/device.txt"
        sed 's/^/  measure: /' "$res/measure.txt"
    done
} > "$SUMMARY"
cat "$SUMMARY"
