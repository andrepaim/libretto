# The emulator steps of android_compare.sh, sourced by it (and by the tools' tests, with a stand-in
# adb and emulator). Needs SDK, ADB, ACCEL and OUT (the logs go to $OUT/logs/), and say().
#
# Only the AVDs Libretto_api<level> are used (CLAUDE.md). An emulator that already answers on the
# port is used only when it runs that AVD; anything else there is refused untouched. A stopped AVD is
# booted as it is, never with -wipe-data: the same AVDs hold the app's device-test setup. The
# comparison needs no clean device: it works in /data/local/tmp/libretto, which run_on empties first.
# Only an emulator this script started is shut down at the end; one that was already running gets its
# framework started again.

BOOT_WAIT=${BOOT_WAIT:-30}    # seconds after starting an emulator before asking it anything
POLL_WAIT=${POLL_WAIT:-10}    # seconds between questions while it boots
ROOT_WAIT=${ROOT_WAIT:-5}     # seconds for adbd to come back as root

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

avd_name() {  # avd_name <serial>: the AVD the emulator on that serial runs, or nothing
    # adb fails ("device not found") until a starting emulator has registered: that is no answer yet,
    # not an error, so the pipeline (under the callers' pipefail and errexit) never fails.
    "$ADB" -s "$1" emu avd name 2>/dev/null | tr -d '\r' | head -1 || true
}

# Without acceleration the framework never finishes booting (on android-29 system_server keeps
# dying: "Error granting/upgrading runtime permissions" times out), and it is not needed: the
# importer runs in a bare dalvikvm64 with the release's ART and core libraries. So boot() waits
# until /data is writable and dalvikvm64 answers, then stops the framework (adb root; stop) so
# that the runs get the emulator's CPU.
boot() {  # boot() <api> <port>: start the emulator unless it already runs, wait for the runtime
    local api=$1 port=$2 serial=emulator-$2 want=Libretto_api$1 found
    if "$ADB" -s "$serial" get-state > /dev/null 2>&1; then
        found=$(avd_name "$serial")
        if [ "$found" != "$want" ]; then
            say "refusing $serial: it runs the AVD '${found:-unknown}', not $want; choose another PORT_BASE"
            return 1
        fi
        say "$want is already running on port $port; using it and leaving it running"
        # Not started by this run: a marker left by an interrupted one must not make shut_down kill it.
        rm -f "$OUT/logs/started-$port"
    else
        say "booting $want on port $port"
        nohup "$SDK/emulator/emulator" -avd "$want" -port "$port" -no-window -no-audio -no-snapshot \
            -no-boot-anim -accel "$ACCEL" -gpu swiftshader_indirect > "$OUT/logs/emulator-$api.log" 2>&1 &
        echo "$want" > "$OUT/logs/started-$port"
        sleep "$BOOT_WAIT"
        # The emulator may need longer than BOOT_WAIT before it answers at all: ask until it names
        # an AVD, then judge the name once. (Judging the first, empty answer refused a slow start.)
        local asked=0
        found=$(avd_name "$serial")
        while [ -z "$found" ] && [ $asked -lt 120 ]; do
            sleep "$POLL_WAIT"; asked=$((asked + 1))
            found=$(avd_name "$serial")
        done
        if [ "$found" != "$want" ]; then
            say "refusing $serial: after starting $want it answers as '${found:-unknown}'"
            rm -f "$OUT/logs/started-$port"
            return 1
        fi
    fi
    local waited=0
    until "$ADB" -s "$serial" shell 'touch /data/local/tmp/.libretto && dalvikvm64 -showversion > /dev/null 2>&1' > /dev/null 2>&1; do
        sleep "$POLL_WAIT"; waited=$((waited + POLL_WAIT))
        [ $waited -lt 3600 ] || { say "$want: no runtime after an hour"; return 1; }
    done
    say "$want: runtime ready (boot_completed=$("$ADB" -s "$serial" shell getprop sys.boot_completed | tr -d '\r'))"
    "$ADB" -s "$serial" root > /dev/null
    sleep "$ROOT_WAIT"
    "$ADB" -s "$serial" wait-for-device
    "$ADB" -s "$serial" shell stop
    say "$want: framework stopped"
}

on_emulator() {  # on_emulator <api> <port> <command>: avd, boot, then `<command> <api> <port>`, then shut_down
    # shut_down runs on the way out whatever the command did (an EXIT trap: the command may fail under
    # errexit), but only once boot() has accepted the emulator: one it refused is left untouched.
    # Run it in a subshell of its own (android_compare.sh runs each level in the background).
    local api=$1 port=$2
    shift 2
    avd "$api"
    boot "$api" "$port"
    trap "shut_down $api $port" EXIT
    "$@" "$api" "$port"
}

shut_down() {  # shut_down <api> <port>: stop the emulator only if boot() started it
    local port=$2
    if [ -f "$OUT/logs/started-$port" ]; then
        say "API $1: shutting down emulator-$port"
        "$ADB" -s "emulator-$port" emu kill > /dev/null 2>&1 || true
        rm -f "$OUT/logs/started-$port"
    else
        say "API $1: emulator-$port was running before; its framework is started again and it is left running"
        "$ADB" -s "emulator-$port" shell start > /dev/null 2>&1 || true
    fi
}
