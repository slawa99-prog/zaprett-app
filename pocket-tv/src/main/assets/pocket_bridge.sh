#!/system/bin/sh
# The fast-start and opt-in TV transport settings are reversible on known modules.
# Write application state under BASE. Pocket owns all network/firewall operations.
umask 077
BASE="${POCKET_TV_BASE:-/data/adb/pocket-tv}"
MOD="${POCKET_TV_MODULE:-/data/adb/modules/zapret}"
CLI="$MOD/system/bin/zapret"
SESSION="$BASE/session"
LOCK="$BASE/action.lock"
SHELL_BIN="${POCKET_TV_SHELL:-/system/bin/sh}"
RUNTIME="$BASE/runtime"
UPDATE="$BASE/update"
STAGING="${POCKET_TV_STAGING:-/data/adb/modules_update/zapret}"
MAGISK_BIN="${POCKET_TV_MAGISK:-magisk}"
[ ! -x "$RUNTIME/curl" ] || export PATH="$RUNTIME:$PATH"

fail() { printf '%s\n' "$*" >&2; exit 1; }
# Distinguish genuine contention from denied access, unsupported files and write errors.
busy_module() { printf '%s\n' "$*" >&2; exit 75; }
field() { printf '@@%s %s\n' "$1" "$2"; }
phase() { printf '@@PHASE %s\n' "$1" >&2; }
value() { cat "$1" 2>/dev/null; }
boot_id() { cat /proc/sys/kernel/random/boot_id; }
start_token() { sed 's/.*) //' "/proc/$1/stat" 2>/dev/null | awk '{print $20}'; }
identity() { printf '%s %s %s\n' "$1" "$(start_token "$1")" "$(boot_id)"; }
alive() {
    [ -f "$1" ] || return 1
    read -r apid atoken aboot < "$1"
    case "$apid" in ''|*[!0-9]*) return 1 ;; esac
    [ "$aboot" = "$(boot_id)" ] && [ -n "$atoken" ] &&
        [ "$atoken" = "$(start_token "$apid")" ] &&
        [ "$(sed 's/.*) //' "/proc/$apid/stat" 2>/dev/null | awk '{print $1}')" != Z ] &&
        kill -0 "$apid" 2>/dev/null
}
write_state() { printf '%s\n' "$1" > "$SESSION/state.tmp"; mv "$SESSION/state.tmp" "$SESSION/state"; }
active() {
    case "$(value "$SESSION/state")" in starting|running|restoring|cancelling) alive "$SESSION/owner" ;; *) return 1 ;; esac
}
require_module() {
    [ -f "$MOD/module.prop" ] && [ -f "$CLI" ] || fail 'Не найден Zapret Pocket. Установите модуль sevcator через Magisk и перезагрузите приставку.'
    grep -qi 'author=.*sevcator' "$MOD/module.prop" || fail 'В каталоге zapret установлен другой модуль. Нужен Zapret Pocket от sevcator.'
    [ ! -e "$MOD/disable" ] && [ ! -e "$MOD/remove" ] || fail 'Модуль Pocket отключён или ожидает удаления в Magisk. Включите его и перезагрузите приставку.'
}
acquire() {
    mkdir -p "$BASE" || fail 'Не удалось создать каталог SV Pocket.'
    if ! mkdir "$LOCK" 2>/dev/null; then
        if alive "$LOCK/owner"; then busy_module 'Предыдущая операция ещё выполняется. Дождитесь её завершения.'; fi
        # A missing owner may be the brief interval between mkdir and writing it.
        sleep 1
        alive "$LOCK/owner" && busy_module 'Предыдущая операция ещё выполняется.'
        rm -rf "$LOCK"
        mkdir "$LOCK" 2>/dev/null || busy_module 'Каталог управления занят.'
    fi
    identity "$$" > "$LOCK/owner"
    trap 'rm -rf "$LOCK"' EXIT
}
idle_required() {
    update_in_progress && busy_module 'Обновление ещё устанавливается. Дождитесь завершения.'
    [ ! -f "$STAGING/module.prop" ] || busy_module 'Обновление установлено. Сначала перезагрузите приставку.'
    active && busy_module 'Сначала остановите подбор и дождитесь восстановления сервиса.'
    # A Magisk boot/start or a tester opened outside the app may not own our lock.
    # Only match the actual script and its first argument, never a shell -c string.
    snapshot=$(ps -A -o PID,ARGS 2>/dev/null) || fail 'Не удалось проверить, не запускается ли уже модуль.'
    pending=$(printf '%s\n' "$snapshot" | awk -v cli="$CLI" -v trial="$BASE/.trial." -v net="$SESSION/.net." -v boot="$MOD/service.sh" '
        $1 ~ /^[0-9]+$/ {
            i=2
            if ($i ~ /(^|\/)(busybox|toybox)$/ && $(i+1) ~ /^(ash|sh)$/) i++
            if ($i ~ /(^|\/)(sh|ash|bash|mksh)$/) i++
            if (($i==cli || (index($i,net)==1 && $i~/\/test[.]sh$/)) && $(i+1)=="test") testing=1
            if ($i==boot || ((index($i,trial)==1 && $i~/\/restart[.]sh$/) && $(i+1)~/^(restart|sv-stop-worker|sv-safe-stop)$/) || ($i==cli && ($(i+1)=="start" || $(i+1)=="restart"))) starting=1
        }
        END { if (testing) print "test"; else if (starting) print "start" }')
    case "$pending" in
        test) busy_module 'Тестер Pocket уже запущен из терминала или WebUI. Завершите его перед этой операцией.' ;;
        start) busy_module 'Модуль уже запускается. Дождитесь запуска и обновите состояние.' ;;
    esac
}
stock_common=24498c2653ba009e6b090418d6d4f788650ef156d4a935332e38b8e375b41e36
fast_common=368bc0d99c816790251048c74bd2d1782534af42267e4d629a3b062021a47a44
file_hash() { sha256sum "$1" 2>/dev/null | awk '{print $1}'; }
fast_start_mode() {
    case "$(version_code "$MOD")" in 71|72|73|74) ;; *) echo unsupported; return;; esac
    if [ ! -f "$MOD/common.sh" ] || [ -L "$MOD/common.sh" ]; then echo unsupported; return; fi
    case "$(file_hash "$MOD/common.sh")" in
        "$stock_common") echo off;; "$fast_common") echo on;; *) echo unsupported;;
    esac
}
set_fast_start() (
    # The original file remains byte-for-byte as the prefix. Both directions
    # verify the entire input and output. An upstream update never gets rolled back.
    case "$1" in on|off) ;; *) fail 'Неизвестный режим запуска.';; esac
    mode=$(fast_start_mode)
    [ "$mode" != "$1" ] || exit 0
    [ "$mode" != unsupported ] || fail 'Быстрый запуск доступен только для совместимого Pocket 71–74. Файлы не изменены.'
    common="$MOD/common.sh"
    tmp=$(mktemp "$MOD/.sv-pocket-common.XXXXXX") || fail 'Не удалось подготовить изменение.'
    trap 'rm -f "$tmp"' EXIT
    cp -p "$common" "$tmp" || fail 'Не удалось сохранить права файла модуля.'
    if [ "$1" = on ]; then
        from=$stock_common; to=$fast_common
        [ -f "${POCKET_TV_FAST_SOURCE:-}" ] && cat "$POCKET_TV_FAST_SOURCE" >> "$tmp" || fail 'Компонент быстрого запуска недоступен.'
    else
        from=$fast_common; to=$stock_common
        head -c 39097 "$common" > "$tmp" || fail 'Не удалось восстановить оригинальный файл.'
    fi
    [ "$(file_hash "$tmp")" = "$to" ] && "$SHELL_BIN" -n "$tmp" || fail 'Проверка изменения не пройдена. Модуль оставлен без изменений.'
    attrs=$(stat -c '%u:%g:%a' "$common") && [ -n "$attrs" ] && [ "$attrs" = "$(stat -c '%u:%g:%a' "$tmp")" ] || fail 'Права файла не совпали. Модуль оставлен без изменений.'
    if [ -f /sys/fs/selinux/enforce ]; then
        label=$(ls -Zd "$common" | awk '{print $1}')
        case "$label" in *:*:*:*) ;; *) fail 'Не удалось прочитать контекст файла модуля.';; esac
        if [ "$(ls -Zd "$tmp" | awk '{print $1}')" != "$label" ]; then
            chcon "$label" "$tmp" && [ "$(ls -Zd "$tmp" | awk '{print $1}')" = "$label" ] || fail 'Не удалось сохранить контекст файла.'
        fi
    fi
    [ ! -e "$MOD/disable" ] && [ ! -e "$MOD/remove" ] && [ ! -e "$STAGING/module.prop" ] && [ ! -L "$common" ] && [ "$(file_hash "$common")" = "$from" ] ||
        fail 'Модуль изменился во время операции. Обновите состояние.'
    mv -f "$tmp" "$common" || fail 'Не удалось сохранить режим запуска.'
)
auto_fast_start() {
    if ! (require_module) || [ ! -f "$MOD/service.sh" ]; then field FAST_AUTO unavailable; return; fi
    # An update can replace even an already patched file. Retry against the final module.
    if update_in_progress || [ -f "$STAGING/module.prop" ]; then field FAST_AUTO deferred; return; fi
    case "$(fast_start_mode)" in
        on) field FAST_AUTO already_on; return ;;
        unsupported) field FAST_AUTO unsupported; return ;;
    esac
    # Release the operation lock on every exit, including transient contention.
    ( acquire; idle_required; require_module
      [ -f "$MOD/service.sh" ] || exit 1
      set_fast_start on || exit 1
      [ "$(fast_start_mode)" = on ] )
    case "$?" in
        0) field FAST_AUTO applied ;;
        75) field FAST_AUTO deferred ;;
        *) fail 'Не удалось применить быстрый запуск. Обновите состояние модуля.' ;;
    esac
}
catalog_id() {
    # Preserve the existing fingerprint, but start sha256sum once for the whole
    # catalog instead of hundreds of separate processes on a TV box.
    directory="$(catalog_directory)"
    set --
    for f in "$directory/"*.sh; do [ ! -f "$f" ] || set -- "$@" "$f"; done
    # Include the lists and settings controlling the measured path on SV.
    # Do not touch the 71/72 fingerprint or execute module code to read it.
    if grep -qx 'version=v7[34]-sv[12]' "$MOD/module.prop"; then
        for f in "$MOD/config/bypass-calls" "$MOD/config/interface-only" "$MOD/config/ipset-filter" "$MOD/config/quic-block" \
                 "$MOD/list/"*.txt "$MOD/dnscrypt/cloaking-rules.txt" "$MOD/dnscrypt/blocked-names.txt" "$MOD/dnscrypt/blocked-ips.txt"; do
            [ ! -f "$f" ] || [ -L "$f" ] || set -- "$@" "$f"
        done
    fi
    # Stock and SV editions of v73/v74 share a version code and profiles but have different
    # testers. Keep the old 71/72 fingerprint; never rank results from another edition.
    { awk '/^versionCode=/{v=substr($0,13); print v} /^version=/{label=$0}
           END{if (v=="73" || v=="74") print label}' "$MOD/module.prop"
      [ "$#" -eq 0 ] || sha256sum "$@"; } | sha256sum | awk '{print $1}'
}
version_code() { [ ! -f "$1/module.prop" ] || sed -n 's/^versionCode=//p' "$1/module.prop" | tr -d '\r'; }
update_in_progress() { [ "$(value "$UPDATE/state")" = installing ] && alive "$UPDATE/owner"; }
update_state() { printf '%s\n' "$1" > "$UPDATE/state.tmp"; mv "$UPDATE/state.tmp" "$UPDATE/state"; }
update_status() {
    state="$(value "$UPDATE/state")"
    target="$(value "$UPDATE/version")"
    if [ "$state" = installing ] && ! alive "$UPDATE/owner"; then
        state="$(value "$UPDATE/state")"
        if [ "$state" = installing ]; then
            if [ "$(value "$UPDATE/exit")" = 0 ] && [ -n "$target" ] && [ "$(version_code "$STAGING")" = "$target" ]; then state=pending_reboot
            else state=interrupted; fi
        fi
    fi
    if [ "$state" = pending_reboot ] && [ "$(value "$UPDATE/boot")" != "$(boot_id)" ]; then
        if [ -n "$target" ] && [ "$(version_code "$MOD")" = "$target" ] && [ ! -f "$STAGING/module.prop" ]; then state=completed
        elif [ ! -f "$STAGING/module.prop" ]; then state=failed; fi
    fi
    # Also detect an update staged independently in the Magisk app.
    if { [ -z "$state" ] || [ "$state" = idle ] || [ "$state" = completed ]; } && [ -f "$STAGING/module.prop" ]; then
        state=pending_reboot; target="$(version_code "$STAGING")"
    fi
    field UPDATE_STATE "${state:-idle}"
    field UPDATE_VERSION "${target:-0}"
    if [ -f "$STAGING/module.prop" ]; then field UPDATE_STAGED 1; else field UPDATE_STAGED 0; fi
    printf '@@UPDATE_LOG\n'
    tail -n 100 "$UPDATE/install.log" 2>/dev/null
    return 0
}
install_update() {
    require_module; acquire; idle_required
    package="${1:-}"; target="${2:-}"; digest="${3:-}"
    case "$target" in ''|*[!0-9]*) fail 'Некорректная версия обновления.' ;; esac
    case "$digest" in ''|*[!a-f0-9]*) fail 'Некорректная контрольная сумма.' ;; esac
    [ "${#digest}" = 64 ] || fail 'Некорректная контрольная сумма.'
    installed="$(version_code "$MOD")"
    case "$installed" in ''|*[!0-9]*) fail 'Не удалось определить версию установленного модуля.' ;; esac
    [ "$target" -gt "$installed" ] || fail 'Эта или более новая версия уже установлена.'
    [ -f "$package" ] || fail 'Файл обновления не найден. Скачайте его заново.'
    command -v "$MAGISK_BIN" >/dev/null 2>&1 || fail 'Magisk не найден. Установка обновления недоступна.'
    command -v setsid >/dev/null 2>&1 || fail 'Фоновая установка недоступна на этой приставке.'
    mkdir -p "$UPDATE" || fail 'Не удалось подготовить обновление.'
    cp "$package" "$UPDATE/package.tmp" || fail 'Не удалось сохранить файл обновления.'
    actual="$(sha256sum "$UPDATE/package.tmp" | awk '{print $1}')"
    [ "$actual" = "$digest" ] || { rm -f "$UPDATE/package.tmp"; fail 'Файл обновления повреждён. Установка отменена.'; }
    mv "$UPDATE/package.tmp" "$UPDATE/package.zip" || fail 'Не удалось сохранить обновление.'
    # Keep the complete installed module plus configuration as a private recovery checkpoint.
    # Retain one checkpoint; it is never uploaded or exposed through intents.
    tar -czf "$UPDATE/before-update.tmp.tar.gz" -C "$MOD" . || fail 'Не удалось сохранить резервную копию. Установка отменена.'
    mv "$UPDATE/before-update.tmp.tar.gz" "$UPDATE/before-update.tar.gz" || fail 'Не удалось сохранить резервную копию.'
    printf '%s\n' "$target" > "$UPDATE/version"
    printf '%s\n' "$(boot_id)" > "$UPDATE/boot"
    rm -f "$UPDATE/exit"
    cp "$0" "$UPDATE/runner.sh" || fail 'Не удалось подготовить установку.'
    printf 'Сохранена резервная копия Pocket %s. Установка v%s…\n' "$installed" "$target" > "$UPDATE/install.log"
    update_state installing
    nohup setsid "$SHELL_BIN" "$UPDATE/runner.sh" run-update >> "$UPDATE/install.log" 2>&1 < /dev/null &
    runner=$!
    identity "$runner" > "$UPDATE/owner"
    sleep 1
    update_status
}
run_update() {
    identity "$$" > "$UPDATE/owner"
    # The installer is deliberately detached: closing SV Pocket must not kill Magisk mid-install.
    "$MAGISK_BIN" --install-module "$UPDATE/package.zip"
    result=$?
    printf '%s\n' "$result" > "$UPDATE/exit"
    printf 'Magisk завершил установку: код %s.\n' "$result"
    if [ "$result" = 0 ] && [ "$(version_code "$STAGING")" = "$(value "$UPDATE/version")" ]; then
        update_state pending_reboot
        printf 'Обновление установлено. Перезагрузите приставку для завершения.\n'
    else
        update_state failed
        printf 'Обновление не завершено. Сохранена резервная копия; подробности выше.\n'
    fi
}
catalog_directory() {
    # Installation normally copies the bundled scripts into strategy/. If boot
    # has not initialized that directory yet, read the original layout directly.
    # Never invoke common.sh just to populate the UI.
    for directory in "$MOD/strategy" "$MOD/strategies" "$MOD/zapret"; do
        for file in "$directory/"*.sh; do
            [ -f "$file" ] || continue
            case "${file##*/}" in zapret.sh|make-unkillable.sh) continue ;; esac
            printf '%s\n' "$directory"
            return
        done
    done
    printf '%s\n' "$MOD/strategy"
}
catalog() {
    directory="$(catalog_directory)"
    set --
    for file in "$directory/"*.sh; do
        [ -f "$file" ] || continue
        name="${file##*/}"; name="${name%.sh}"
        case "$name" in zapret|make-unkillable) continue ;; esac
        # The CLI uses newline-separated strategy names too.
        set -- "$@" "$name"
    done
    [ "$#" -eq 0 ] || printf '%s\n' "$@" | sort
}
prepare_curl() {
    # Pocket v71 bundles a Termux curl executable without its shared libraries.
    # Install our ABI-matched Android executable into our own directory, leaving
    # the module intact. Its resolver can discover the working fallback via PATH.
    printf 'SV Pocket: проверка curl перед запуском\n' > "$BASE/preflight.log"
    [ -f "$MOD/common.sh" ] || fail 'Не найден common.sh модуля Pocket. Переустановите модуль.'
    [ -f "${POCKET_TV_CURL_SOURCE:-}" ] && [ -s "${POCKET_TV_CA_SOURCE:-}" ] ||
        fail 'Встроенный curl или сертификаты недоступны. Обновите APK SV Pocket.'
    mkdir -p "$RUNTIME" || fail 'Не удалось подготовить curl.'
    cp "$POCKET_TV_CURL_SOURCE" "$RUNTIME/curl.bin.tmp" &&
        chmod 700 "$RUNTIME/curl.bin.tmp" || fail 'Не удалось подготовить встроенный curl.'
    if ! "$RUNTIME/curl.bin.tmp" --version >> "$BASE/preflight.log" 2>&1; then
        fail 'Встроенный curl не запускается на этой приставке. Причина записана в журнале; сервис и прошлый рейтинг сохранены.'
    fi
    mv "$RUNTIME/curl.bin.tmp" "$RUNTIME/curl.bin" || fail 'Не удалось установить встроенный curl.'
    cp "$POCKET_TV_CA_SOURCE" "$RUNTIME/ca-bundle.pem.tmp" &&
        mv "$RUNTIME/ca-bundle.pem.tmp" "$RUNTIME/ca-bundle.pem" || fail 'Не удалось подготовить сертификаты HTTPS.'
    {
        printf '#!%s\n' "$SHELL_BIN"
        cat <<'CURL_WRAPPER'
case "$0" in
    /*) runtime_dir=${0%/*} ;; # Pocket resolves this executable to an absolute path.
    *) runtime_dir="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)" || exit 1 ;;
esac
exec "$runtime_dir/curl.bin" --disable --cacert "$runtime_dir/ca-bundle.pem" "$@"
CURL_WRAPPER
    } > "$RUNTIME/curl.tmp"
    chmod 700 "$RUNTIME/curl.tmp" && mv "$RUNTIME/curl.tmp" "$RUNTIME/curl" || fail 'Не удалось подготовить команду curl.'
    export PATH="$RUNTIME:$PATH"
    if [ -f "$MOD/curl" ]; then
        printf '\nCurl модуля Pocket:\n' >> "$BASE/preflight.log"
        "$MOD/curl" --version >> "$BASE/preflight.log" 2>&1 || true
    fi
    resolved="$("$SHELL_BIN" -c 'MODPATH="$1"; . "$MODPATH/common.sh"; resolve_downloader' pocket-preflight "$MOD" 2>> "$BASE/preflight.log")"
    if [ -z "$resolved" ] || ! "$resolved" --version >> "$BASE/preflight.log" 2>&1; then
        fail 'Pocket не смог выбрать рабочий curl. Откройте журнал. Сервис и прошлый рейтинг сохранены.'
    fi
    printf '\nSV Pocket: curl готов: %s\n' "$resolved" >> "$BASE/preflight.log"
}
process_service_status() {
    # Reading state must never source common.sh or invoke the module CLI. One
    # process snapshot replaces repeated pgrep calls and layout migrations.
    processes="$(ps -A -o PID,ARGS 2>/dev/null)" || return 1
    printf '%s\n' "$processes" | awk -v mod="$MOD" '
        function basename(path) { sub(/^.*\//, "", path); return path }
        $1 ~ /^[0-9]+$/ && NF >= 2 {
            rows++
            program=basename($2)
            if (program == "nfqws" || program == "nfqws2") engine=1
            if (program == "dnscrypt-proxy") dns=1
            script=$2
            if (program == "sh" || program == "bash" || program == "mksh" || program == "busybox") {
                script=""
                for (i=3; i<=NF; i++) {
                    # A shell command string mentioning a path is not a service.
                    if ($i == "-c") break
                    if (substr($i,1,1) == "-" || $i == "sh") continue
                    script=$i; break
                }
            }
            if (script == mod "/zapret/zapret.sh" || script == mod "/zapret.sh") supervisor=1
            if (script == mod "/dnscrypt/dnscrypt.sh" || script == mod "/dnscrypt.sh") dns=1
        }
        END {
            if (!rows) exit 1
            if (supervisor && engine) print "running"
            else if (supervisor || engine || dns) print "degraded"
            else print "stopped"
        }'
}
service_status() {
    command -v timeout >/dev/null 2>&1 || { printf 'Не найдена системная команда timeout.\n' >&2; return 1; }
    timeout -s KILL 5 "$SHELL_BIN" "$0" service-state
}
# The setting is for the next start. SV editions also publish the strategy
# actually loaded by the current worker. Only read their receipt, never source
# a module script when inspecting state. Stock editions have no receipt.
has_live_receipt() {
    [ -r "$MOD/.service/sv-active" ] ||
        { [ -f "$MOD/sv-process.sh" ] && grep -q 'sv_active_record ' "$MOD/zapret/zapret.sh" 2>/dev/null; }
}
live_choice() (
    dir="$MOD/.service"
    [ -r "$dir/sv-active" ] || exit 1
    { IFS= read -r p && IFS= read -r when_started && IFS= read -r name; } < "$dir/sv-active" || exit 1
    case "$p" in ''|*[!0-9]*|0|1) exit 1 ;; esac
    [ -n "$when_started" ] && [ -n "$name" ] &&
        [ "$p" = "$(value "$dir/nfqws.pid")" ] || exit 1
    IFS= read -r proc < "/proc/$p/stat" || exit 1
    set -f; set -- ${proc##*) }
    case "$1" in Z|X|x) exit 1 ;; esac
    [ "$#" -ge 20 ] && [ "$when_started" = "${20}" ] &&
        [ "$2" = "$(value "$dir/zapret.pid")" ] || exit 1
    [ "/proc/$p/exe" -ef "$MOD/zapret/nfqws" ] ||
        [ "/proc/$p/exe" -ef "$MOD/zapret/nfqws2" ] || exit 1
    [ "$(start_token "$p")" = "$when_started" ] || exit 1
    printf '%s\n' "$name"
)
confirm_live() {
    [ "$(service_status)" = running ] || return 1
    has_live_receipt || return 0
    [ "$(live_choice)" = "$1" ] && return 0
    # The supervisor may still be publishing its startup receipt.
    sleep 1
    [ "$(live_choice)" = "$1" ]
}
# Use the installed module's existing per-application transport option.
# Read-only on startup. Never write rules, edit other apps' lists or enable
# the global setting. The separate backup also permits undo after process loss.
TV_PKG=com.google.android.youtube.tv
TV_FILE="$MOD/config/quic-block"
TV_BACKUP="$BASE/tv-transport-backup"
tv_disabled() {
    [ -f "$1" ] && [ ! -L "$1" ] && [ -r "$1" ] || return 1
    [ "$(stat -c %s "$1" 2>/dev/null)" -le 16 ] 2>/dev/null || return 1
    case "$(value "$1")" in off|0|'') return 0 ;; *) return 1 ;; esac
}
tv_owned() {
    [ -d "$TV_BACKUP" ] && [ ! -L "$TV_BACKUP" ] &&
        { [ -f "$TV_BACKUP/absent" ] || tv_disabled "$TV_BACKUP/original"; } &&
        [ -f "$TV_FILE" ] && [ ! -L "$TV_FILE" ] &&
        [ "$(file_hash "$TV_FILE")" = "$(value "$TV_BACKUP/digest")" ] &&
        [ "$(value "$TV_FILE")" = "$TV_PKG" ]
}
tv_tcp_state() (
    [ -d "$MOD/config" ] && [ ! -L "$MOD/config" ] && [ ! -L "$TV_FILE" ] &&
        grep -q '^version=v74-sv[12][[:space:]]*$' "$MOD/module.prop" &&
        [ "$(version_code "$MOD")" = 74 ] || { echo unknown; exit; }
    if tv_owned; then echo on; exit; fi
    if [ -e "$TV_FILE" ] && ! tv_disabled "$TV_FILE"; then echo external; exit; fi
    if [ "$(fast_start_mode)" = unsupported ] ||
       ! grep -q 'apply_quic_block' "$MOD/zapret/zapret.sh" 2>/dev/null; then echo unknown; exit; fi
    echo off
)
# The bundled module resolves package UIDs in the primary Android user.
# Fail closed on shared UIDs, package ambiguity or secondary profiles.
tv_uid() (
    [ "$(timeout -s KILL 4 am get-current-user 2>/dev/null)" = 0 ] || exit 1
    list=$(timeout -s KILL 6 cmd package list packages -U 2>/dev/null) || exit 1
    printf '%s\n' "$list" | awk -v pkg="package:$TV_PKG" '
        $1 ~ /^package:/ && $2 ~ /^uid:[0-9]+$/ {
            id=substr($2,5); seen[id]++
            if($1==pkg) {n++;me=id}
            if($1 ~ /^package:com.google.android.youtube.tv$/ && $1!=pkg) conflict=1
        }
        END{if(n==1 && !conflict && me+0>=10000 && me+0<100000 && seen[me]==1) print me;else exit 1}'
)
tv_rule() {
    timeout -s KILL 3 "$1" -t filter -C OUTPUT -j ZAPRET_QUIC >/dev/null 2>&1 &&
    timeout -s KILL 3 "$1" -t filter -C ZAPRET_QUIC -p udp --dport 443 -m owner --uid-owner "$2" \
        -j REJECT --reject-with "$3" >/dev/null 2>&1
}
tv_ready() {
    tv_rule iptables "$1" icmp-port-unreachable || return 1
    if awk '$4=="00" {global=1} END{exit !global}' /proc/net/if_inet6 2>/dev/null; then
        tv_rule ip6tables "$1" icmp6-port-unreachable || return 1
    fi
}
tv_restore_file() (
    tv_owned || exit 1
    if [ -f "$TV_BACKUP/absent" ]; then
        rm -f "$TV_FILE" || exit 1
    else
        tmp=$(mktemp "$MOD/config/.tv-restore.XXXXXX") || exit 1
        trap 'rm -f "$tmp"' EXIT
        cp -p "$TV_BACKUP/original" "$tmp" && cmp -s "$tmp" "$TV_BACKUP/original" &&
            tv_owned && mv -f "$tmp" "$TV_FILE" || exit 1
    fi
    rm -f "$TV_BACKUP/absent" "$TV_BACKUP/original" "$TV_BACKUP/digest"
    rmdir "$TV_BACKUP" 2>/dev/null || :
)
tv_set_file() (
    [ "$(tv_tcp_state)" = off ] || exit 1
    [ ! -L "$TV_BACKUP" ] || exit 1
    mkdir -p "$TV_BACKUP" || exit 1
    rm -f "$TV_BACKUP/absent" "$TV_BACKUP/original" "$TV_BACKUP/digest" || exit 1
    tmp=$(mktemp "$MOD/config/.tv-mode.XXXXXX") || exit 1
    trap 'rm -f "$tmp"' EXIT
    if [ -e "$TV_FILE" ]; then
        tv_disabled "$TV_FILE" && cp -p "$TV_FILE" "$TV_BACKUP/original" &&
            cp -p "$TV_FILE" "$tmp" || exit 1
    else
        : > "$TV_BACKUP/absent" || exit 1
    fi
    printf '%s\n' "$TV_PKG" > "$tmp" || exit 1
    digest=$(file_hash "$tmp")
    [ -n "$digest" ] && printf '%s\n' "$digest" > "$TV_BACKUP/digest" || exit 1
    [ ! -L "$TV_FILE" ] || exit 1
    if [ -e "$TV_BACKUP/absent" ]; then
        [ ! -e "$TV_FILE" ] || exit 1
    else
        tv_disabled "$TV_FILE" && cmp -s "$TV_FILE" "$TV_BACKUP/original" || exit 1
    fi
    mv -f "$tmp" "$TV_FILE" && tv_owned
)
tv_restart() {
    [ "$(value "$MOD/config/current-strategy")" = "$1" ] &&
        "$SHELL_BIN" "$CLI" restart && confirm_live "$1" &&
        [ "$(value "$MOD/config/current-strategy")" = "$1" ]
}
tv_switch() {
    require_module; acquire; idle_required
    goal="$2"
    [ -n "$goal" ] && [ "$(value "$MOD/config/current-strategy")" = "$goal" ] &&
        catalog | grep -Fx -- "$goal" >/dev/null || fail 'Стратегия изменилась. Обновите состояние.'
    svc=$(service_status) || fail 'Не удалось прочитать состояние сервиса.'
    if [ "$1" = tv-tcp-off ]; then
        [ "$(tv_tcp_state)" = on ] && tv_restore_file ||
            fail 'Настройка изменилась вне SV Pocket. Чужие правила сохранены.'
        if [ "$svc" != stopped ]; then
            tv_restart "$goal" || fail 'Настройка возвращена. Перезагрузите приставку для перезапуска сервиса.'
        fi
        field TV_TCP off; return 0
    fi
    [ "$svc" = running ] && confirm_live "$goal" || fail 'Сначала включите текущую стратегию.'
    uid=$(tv_uid) || fail 'Не удалось однозначно определить приложение YouTube для Android TV в основном профиле.'
    tv_set_file || fail 'Режим недоступен или настройкой управляет другой модуль. Проверьте журнал.'
    if tv_restart "$goal"; then
        # The supervisor installs the per-UID setting just after the worker starts.
        for delay in 0 1 1 2; do
            [ "$delay" = 0 ] || sleep "$delay"
            if tv_owned && tv_ready "$uid" && [ "$(tv_uid)" = "$uid" ] &&
                [ "$(value "$MOD/config/current-strategy")" = "$goal" ] && confirm_live "$goal"; then
                field TV_TCP on; return 0
            fi
        done
    fi
    tv_restore_file || fail 'Режим не подтверждён. Не удалось вернуть настройку. Откройте диагностику.'
    tv_restart "$goal" || fail 'Режим не подтверждён. Настройка возвращена. Проверьте состояние сервиса.'
    fail 'Модуль не подтвердил режим TCP для YouTube. Возвращены прежние настройки.'
}

# For a TV check or a completed network rating. Compare the Google-specific TCP stanza,
# never execute profile files. No paths or rule text leave the device.
tv_profile_groups() (
    dir=$(catalog_directory)
    [ -d "$dir" ] && [ ! -L "$dir" ] || exit 0
    set --
    for file in "$dir/"*.sh; do
        [ -f "$file" ] && [ ! -L "$file" ] || continue
        case "$file" in *'
'*|*'	'*) continue ;; esac
        set -- "$@" "$file"
        [ "$#" -le 1000 ] || exit 0
    done
    [ "$#" -gt 0 ] || exit 0
    timeout -s KILL 4 awk '
        function emit() {
            if (rule=="" || name=="") return
            if (!(rule in ids)) ids[rule]=++n
            print "@@PROFILE " ids[rule] " " name
        }
        FNR==1 {emit(); name=FILENAME; sub(/^.*\//,"",name); sub(/\.sh$/,"",name); rule=""}
        !/^[ \t]*#/ && /--filter-tcp=/ && /\/list-google\.txt([ "[:space:]]|$)/ {
            row=$0; sub(/^.*--filter-tcp=/,"",row)
            sub(/[ \t]*--new.*/,"",row); gsub(/[ \t]+/," ",row)
            rule=rule "|" row
        }
        END {emit()}' "$@" 2>/dev/null && echo '@@PROFILE_END ok'
)
# Read counters only for the existing verified per-UID rule. They are
# cumulative since module start, not a byte count for one video.
tv_block_count() {
    { timeout -s KILL 2 "$1" -t filter -v -S ZAPRET_QUIC && echo '::complete'; } |
    awk -v owner="$2" '
        $1=="::complete" {ok=1; next}
        $1=="-A" || $2=="-A" {
            uid=target=proto=port=chain=""; count=-1
            if ($1 ~ /^\[[0-9]+:[0-9]+\]$/) count=substr($1,2)+0
            for (i=1;i<NF;i++) {
                if ($i=="--uid-owner") uid=$(i+1)
                if ($i=="-A") chain=$(i+1)
                if ($i=="-j") target=$(i+1)
                if ($i=="-p") proto=$(i+1)
                if ($i=="--dport") port=$(i+1)
                if ($i=="-c" && $(i+1)~/^[0-9]+$/) count=$(i+1)+0
            }
            if (chain=="ZAPRET_QUIC" && uid==owner && target=="REJECT" && proto=="udp" && port=="443") {
                n++; packets=count
            }
        }
        END {if(ok && n==1 && packets>=0) printf "%.0f\n", packets; else print "?"}'
}
# No global logcat fallback, temp file or unfiltered diagnostics. Only
# selected groups of symptoms, never titles, session IDs, raw lines or URLs.
tv_evidence() (
    exec 2>/dev/null
    require_module
    grep -q '^version=v74-sv[12][[:space:]]*$' "$MOD/module.prop" || exit 1
    case "$1" in ''|*[!0-9]*) exit 1 ;; esac
    [ "${#1}" = 13 ] || exit 1
    since=$(printf '%s' "$1" | cut -c1-10)
    fraction=$(printf '%s' "$1" | cut -c11-13)
    now=$(date +%s)
    [ "$since" -le "$now" ] && [ "$((now-since))" -le 300 ] || exit 1
    if who=$(tv_uid); then
        if [ "$(tv_tcp_state)" = on ]; then
            if tv_ready "$who"; then echo '@@TV_RULE ok'; else echo '@@TV_RULE incomplete'; fi
            printf '@@TV_UDP %s/%s\n' "$(tv_block_count iptables "$who")" "$(tv_block_count ip6tables "$who")"
        fi
        # --uid is mandatory; old logcat versions that reject it return unknown.
        { timeout -s KILL 4 logcat -b main -d --uid="$who" -v epoch -T "$since.$fraction" '*:V' && echo '::complete'; } |
        awk -v start="$since.$fraction" -v untiltime="$now" '
            $0=="::complete" {ok=1;next}
            $1 ~ /^[0-9]+\.[0-9]+$/ && $1+0>=start+0 && $1+0<untiltime+1 {
                rows++
                s=tolower($0)
                if (s ~ /err_name_not_resolved|unknownhostexception|eai_(again|nodata|noname)|unable to resolve host|err_dns_/) err["DNS"]++
                if (s ~ /err_(ssl|cert|tls)_|sslhandshakeexception|certpathvalidatorexception|sslpeerunverifiedexception|certificate verify failed/) err["TLS"]++
                if (s ~ /err_quic_|quicexception/) err["QUIC"]++
                if (s ~ /err_(connection_)?timed_out|sockettimeoutexception|etimedout/) err["TIMEOUT"]++
                if (s ~ /err_connection_(closed|refused|reset|aborted)|econnreset|econnrefused|connection reset by peer/) err["RESET"]++
                if (s ~ /err_(address_unreachable|network_changed|internet_disconnected)|enetunreach|ehostunreach|noroutetohostexception/) err["ROUTE"]++
                # MediaCodec also logs unsuccessful probes, fallbacks and
                # teardown warnings on good playback. Never classify by tag alone.
                # Creation of a decoder is context, never proof that frames
                # were displayed. Enumeration of supported formats is excluded.
                if (s ~ /(ccodec|acodec|mediacodec).*created component/ && s ~ /decoder/ && s !~ /fail|exception/) {
                    if (s ~ /[._-]av0?1[._-]/) err["OPENED_AV1"]++
                    if (s ~ /[._-]vp0?9[._-]/) err["OPENED_VP9"]++
                    if (s ~ /[._-](avc|h264)[._-]/) err["OPENED_AVC"]++
                    if (s ~ /[._-](aac|mp4a)[._-]/) err["OPENED_AAC"]++
                    if (s ~ /[._-]opus[._-]/) err["OPENED_OPUS"]++
                }
                stage=""
                if (s ~ /mediacodec.*(try next|trying next|fall(ing)? back)/) err["MC_RETRY"]++
                else if (s ~ /(decoderinitializationexception|error_code_decoder_init_failed|failed to initialize decoder)/) stage="INIT"
                else if (s ~ /mediacodec.*(configure failed|failed to configure|configurecodec returning error)/) stage="CONFIG"
                else if (s ~ /mediacodec.*(start failed|failed to start|start returned error)/) stage="START"
                else if (s ~ /mediacodec.*(codec reported err(or)? [0-9-]|codecexception)|mediacodec(video|audio)?decoderexception|error_code_decod(ing|er)_|mediacodec(video|audio)renderer error/) stage="CODEC"
                else if (s ~ /mediacodec.*(failed|exception|error 0x)/) {
                    if (s ~ /surface|dataspace|nativewindow/) err["MC_SURFACE"]++
                    else if (s ~ /release|flush|disconnect|stop/) err["MC_RELEASE"]++
                    else err["MC_OTHER"]++
                }
                if (stage!="") {
                    err["DECODE"]++
                    err["MC_" stage]++
                    if (s ~ /insufficient.resource|error_reclaimed|0xfffffff4|0x80001000|no_memory|out of memory/) err["MC_RESOURCE"]++
                    if (s ~ /audio|aac|mp4a|opus|vorbis/) err["MC_AUDIO"]++
                    if (s ~ /video|av01|av1[. ]|avc|h264|vp9|hevc/) err["MC_VIDEO"]++
                    if (s ~ /(^|[^a-z0-9])av0?1([^a-z0-9]|$)/) err["AV1"]++
                    if (s ~ /vp0?9/) err["VP9"]++
                    if (s ~ /avc|h264/) err["AVC"]++
                    if (s ~ /aac|mp4a/) err["AAC"]++
                    if (s ~ /opus/) err["OPUS"]++
                }
                if (s ~ /audiotrack.*(init check failed|error initializing|could not create|creation failed)|audiosink.*(initializationexception|writeexception)|error_code_audio_track_/) err["AUDIO_OUT"]++
                if (s ~ /error_code_drm_|drmsessionexception|notprovisionedexception|deniedbyserverexception|mediadrm(state|reset)exception|mediadrm.*(opensession|providekeyresponse).*failed/) err["DRM"]++
                if (s ~ /error_code_io_network_connection_failed|httpdatasourceexception|err_internet_disconnected|err_http2_protocol_error/) err["NET_IO"]++
                if (s ~ /error_code_parsing_|unrecognizedinputformatexception|manifestparserexception/) err["STREAM"]++
                if (s ~ /(http(\/[0-9.]+)?( error| response| status)?|response[ _]?code|status[ _]?code)[ =:]+403([^0-9]|$)/) err["HTTP403"]++
                if (s ~ /(http(\/[0-9.]+)?( error| response| status)?|response[ _]?code|status[ _]?code)[ =:]+429([^0-9]|$)/) err["HTTP429"]++
                if (s ~ /(http(\/[0-9.]+)?( error| response| status)?|response[ _]?code|status[ _]?code)[ =:]+5[0-9][0-9]([^0-9]|$)/) err["HTTP5XX"]++
                if (s ~ /googlevideo\.com/ && s ~ /err_|fail|timeout|exception|error/) err["VIDEO_HOST"]++
            }
            END {
                if (!ok) {print "@@TV_LOG unavailable"; exit}
                print (rows ? "@@TV_LOG read" : "@@TV_LOG empty")
                for (e in err) print "@@TV_SIGNAL " e " " err[e]
            }'
    else
        echo '@@TV_LOG unavailable'
    fi
    tv_profile_groups
    exit 0
)

# Local snapshot for the support log only. No DNS lookups, network probes,
# module scripts or raw addresses, UIDs, package lists or firewall dumps.
tv_net_report() (
    exec 2>/dev/null
    set -f
    [ -f "$MOD/module.prop" ] && grep -q '^version=v74-sv[12][[:space:]]*$' "$MOD/module.prop" || exit 0
    printf '\n=== TV network (local, %s) ===\n' "$(sed -n 's/^version=\(v74-sv[12]\)$/\1/p' "$MOD/module.prop")"
    command -v timeout >/dev/null || { echo 'snapshot unavailable'; exit 0; }
    # DNSCrypt may be restarting while its redirect is still installed.
    # A listening socket alone does not prove that the upstream responds.
    d="$MOD/.service"
    if [ -f "$d/sv-stop-times" ] && [ ! -L "$d/sv-stop-times" ]; then
        awk 'NR==1 && NF==4 && $1<=$2 && $2<=$3 && $3<=$4 {
          printf "Stop (s): processes %.2f rules %.2f settings %.2f\n",$2-$1,$3-$2,$4-$3
        }' "$d/sv-stop-times"
    fi
    dns=unconfirmed
    if [ -f "$d/dnscrypt.pid" ] && [ ! -L "$d/dnscrypt.pid" ]; then
        read -r p rest < "$d/dnscrypt.pid" || :
        case "$p" in ''|*[!0-9]*|0|1|????????*) : ;;
            *) if [ "/proc/$p/exe" -ef "$MOD/dnscrypt/dnscrypt-proxy" ] &&
                    IFS= read -r st < "/proc/$p/stat"; then
                   set -- ${st##*) }
                   case "$1" in Z|X|x) dns=dead ;; T|t) dns=stopped ;; [RSDI]) dns="pid=$p state=$1" ;; esac
               fi ;;
        esac
    fi
    listener() {
        timeout -s KILL 1 awk -v state="$2" '
            $2 == "0100007F:1485" && $4 == state {seen=1}
            END {print NR ? seen+0 : "?"}' "/proc/net/$1" || echo '?'
    }
    case "$(timeout -s KILL 2 settings get global private_dns_mode)" in
        off) pd=off ;; opportunistic) pd=auto ;; hostname) pd=strict ;; *) pd='?' ;;
    esac
    printf 'DNSCrypt %s loopback5253(udp/tcp)=%s/%s privateDNS=%s\n' "$dns" "$(listener udp 07)" "$(listener tcp 0A)" "$pd"
    case "$(value /proc/sys/net/ipv4/tcp_timestamps)" in
        0) ts=off ;; 1) ts=on ;; 2) ts=on-no-offset ;; *) ts='?' ;;
    esac
    printf 'TCP timestamps: %s\n' "$ts"
    q=/proc/net/netfilter/nfnetlink_queue
    if [ ! -r "$q" ] || ! timeout -s KILL 1 awk '
        $1=="200" && NF>=8 && $3 $6 $7 $8 ~ /^[0-9]+$/ {
            printf "NFQUEUE 200: bound=1 pending=%d dropped=%d user_dropped=%d seq=%.0f\n",$3,$6,$7,$8
            found=1
        }
        END {if(!found) print "NFQUEUE 200: bound=0"}' "$q"; then echo 'NFQUEUE 200: unknown'; fi
    # Never output an unfiltered line, including on command failure.
    { timeout -s KILL 2 ps -A -o PID,ARGS && echo '::complete'; } | awk '
        $1=="::complete" {ok=1}
        $1~/^[0-9]+$/ && $2=="com.google.android.youtube.tv" {tv++}
        $1~/^[0-9]+$/ && $2~/^com\.google\.android\.youtube\.tv:/ {child++}
        END {if(ok) printf "YouTube TV processes: main=%d children=%d\n",tv,child
             else print "YouTube TV processes: unknown"}'
    route_default() {
        { timeout -s KILL 1 ip "-$1" route show table all && echo '::complete'; } | awk '
            $1=="default" && $0 !~ / linkdown/ {present=1}
            $1=="::complete" {ok=1}
            END {print ok ? present+0 : "?"}'
    }
    printf 'Default routes v4/v6=%s/%s\n' "$(route_default 4)" "$(route_default 6)"
    # -v -S counters are either "-c n bytes" or "[n:bytes]". The packet
    # counts are for all traffic matching these rules, not a single client.
    tv_rules() {
        { timeout -s KILL 2 "$1" -t "$2" -v -S && echo '::complete'; } | awk -v label="$1/$2" -v table="$2" '
            function packets(key){return !seen[key] ? "-" : missing[key] ? "?" : sprintf("%.0f",total[key])}
            $1=="::complete" {ok=1}
            $1=="-A" || $2=="-A" {
                chain=target=proto=dest=port=side=queue=""; count=-1
                if ($1 ~ /^\[[0-9]+:[0-9]+\]$/) count=substr($1,2)+0
                for(i=1;i<NF;i++) {
                    if ($i=="-A") chain=$(i+1)
                    if ($i=="-j") target=$(i+1)
                    if ($i=="-p") proto=$(i+1)
                    if ($i=="--queue-num") queue=$(i+1)
                    if ($i=="--to-destination") dest=$(i+1)
                    if ($i=="-c" && $(i+1)~/^[0-9]+$/) count=$(i+1)+0
                    if ($i~/^--[ds]ports?$/) {port=$(i+1);side=substr($i,3,1)}
                }
                if (chain=="OUTPUT" && target=="ZAPRET_DNS_REDIRECT") dnsjump++
                if (chain=="POSTROUTING" && target=="ZAPRET_POST") post++
                if (chain=="PREROUTING" && target=="ZAPRET_PRE") pre++
                if(proto!="tcp" && proto!="udp") next
                if(table=="nat") {
                    if (chain!="ZAPRET_DNS_REDIRECT" || target!="DNAT" || dest!="127.0.0.1:5253" || side!="d" || port!="53") next
                } else {
                    if (target!="NFQUEUE" || queue!="200" || port!~/(^|,)443(,|$)/) next
                    if (!(chain=="ZAPRET_POST" && side=="d") && !(chain=="ZAPRET_PRE" && side=="s")) next
                }
                key=proto side; seen[key]=1
                if(count<0) missing[key]=1; else total[key]+=count
            }
            END {
                if(!ok) print label ": unavailable"
                else if(table=="nat") printf "DNS redirect: OUTPUT jumps=%d packets udp/tcp=%s/%s\n",dnsjump,packets("udpd"),packets("tcpd")
                else printf "%s: POST/PRE jumps=%d/%d packets out/in TCP443=%s/%s UDP443=%s/%s\n",label,post,pre,packets("tcpd"),packets("tcps"),packets("udpd"),packets("udps")
            }'
    }
    echo 'All clients, cumulative packets: - absent rule, ? unknown'
    tv_rules iptables nat
    tv_rules iptables mangle
    tv_rules ip6tables mangle
    exit 0
)

inspect() {
    phase module
    require_module
    update_in_progress && fail 'Идёт установка обновления. Дождитесь её завершения.'
    phase service
    svc="$(service_status)" || fail 'Не удалось прочитать процессы модуля за 5 с. Этап: состояние сервиса. Откройте журнал.'
    case "$svc" in running|degraded|stopped) ;; *) fail 'Не удалось определить состояние процессов модуля.' ;; esac
    if [ "$svc" = running ] && has_live_receipt; then
        load_name="$(live_choice)"
        [ -n "$load_name" ] && [ "$load_name" = "$(value "$MOD/config/current-strategy")" ] || svc=degraded
    fi
    phase catalog
    field VERSION "$(sed -n 's/^version=//p' "$MOD/module.prop" | tr -d '\r')"
    field VERSION_CODE "$(version_code "$MOD")"
    field CATALOG_ID "$(catalog_id)"
    field SERVICE "$svc"
    field SELECTED "$(value "$MOD/config/current-strategy")"
    if [ -f "$MOD/service.sh" ]; then field BOOT 1; else field BOOT 0; fi
    field FAST_START "$(fast_start_mode)"
    field TV_TCP "$(tv_tcp_state)"
    if grep -q '@@RESULT' "$CLI" && grep -q '@@TESTING' "$CLI"; then field COMPATIBLE 1; else field COMPATIBLE 0; fi
    catalog | sed 's/^/@@STRATEGY /'
}
# Read scalar metadata without launching cat and a subshell for each field.
# Preserve the legacy reader for multiline metadata. Missing files are empty;
# a last line without a newline still contains its value.
read_poll_value() {
    poll_value=; poll_extra=
    [ -f "$1" ] || return 0
    {
        IFS= read -r poll_value || :
        if IFS= read -r poll_extra || [ -n "$poll_extra" ]; then
            poll_value="$(value "$1")"
        fi
    } 2>/dev/null < "$1" || :
}
poll_field() { read_poll_value "$2"; field "$1" "$poll_value"; }
poll() {
    [ -f "$SESSION/id" ] || { field STATE idle; return; }
    poll_field ID "$SESSION/id"
    read_poll_value "$SESSION/state"; state=$poll_value
    case "$state" in starting|running|restoring|cancelling)
        if ! alive "$SESSION/owner"; then
            # The runner can publish its terminal state and exit during alive().
            read_poll_value "$SESSION/state"; state=$poll_value
            case "$state" in starting|running|restoring|cancelling) state=interrupted ;; esac
        fi ;;
    esac
    field STATE "$state"
    poll_field TOTAL "$SESSION/total"
    poll_field STARTED "$SESSION/started"
    poll_field PROFILE "$SESSION/profile"
    poll_field EXIT "$SESSION/exit"
    poll_field RESTORE "$SESSION/restore"
    if [ -f "$SESSION/cancel" ]; then field CANCEL_REQUESTED 1; else field CANCEL_REQUESTED 0; fi
    poll_field RESTORE_STEP "$SESSION/restore-step"
    poll_field ERROR "$SESSION/error"
    poll_field MODULE_VERSION "$SESSION/module-version"
    poll_field CATALOG_ID "$SESSION/catalog-id"
    if [ "$state" = completed ] && [ -f "$SESSION/families" ] && [ ! -L "$SESSION/families" ]; then
        grep -E '^@@FAMILY [1-9][0-9]{0,3} [A-Za-z0-9_.-]+$' "$SESSION/families" 2>/dev/null || :
    fi
    grep -E '^@@(RESULT|TESTING) ' "$SESSION/test.log" 2>/dev/null || true
    printf '@@LOGTAIL\n'
    tail -n 35 "$SESSION/test.log" 2>/dev/null
    tail -n 8 "$SESSION/recovery.log" 2>/dev/null
    return 0
}
read_state() {
    # One su invocation, with explicit section boundaries so logs cannot be
    # mistaken for module/test fields. No internet probes on this path.
    phase root
    phase update
    printf '@@SECTION UPDATE\n'
    update_status
    printf '\n@@SECTION MODULE\n'
    if [ "$1" = full ] && ! update_in_progress; then inspect; fi
    printf '@@SECTION TEST\n'
    phase results
    poll
    printf '\n@@SECTION END\n'
    phase complete
}
boot_diagnostics() {
    printf '\n=== boot-status ===\n'
    printf 'boot_id: %s\n' "$(boot_id)"
    printf 'uptime: '; cat /proc/uptime 2>/dev/null
    if command -v getprop >/dev/null 2>&1; then printf 'sys.boot_completed: %s\n' "$(getprop sys.boot_completed)"; fi
    printf 'module version: %s\n' "$(version_code "$MOD")"
    printf 'selected: %s\n' "$(value "$MOD/config/current-strategy")"
    if has_live_receipt; then
        printf 'live strategy: %s\n' "$(live_choice || printf 'unconfirmed')"
    fi
    printf 'fast start: %s\n' "$(fast_start_mode)"
    if [ -r "$MOD/.service/sv-network-wait.log" ]; then
        printf 'last network wait (match boot_id above): '; head -n 1 "$MOD/.service/sv-network-wait.log"
    fi
    for name in service.sh disable remove; do
        if [ -e "$MOD/$name" ]; then printf '%s: present\n' "$name"; else printf '%s: absent\n' "$name"; fi
    done
    printf 'process state: '; service_status || printf 'unavailable\n'
    # Keep only module-related roles, never arbitrary process command lines or
    # proxy credentials. This lets a report distinguish waiting startup from no
    # startup process without executing any Pocket script.
    timeout -s KILL 5 ps -A -o PID,ARGS 2>/dev/null | awk -v mod="$MOD" '
        $1 ~ /^[0-9]+$/ {
            for (i=2;i<=NF;i++) {
                if ($i == mod "/service.sh") print "boot script pid:", $1
                if ($i == mod "/system/bin/zapret" && ($(i+1) == "start" || $(i+1) == "restart"))
                    print "startup pid:", $1, "action:", $(i+1)
            }
        }'
    for file in "$MOD/.service/debug.log" "$MOD/config/debug.log"; do
        [ -f "$file" ] || continue
        printf '\n=== %s ===\n' "${file##*/}"
        tail -n 120 "$file" 2>/dev/null
    done
    return 0
}
launch_test() {
    require_module
    acquire
    idle_required
    grep -q '@@RESULT' "$CLI" && grep -q '@@TESTING' "$CLI" ||
        fail 'Эта версия Pocket не выдаёт прогресс для приложения. Обновите модуль sevcator (совместимость проверена с v71).'
    case "$1" in youtube|all) profile="$1" ;; *) fail 'Неизвестный профиль проверки.' ;; esac
    case "$2" in ''|*[!a-zA-Z0-9-]*) fail 'Некорректный идентификатор проверки.' ;; esac
    names="$(catalog)"
    [ -n "$names" ] || fail 'Каталог Pocket пуст. Переустановите модуль и перезагрузите приставку.'
    prepare_curl
    # Keep one recoverable session; the Android app also stores the last snapshot atomically.
    rm -rf "$SESSION.previous"
    [ ! -d "$SESSION" ] || mv "$SESSION" "$SESSION.previous"
    mkdir "$SESSION" || fail 'Не удалось создать сессию.'
    printf '%s\n' "$names" > "$SESSION/names"
    printf '%s\n' "$names" | wc -l | tr -d ' ' > "$SESSION/total"
    printf '%s\n' "$2" > "$SESSION/id"
    printf '%s\n' "$profile" > "$SESSION/profile"
    sed -n 's/^version=//p' "$MOD/module.prop" > "$SESSION/module-version"
    catalog_id > "$SESSION/catalog-id"
    date +%s > "$SESSION/started"
    cp "$0" "$BASE/runner.sh" || fail 'Не удалось подготовить фоновый запуск.'
    chmod 700 "$BASE/runner.sh"
    write_state starting
    nohup "$SHELL_BIN" "$BASE/runner.sh" run-test > "$SESSION/runner.log" 2>&1 < /dev/null &
    runner=$!
    identity "$runner" > "$SESSION/owner"
    sleep 1
    if ! alive "$SESSION/owner"; then
        case "$(value "$SESSION/state")" in
            completed|failed|cancelled) ;; # A fast terminal state is a real result.
            *) cat "$SESSION/runner.log" >&2; fail 'Фоновый процесс не запустился. Откройте журнал.' ;;
        esac
    fi
    field ID "$2"
}
stop_test_child() {
    alive "$SESSION/child" || return 0
    read -r cpid ctoken cboot < "$SESSION/child"
    # Interrupt the network children immediately as well as their shell. Check
    # both session and group leadership before signalling a negative PID.
    isolated_child() {
        alive "$SESSION/child" &&
            [ "$(sed 's/.*) //' "/proc/$cpid/stat" 2>/dev/null | awk '{print $3 " " $4}')" = "$cpid $cpid" ]
    }
    if isolated_child; then kill -TERM "-$cpid" 2>/dev/null || true
    elif alive "$SESSION/child"; then kill -TERM "$cpid" 2>/dev/null || true; fi
    n=0
    while alive "$SESSION/child" && [ "$n" -lt 4 ]; do sleep 1; n=$((n+1)); done
    if alive "$SESSION/child"; then
        if isolated_child; then kill -KILL "-$cpid" 2>/dev/null || true
        elif alive "$SESSION/child"; then kill -KILL "$cpid" 2>/dev/null || true; fi
    fi
}
# The tester may exit 0 with a truncated log. Require every requested strategy
# once, including explicit SKIP lines. Preserve names with spaces verbatim.
complete_results() {
    awk '
        NR == FNR { expected["s:" $0]=1; remaining++; next }
        /^@@RESULT / {
            sub(/\r$/, "")
            if ($0 !~ /^@@RESULT (OK|SKIP) [0-9]+ [0-9]+ [0-9]+ [0-9]+ [0-9]+ [0-9]+ .+$/) { bad=1; next }
            for (i=3; i<=8; i+=2) if ($i+0 > $(i+1)+0 || $(i+1)+0 > 100000) bad=1
            sub(/^@@RESULT (OK|SKIP) [0-9]+ [0-9]+ [0-9]+ [0-9]+ [0-9]+ [0-9]+ /, "")
            key="s:" $0
            if (!expected[key]) bad=1
            else { delete expected[key]; remaining--; seen++ }
        }
        END { exit (bad || !seen || remaining != 0) }
    ' "$SESSION/names" "$SESSION/test.log"
}
# Pinned v73 and v74 SV editions. Only the private
# per-session copy calls these helpers. The installed CLI stays untouched.
# SV_NET_HELPERS_BEGIN
# Shared by the native v74-sv2 CLI and the isolated app tester.
# A CDN index may refuse HEAD even when its files are accessible.
sv_http_ok() {
    case "$2" in
        [23][0-9][0-9]) return 0 ;;
        403|404) case "${1%/}" in
            https://i.ytimg.com|https://redirector.googlevideo.com|https://cdn.discordapp.com|https://gateway.discord.gg|https://updates.discord.com) return 0;;
        esac ;;
    esac
    return 1
}
sv_test_profile() {
    sv_interfaces=
    if [ -s "$INTERFACE_ONLY_FILE" ]; then
        sv_interfaces=$(tr ',\n' '  ' < "$INTERFACE_ONLY_FILE") || return 1
        case "$sv_interfaces" in *[!A-Za-z0-9_.\ -]*) return 1;; esac
    fi
    [ -n "$config" ] || return 1
    apply_wssize_profile
    if [ "$ZAPRET" != 2 ]; then
        config=$(printf '%s\n' "$config" | sed -e 's/ --dpi-desync-any-protocol=1 --dpi-desync-fake-quic=/ --dpi-desync-fake-quic=/g' -e 's/ --dpi-desync-fake-quic=/ --dpi-desync-any-protocol=1 --dpi-desync-fake-quic=/g') || return 1
    fi
    [ -n "$config" ]
}
sv_test_append() {
    sv_ifdir=-o; [ "$3" != "$CHAIN_ZAPRET_PRE" ] || sv_ifdir=-i
    case "$7" in
        *-*) sv_port="${7%-*}:${7#*-}" ;;
        *) sv_port="$7" ;;
    esac
    sv_saved_tool=$1; sv_chain=$3; sv_proto=$5; sv_side=$6
    shift 7
    if [ -z "$sv_interfaces" ]; then
        append_unique_rule "$sv_saved_tool" mangle "$sv_chain" -p "$sv_proto" "$sv_side" "$sv_port" "$@"
        return
    fi
    sv_add_rc=0
    for sv_iface in $sv_interfaces; do
        append_unique_rule "$sv_saved_tool" mangle "$sv_chain" -p "$sv_proto" "$sv_side" "$sv_port" "$sv_ifdir" "$sv_iface" "$@" || sv_add_rc=1
    done
    return "$sv_add_rc"
}
# Read only packet-filter state. Check both directions, chain jumps, TCP 443
# and queue number. A process, a matching rule count or a rule for another
# queue alone are insufficient evidence.
sv_rules_match() {
    LC_ALL=C awk -v pre="$CHAIN_ZAPRET_PRE" -v post="$CHAIN_ZAPRET_POST" '
        $1=="-A" && $2=="PREROUTING" && $3=="-j" && $4==pre && NF==4 {a++}
        $1=="-A" && $2=="POSTROUTING" && $3=="-j" && $4==post && NF==4 {b++}
        $1=="-A" && ($2==pre || $2==post) {
            queue=target=proto=port=side=""
            for(i=3;i<NF;i++) {
                if($i=="-p") proto=$(i+1)
                if($i=="-j") target=$(i+1)
                if($i=="--queue-num") queue=$(i+1)
                if($i~/^--[ds]ports?$/){side=substr($i,3,1);port=$(i+1)}
            }
            if(target=="NFQUEUE" && queue=="200" && proto=="tcp" && port~/(^|,)443(,|$)/) {
                if($2==pre && side=="s") x++
                if($2==post && side=="d") y++
            }
        }
        END {exit !(a==1 && b==1 && x>0 && y>0)}'
}
sv_rules_visible() (
    for family in iptables ip6tables; do
        if [ "$family" = ip6tables ] && [ "${HAS_IP6_NFQUEUE:-0}" != 1 ]; then continue; fi
        data=$("$family" $IPT_LOCK_WAIT -t mangle -S 2>/dev/null) || exit 1
        printf '%s\n' "$data" | sv_rules_match || exit 1
    done
)
sv_read_queue() {
    sv_peer=; sv_seq=; sv_drops=
    while read -r sv_q sv_client sv_pending sv_mode sv_len sv_kdrop sv_udrop sv_counter sv_rest; do
        [ "$sv_q" = 200 ] || continue
        case "$sv_client:$sv_kdrop:$sv_udrop:$sv_counter" in *[!0-9:]*|:*|*::*|*:|0:*) return 1;; esac
        sv_peer=$sv_client; sv_seq=$sv_counter; sv_drops="$sv_kdrop/$sv_udrop"; return 0
    done 2>/dev/null < /proc/net/netfilter/nfnetlink_queue
    return 1
}
# Some Android kernels hide procfs counters. On those kernels only, check
# packet counts on this module's outgoing TCP 443 rules. Never mask a
# visible missing queue, a peer change or a drop with this fallback.
sv_rule_count() (
    data=$(iptables $IPT_LOCK_WAIT -t mangle -v -S 2>/dev/null) || exit 1
    if [ "$HAS_IP6_NFQUEUE" = 1 ]; then
        v6=$(ip6tables $IPT_LOCK_WAIT -t mangle -v -S 2>/dev/null) || exit 1
        data="$data
$v6"
    fi
    printf '%s\n' "$data" | LC_ALL=C awk -v post="$CHAIN_ZAPRET_POST" '
        $1=="-A" || $2=="-A" {
            n=-1; c=p=t=q=d=""
            if ($1 ~ /^\[[0-9]+:[0-9]+\]$/) n=substr($1,2)+0
            for(i=1;i<NF;i++) {
                if ($i=="-A") c=$(i+1)
                if ($i=="-p") p=$(i+1)
                if ($i=="-j") t=$(i+1)
                if ($i=="--queue-num") q=$(i+1)
                if ($i~/^--dports?$/) d=$(i+1)
                if ($i=="-c" && $(i+1)~/^[0-9]+$/) n=$(i+1)
            }
            if (c==post && p=="tcp" && t=="NFQUEUE" && q=="200" && d~/(^|,)443(,|$)/ && n>=0) { ok++; sum+=n }
        }
        END {if(!ok) exit 1; printf "%.0f\n",sum}'
)
sv_baseline() {
    sv_source=queue
    if [ ! -r /proc/net/netfilter/nfnetlink_queue ]; then
        sv_source=rules
        sv_old_count=$(sv_rule_count)
        return
    fi
    sv_read_queue || return 1
    sv_old_peer=$sv_peer; sv_old_seq=$sv_seq; sv_old_drops=$sv_drops
}
sv_traffic() {
    if [ "$sv_source" = rules ]; then
        sv_count=$(sv_rule_count) && [ "$sv_count" -gt "$sv_old_count" ]
        return
    fi
    sv_read_queue && [ "$sv_peer" = "$sv_old_peer" ] && [ "$sv_drops" = "$sv_old_drops" ] && [ "$sv_seq" != "$sv_old_seq" ]
}
apply_wssize_profile() {
    [ "${ZAPRET:-1}" = "2" ] && return 0
    _wsfile="$MODPATH/list/ipset-wssize-user.txt"
    grep -qE '^[[:space:]]*[0-9a-fA-F]' "$_wsfile" 2>/dev/null || return 0
    config="--filter-tcp=80,443 --ipset=$_wsfile --wssize=1:6 --dpi-desync=multidisorder --dpi-desync-split-pos=1,midsld --dpi-desync-fooling=md5sig --dpi-desync-repeats=6 --new $config"
    echo "- wssize profile prepended for IPs in $(basename "$_wsfile")"
}

sv_net_clock() {
    sv_now=
    if [ -r /proc/uptime ]; then read -r sv_now sv_unused < /proc/uptime || sv_now=; fi
}
sv_net_live() {
    [ -n "$_nfqws_tick" ] && [ "$(sv_tick "$_nfqws_pid")" = "$_nfqws_tick" ] &&
        [ "/proc/$_nfqws_pid/exe" -ef "$_test_nfqws" ]
}
sv_net_read() {
    IFS= read -r sv_status < "$SV_NET_WORK/$sv_url_idx.$1" || return 1
    case "$sv_status" in OK@*|ERR@*|DNS@*|SSL@*|UNSUP@*) return 0;; *) return 1;; esac
}
sv_net_measure() {
    # Never overlap strategies. Each protocol uses the original _curl_probe,
    # including a fresh curl process, the certificate store and the full -m 8.
    # A missing worker is not a network failure. Drain the entire group and
    # reject an incomplete batch rather than counting it as a negative result.
    _probe_pids=
    sv_url_idx=0
    sv_jobs=0
    for sv_url in $TEST_TARGET_URLS; do
        sv_url_idx=$((sv_url_idx + 1))
        for sv_tls in http 12 13; do
            sv_arg=$sv_tls
            if [ "$sv_tls" = http ]; then sv_arg=; fi
            ( _curl_probe "$sv_url" "$sv_arg" && printf '\n' ) > "$SV_NET_WORK/$sv_url_idx.$sv_tls" &
            _probe_pids="$_probe_pids $!"
        done
    done
    sv_jobs_ok=1
    for sv_pid in $_probe_pids; do
        sv_jobs=$((sv_jobs + 1))
        wait "$sv_pid" || sv_jobs_ok=0
    done
    _probe_pids=
    [ "$sv_jobs_ok" = 1 ] && [ "$sv_url_idx" = "$SV_NET_HOSTS" ] &&
        [ "$sv_jobs" -eq $((SV_NET_HOSTS * 3)) ]
}
sv_net_collect() {
    sv_url_idx=$1
    sv_net_read http || return 1; _probe_http=$sv_status
    sv_net_read 12 || return 1; _probe_12=$sv_status
    sv_net_read 13 || return 1; _probe_13=$sv_status
}
# Pair sibling profiles before starting the engines. Adjacent runs have a
# separate engine and counters, and no score is copied between profiles.
sv_pair_order() {
    LC_ALL=C awk '
        NF { names[++n]=$0; have[$0]=1 }
        END {
            for(i=1;i<=n;i++) {
                k=names[i]; root=k; sub(/_z2$/,"",root)
                if(have[root] && have[root "_z2"]) {
                    if(!seen[root]++) {print root; print root "_z2"}
                } else print k
            }
        }'
}
sv_batch_stats() {
    sv_good=0; sv_link=0; sv_transient=0; sv_limited=0; sv_codes=
    sv_i=1
    while [ "$sv_i" -le "$SV_NET_HOSTS" ]; do
        sv_net_collect "$sv_i" || return 1
        for sv_one in "$_probe_http" "$_probe_12" "$_probe_13"; do
            case "$sv_one" in OK@*) sv_good=$((sv_good+1));; esac
            case "$sv_one" in
                *@429) sv_limited=1 ;;
                ERR@5??) sv_transient=1 ;;
            esac
            sv_code=${sv_one#*@}
            case "$sv_code" in
                [1-5][0-9][0-9]) sv_link=$((sv_link+1));;
                *) sv_code=-;;
            esac
            sv_codes="$sv_codes $sv_code"
        done
        sv_i=$((sv_i+1))
    done
    sv_total=$((SV_NET_HOSTS*3))
    printf 'SV_HTTP link=%s/%s score=%s/%s source=%s codes:%s\n' "$sv_link" "$sv_total" "$sv_good" "$sv_total" "$sv_source" "$sv_codes"
}
sv_repeat_needed() {
    [ "$sv_limited" = 0 ] && { [ "$sv_good" = 0 ] ||
        [ "$sv_good" = "$((sv_total-1))" ] || [ "$sv_transient" = 1 ]; }
}
sv_verified_measure() {
    sv_attempt=1
    while :; do
        sv_net_live || return 2
        if [ -n "$sv_scope" ] && sv_rules_visible && sv_baseline; then
            sv_net_measure && sv_batch_stats || return 1
            sv_net_live || return 2
            if sv_traffic && sv_rules_visible; then
                if [ "$sv_attempt" = 2 ] || ! sv_repeat_needed; then return 0; fi
                echo "SV_RETRY response $sv_good/$sv_total"
                sv_attempt=2
                continue
            fi
        fi
        if [ "$sv_attempt" = 2 ]; then return 2; fi
        echo 'SV_RETRY rules or queue'
        sv_attempt=2
        sv_net_clear
        ensure_zapret_firewall_base 2>/dev/null
        sv_net_setup
    done
}
sv_unmeasured() {
    if [ -n "$_nfqws_pid" ]; then
        sv_net_term "$_nfqws_pid" "$_nfqws_tick" engine || return 1
    fi
    _nfqws_pid=; _nfqws_tick=
    sv_net_clear
    echo "! SV: unconfirmed network path"
    echo "@@RESULT SKIP 0 0 0 0 0 0 $strategy_name"
}
sv_net_invalid() {
    echo "! SV: incomplete network measurement"
    cleanup_test_runtime
}
# Preserve the stock grace periods and PID checks. A process already gone
# after TERM need not spend a full second in the first polling interval.
sv_net_term() (
    p=$1; t=$2; r=engine
    [ -n "$t" ] || exit 1
    if [ "$(sv_role "$p" "$r")" != "$t" ]; then
        [ "$(sv_tick "$p")" != "$t" ]; exit $?
    fi
    sv_signal TERM "$r:$p:$t"
    for interval in 0.1 0.2 0.3 0.4 1 1; do
        [ "$(sv_tick "$p")" = "$t" ] || exit 0
        sleep "$interval" || { sv_term_child "$p" "$t" "$r"; exit $?; }
    done
    sv_signal KILL "$r:$p:$t"
    for n in 1 2; do [ "$(sv_tick "$p")" = "$t" ] || exit 0; sleep 1; done
    [ "$(sv_tick "$p")" != "$t" ]
)
# Reuse only an identical, fully installed setup. No response, process or
# measured time crosses a strategy boundary. Never export table contents.
sv_net_table() (
    rules=$("$1" $IPT_LOCK_WAIT -t mangle -S 2>/dev/null) || exit 1
    [ -n "$rules" ] || exit 1
    printf '%s\n' "$rules" | LC_ALL=C awk -v pre="$CHAIN_ZAPRET_PRE" -v post="$CHAIN_ZAPRET_POST" -v want="$2" '
        $1=="-A" && $2=="PREROUTING" && !seenpre++ { if ($3=="-j" && $4==pre && NF==4) a=1 }
        $1=="-A" && $2=="POSTROUTING" && !seenpost++ { if ($3=="-j" && $4==post && NF==4) b=1 }
        $1=="-A" && $2==pre { x++ }
        $1=="-A" && $2==post { y++ }
        END { exit !(a && b && x==want && y==want) }
    ' || exit 1
    printf '%s\n' "$rules"
)
sv_net_tables() (
    set -f; count=0
    for port in $_tcp_ports $_udp_ports; do
        case "$sv_scope:$port" in single:*-*) continue;; esac
        count=$((count+1))
    done
    [ "$count" -gt 0 ] || exit 1
    if [ -n "$sv_interfaces" ]; then
        set -- $sv_interfaces
        count=$((count*$#))
    fi
    sv_net_table iptables "$count" || exit 1
    if [ "$HAS_IP6_NFQUEUE" = 1 ]; then
        sv_net_table ip6tables "$count" || exit 1
    elif command -v ip6tables >/dev/null 2>&1; then
        sv_net_table ip6tables 0 || exit 1
    fi
)
sv_net_clear() {
    sv_plan_saved=; sv_tables_saved=; sv_scope=
    cleanup_zapret_firewall 2>/dev/null
}
# The stock command passes its port as argument 7. Some builds reject both
# ranges. Only a wholly successful group may be reused. Issue every rejected
# range command again on every trial, in order, and rebuild if support changes.
sv_net_append() {
    case "$7" in
        *-*) if sv_test_append "$@"; then sv_single_only=0; else sv_all_added=0; fi ;;
        *) [ "$sv_retry" = 1 ] || sv_test_append "$@" || { sv_all_added=0; sv_single_only=0; } ;;
    esac
}
sv_net_verified() {
    [ "$sv_plan" = "$sv_plan_saved" ] && sv_current=$(sv_net_tables) &&
        [ -n "$sv_current" ] && [ "$sv_current" = "$sv_tables_saved" ] || return 1
    if [ "$sv_scope" = single ]; then
        sv_retry=1; sv_single_only=1
        sv_install_layout
        sv_retry=0
        [ "$sv_single_only" = 1 ] || return 1
    fi
}
sv_net_setup() {
    sv_plan="$sv_interfaces|$_tcp_ports|$_udp_ports|$HAS_IP6_NFQUEUE|$_iCBo|$_iCBr|$_i6CBo|$_i6CBr|$_iMark|$_i6Mark"
    sv_reused=0
    if [ -n "$sv_plan_saved" ]; then
        if sv_net_verified; then
            sv_reused=1
            return 0
        fi
        sv_net_clear
        ensure_zapret_firewall_base 2>/dev/null
    fi
    sv_retry=0; sv_all_added=1; sv_single_only=1; sv_scope=
    sv_install_layout
    if [ "$sv_all_added" = 1 ]; then sv_scope=all
    elif [ "$sv_single_only" = 1 ]; then sv_scope=single
    fi
    if [ -n "$sv_scope" ] && sv_tables_saved=$(sv_net_tables) && [ -n "$sv_tables_saved" ]; then
        sv_plan_saved=$sv_plan
    else
        sv_plan_saved=; sv_tables_saved=
    fi
}
# SV_NET_HELPERS_END

# The app owns the full stop after a successful private run. Only pass
# teardown to our live parent, after the last engine and all probes exited.
# SV_HANDOFF_BEGIN
sv_net_handoff() (
    [ "$sv_measured" = 1 ] && [ "$TEST_RESTORE_STACK" = 0 ] &&
        [ -z "$_probe_pids$_nfqws_pid$_nfqws_tick" ] &&
        [ -n "$SV_NET_OWNER" ] && [ -n "$SV_NET_TICK" ] || exit 1
    IFS= read -r line < "/proc/$$/stat" || exit 1
    unset IFS; set -f; set -- ${line##*) }
    [ "$2" = "$SV_NET_OWNER" ] && [ "$(sv_tick "$2")" = "$SV_NET_TICK" ] || exit 1
    [ -z "$RESULT_FILE" ] || rm -f "$RESULT_FILE" || exit 1
    : > "$SV_NET_WORK/handoff"
)
# SV_HANDOFF_END

# The line ranges below refer only to the pinned source. Also check the
# generated hash and shell syntax before we stop the user's service.
network_runner_hash=e47a0e23e908532db86cfb9752873cd6f0f4e30d3bca3e3f4d157e5fcedd6a2c
sv_pins() {
    case "$(version_code "$MOD"):$(sed -n 's/^version=//p' "$MOD/module.prop")" in
        73:v73-sv1|74:v74-sv1)
            sv_cli=$trial_cli
            sv_proc=efd7a4c45a3cd06763e3c4aa04a92d4798b7f74dce83cb7166a3bcb7bf227280
            sv_live=73388f6bfa594f560c6740bb7c6ef9d7773d890bf947edb5b56006f5704aac47
            sv_net_pin=$network_runner_hash
            sv_restart_pin=$restart_runner_hash ;;
        74:v74-sv2)
            sv_cli=81c25674416cfef46c7b8459ab23702c2bc08e61276f56aef8de5bc52dca4f98
            sv_proc=d953dd1dca605e8e6ee1ee38e823482121dfe72911b2cf755539c39287a1d7fe
            sv_live=9f8bbe8f417372384d03b496b58d2251f57c494a1cb24ff74194fd5683b8b4c4
            sv_net_pin=5784450c850cc42cafafbd9ae15ab44f0ac2e61630250c309486225073edac4d
            sv_restart_pin=f3572a05825298c9a879b4b3cc3172f795da54b20fc11fc67235a631d07dcd1c ;;
        *) return 1 ;;
    esac
}
prepare_network_runner() (
    sv_pins || exit 1
    [ ! -L "$CLI" ] && [ ! -L "$MOD/sv-process.sh" ] &&
        [ "$(file_hash "$CLI")" = "$sv_cli" ] && [ "$(fast_start_mode)" != unsupported ] &&
        [ "$(file_hash "$MOD/sv-process.sh")" = "$sv_proc" ] || exit 1
    LC_ALL=C awk '
        NR==FNR {
            if ($0=="# SV_NET_HELPERS_BEGIN" || $0=="# SV_HANDOFF_BEGIN") copy=1
            if ($0=="# SV_NET_HELPERS_END" || $0=="# SV_HANDOFF_END") copy=0
            if (copy) helpers=helpers $0 "\n"
            next
        }
        # The success/detail text is printed only in debug mode. Always
        # classify the unmodified curl response, including unsupported TLS.
        FNR==880 { print "    [ \"$_cp_exit\" -lt 126 ] || return 1"
                   print "    if [ \"$TEST_DEBUG\" = 1 ]; then"; print; print "    else case \"$_cp_out\" in [0-9][0-9][0-9]) _cp_detail=$_cp_out;; *) _cp_detail=;; esac; fi"; next }
        FNR==908 { print "    if [ \"$_cp_exit\" -eq 0 ] && sv_http_ok \"$_cp_url\" \"$_cp_out\"; then"; next }
        FNR==1167 { print "    strategies=$(printf \"%s\\n\" \"$strategies\" | sv_pair_order) || { sv_net_invalid; return 1; }" }
        FNR==1181 { print "        . \"$strategy_file\" 2>/dev/null && sv_test_profile || config=\"\""; next }
        FNR>=1182 && FNR<=1184 { next }
        FNR==1307 { next }
        FNR==915 { printf "%s", helpers; print; print "    sv_measured=0; sv_plan_saved=; sv_tables_saved="; next }
        FNR>=1004 && FNR<=1059 { next } # unrelated third-party diagnostics
        FNR>=1172 && FNR<=1175 { next }
        FNR==1176 { print "        sv_net_clock; sv_begin=$sv_now" }
        FNR==1226 { print "        [ -n \"$sv_plan_saved\" ] || ensure_zapret_firewall_base 2>/dev/null"; next }
        FNR==1256 { print "        sv_install_layout() {" }
        FNR>=1256 && FNR<=1278 { sub(/(append_unique_rule|sv_test_append) /,"sv_net_append "); print; next }
        FNR==1279 { print "        }"; print "        sv_net_setup" }
        FNR==1296 { print "            sv_net_clear"; next }
        FNR==1308 {
            print "        sv_net_clock; sv_begin_http=$sv_now"
            print "        sv_verified_measure"
            print "        case $? in"
            print "            0) : ;;"
            print "            2) sv_unmeasured || { sv_net_invalid; return 1; }; continue ;;"
            print "            *) sv_net_invalid; return 1 ;;"
            print "        esac"
            print "        sv_net_clock; sv_end_http=$sv_now"
        }
        FNR>=1308 && FNR<=1416 { next }
        FNR==1422 { print "            sv_net_collect \"$_url_idx\" || { sv_net_invalid; return 1; }" }
        FNR>=1422 && FNR<=1428 { next }
        FNR==1472 { print "        [ $((st_ok + st_err + st_unsup)) -eq $((SV_NET_HOSTS * 3)) ] || { sv_net_invalid; return 1; }"; next }
        FNR>=1473 && FNR<=1515 { next }
        FNR==1516 { sub(/sv_term_child /,"sv_net_term "); print; next }
        FNR==1518 { print "        [ -n \"$sv_plan_saved\" ] || sv_net_clear"; next }
        FNR==1520 {
            print "        sv_net_clock"
            print "        printf \"%s %s %s %s %s\\n\" \"$sv_begin\" \"$sv_begin_http\" \"$sv_end_http\" \"$sv_now\" \"$sv_reused\" >> \"$SV_NET_WORK/times\""
            print "        sv_measured=1"
        }
        FNR>=1520 && FNR<=1523 { next }
        FNR>=1527 && FNR<=1529 { next }
        FNR>=1534 && FNR<=1573 { next } # SV Pocket ranks the @@RESULT rows
        FNR==1574 { print "    sv_net_handoff || cleanup_test_runtime || return 1"; next }
        FNR==1577 { print "    [ \"${sv_measured:-0}\" = 1 ]"; next }
        FNR>=1578 && FNR<=1599 { next }
        { print }
    ' "$0" "$CLI" > "$1" || exit 1
    [ "$(file_hash "$1")" = "$sv_net_pin" ] && "$SHELL_BIN" -n "$1"
)

network_summary() {
    LC_ALL=C awk '
        /^SV_RETRY / {tries++}
        /^! SV: unconfirmed network path/ {invalid++}
        /^@@RESULT OK / && NF==9 && $9~/^[A-Za-z0-9._-]+$/ {
            ok[$9]=$3+$5+$7; total[$9]=$4+$6+$8
        }
        END {
            printf "Повторно проверено %d · без подтверждения правил или очереди %d\n",tries,invalid
            for (k in total) {
                v=k "_z2"
                if (total[k]>0 && v in total && total[v]==total[k] && ((ok[v]==0 && ok[k]==total[k]) || (ok[k]==0 && ok[v]==total[k])))
                    printf "Расхождение %s %d/%d · %s %d/%d\n",k,ok[k],total[k],v,ok[v],total[v]
            }
        }' "$SESSION/test.log" >> "$SESSION/network.log"
    [ -s "$SV_NET_WORK/times" ] || return 0
    LC_ALL=C awk '
        NF==5 && $1<= $2 && $2 <= $3 && $3 <= $4 { n++; reused+=$5; prep+=$2-$1; probes+=$3-$2; close_time+=$4-$3 }
        END { if (n) printf "Замерено стратегий %d · подготовка %.1f с · HTTP/TLS %.1f с · завершение %.1f с\n", n,prep,probes,close_time
              if (n) printf "Без повторной настройки сети %d из %d · каждый замер с новым процессом\n",reused,n }
    ' "$SV_NET_WORK/times" >> "$SESSION/network.log"
}

run_test() {
    identity "$$" > "$SESSION/owner"
    trap 'touch "$SESSION/cancel"' INT TERM
    if ! before="$(service_status 2> "$SESSION/recovery.log")"; then
        printf 'Не удалось прочитать состояние сервиса. Обход не изменён.\n' > "$SESSION/error"
        write_state failed
        return 1
    fi
    printf '%s\n' "$before" > "$SESSION/before"
    printf 'SV Pocket: подготовка. Предыдущее состояние: %s\n' "$before" > "$SESSION/test.log"
    cat "$BASE/preflight.log" >> "$SESSION/test.log" 2>/dev/null
    # Own restoration here, so cancellation uses the same cleanup path as completion.
    result=1
    prepared=0
    test_cli=$CLI
    SV_NET_WORK=
    SV_NET_OWNER=; SV_NET_TICK=
    export SV_NET_OWNER SV_NET_TICK
    if [ "$(value "$SESSION/profile")" = youtube ]; then
        set -- https://www.youtube.com https://youtu.be https://i.ytimg.com https://redirector.googlevideo.com
        SV_NET_HOSTS=4
    else
        set --
        SV_NET_HOSTS=9
    fi
    if SV_NET_WORK=$(mktemp -d "$SESSION/.net.XXXXXX") && prepare_network_runner "$SV_NET_WORK/test.sh"; then
        export SV_NET_WORK SV_NET_HOSTS
        test_cli="$SV_NET_WORK/test.sh"
        # Verify the bounded shutdown path before allowing single-owner
        # teardown. Older/unknown modules keep their own cleanup as well.
        if prepare_restart_runner "$SV_NET_WORK/stop.sh"; then
            SV_NET_OWNER=$$; SV_NET_TICK=$(start_token "$$")
        fi
        echo "Сеть · параллельная проверка · адресов $SV_NET_HOSTS · 3 протокола · 8 с на запрос" > "$SESSION/network.log"
    else
        echo "Сеть · штатная проверка Pocket" > "$SESSION/network.log"
    fi
    if "$SHELL_BIN" "$CLI" stop >> "$SESSION/test.log" 2>&1 && [ "$(service_status)" = stopped ]; then
        prepared=1
    else
        printf 'Не удалось остановить обход перед проверкой. Сетевой тест не запущен.\n' > "$SESSION/error"
    fi
    close_timeout=0
    if [ "$prepared" = 1 ] && [ ! -f "$SESSION/cancel" ]; then
        write_state running
        export ZAPRET_TEST_STRATEGIES="$SESSION/names"
        setsid "$SHELL_BIN" "$test_cli" test "$@" >> "$SESSION/test.log" 2>&1 < /dev/null &
        child=$!
        identity "$child" > "$SESSION/child"
        closing=; next_check=5
        while alive "$SESSION/child"; do
            if [ -f "$SESSION/cancel" ]; then
                write_state cancelling
                stop_test_child
                break
            fi
            # A legacy tester can ignore TERM in its own DNS cleanup. Its
            # clock starts only AFTER explicit teardown and a full receipt.
            # An interrupted legacy exit is never converted into success.
            if [ -n "$closing" ]; then
                if sv_elapsed "$closing" 30; then
                    close_timeout=1
                    printf 'Превышено время завершения временного DNS после последнего замера.\n' >> "$SESSION/network.log"
                    stop_test_child
                    break
                fi
            elif [ "$next_check" -eq 0 ]; then
                next_check=5
                if grep -q '^- Stopping DNSCrypt started for test' "$SESSION/test.log" && complete_results; then
                    read -r closing unused < /proc/uptime || closing=
                fi
            else next_check=$((next_check-1)); fi
            sleep 1
        done
        wait "$child"
        result=$?
        if [ "$close_timeout" = 1 ]; then result=124; fi
    fi
    write_state restoring
    case "$SV_NET_WORK" in
        "$SESSION"/.net.??????)
            if [ -f "$SV_NET_WORK/handoff" ]; then
                echo 'Сетевые замеры завершены. Остановка временной службы передана SV Pocket.' >> "$SESSION/network.log"
            fi
            network_summary; rm -rf "$SV_NET_WORK" ;;
    esac
    printf 'cleanup\n' > "$SESSION/restore-step"
    printf 'SV Pocket: восстановление сервиса…\n' > "$SESSION/recovery.log"
    restore=ok
    if [ "$prepared" = 1 ]; then
        # On v74-sv1/sv2 use the same verified stop worker as the video
        # recovery path. It bounds shutdown separately from the probes.
        if ! video_trial_start stop recover >> "$SESSION/recovery.log" 2>&1 ||
           [ "$(service_status)" != stopped ]; then
            restore=failed
            echo 'Остановка временной службы не подтверждена.' >> "$SESSION/recovery.log"
        fi
    fi
    if [ "$restore" = ok ]; then
        case "$before" in
            running|degraded)
                printf 'start\n' > "$SESSION/restore-step"
                if [ "$prepared" = 1 ] || [ "$(service_status)" != running ]; then
                    "$SHELL_BIN" "$CLI" start >> "$SESSION/recovery.log" 2>&1 || restore=failed
                fi
                [ "$(service_status)" = running ] || restore=failed ;;
            stopped) [ "$(service_status)" = stopped ] || restore=failed ;;
        esac
    fi
    printf '%s\n' "$restore" > "$SESSION/restore"
    printf '%s\n' "$result" > "$SESSION/exit"
    if [ "$restore" != failed ] && [ ! -f "$SESSION/cancel" ] && [ "$result" = 0 ] &&
       [ "$(catalog_id)" != "$(value "$SESSION/catalog-id")" ]; then
        printf 'За время проверки изменились списки или режим сети. Для автовыбора повторите подбор.\n' > "$SESSION/error"
        write_state failed
        return
    fi
    if [ "$restore" = failed ]; then
        printf 'Не удалось подтвердить восстановление обхода. Проверьте состояние в разделе «Диагностика».\n' > "$SESSION/error"
        write_state failed
    elif [ -f "$SESSION/cancel" ]; then write_state cancelled
    elif [ "$prepared" != 1 ]; then write_state failed
    elif [ "$result" -eq 0 ] && complete_results; then
        # A missing or partial optional hint must never invalidate a network score.
        if [ "$(value "$SESSION/profile")" = youtube ] && tv_profile_groups > "$SESSION/families.tmp" &&
           grep -qx '@@PROFILE_END ok' "$SESSION/families.tmp"; then
            sed -n 's/^@@PROFILE /@@FAMILY /p' "$SESSION/families.tmp" > "$SESSION/families"
        fi
        rm -f "$SESSION/families.tmp"
        write_state completed
    else
        if [ "$close_timeout" = 1 ]; then
            printf 'Модуль не завершил остановку временного DNS. Настройки возвращены.\n' > "$SESSION/error"
        elif grep -q '^! SV: incomplete network measurement' "$SESSION/test.log"; then
            printf 'Не удалось надёжно измерить одну из стратегий. Неполные результаты не участвуют в автовыборе.\n' > "$SESSION/error"
        elif grep -q '^! SV: unconfirmed network path' "$SESSION/test.log"; then
            printf 'Не удалось подтвердить работу модуля во время проверки. Оценки сети не выставлены.\n' > "$SESSION/error"
        elif grep -q 'curl not found or not functional' "$SESSION/test.log"; then
            printf 'Не удалось запустить curl для сетевых проверок.\n' > "$SESSION/error"
        elif [ "$result" -eq 0 ]; then
            printf 'Неполные или некорректные результаты. Сохранили доступные данные. Повторите подбор.\n' > "$SESSION/error"
        else
            printf 'Тестер Pocket завершился с кодом %s. Подробности в журнале.\n' "$result" > "$SESSION/error"
        fi
        write_state failed
    fi
}

# A video trial changes the live service, not the strategy selected for the next boot.
# Pocket 71–74 reads the selection when it starts; "strategy" alone does not restart it.
# Run these helpers only in a verified, private copy of v74 SV restart
# command. No script is installed or sourced when reading service status.
# SV_RESTART_BEGIN
sv_mark_restart() {
    if [ -r /proc/uptime ] && read -r sv_when sv_ignore < /proc/uptime; then
        printf '%s\n' "$sv_when" >> "$SV_RESTART_DIR/clock"
    fi
    return 0
}

# Run the pinned module's own discovery and identity checks. One subshell
# per role; avoid the cat | awk | while pipeline, including on an empty scan.
# A discovery or I/O error falls back to the original scanner.
sv_scan_role() {
    case "$1" in
        runner) sf=$ZAPRET_PID_FILE ;;
        resolver) sf=$DNSCRYPT_SUP_PID_FILE ;;
        engine) sf=$NFQWS_PID_FILE ;;
        dns) sf=$DNSCRYPT_PID_FILE ;;
        *) return 1 ;;
    esac
    candidates="$SV_RESTART_DIR/$1.pids"
    : > "$candidates" || return 1
    if [ -e "$sf" ]; then
        [ -f "$sf" ] && [ ! -L "$sf" ] || return 1
        cat "$sf" >> "$candidates" && printf '\n' >> "$candidates" || return 1
    fi
    sv_named "$1" >> "$candidates" || [ "$?" = 1 ] || return 1
    seen=' '
    while IFS= read -r p; do
        case "$p" in ''|*[!0-9]*) continue ;; esac
        case "$seen" in *" $p "*) continue ;; esac
        seen="$seen$p "
        tick=$(sv_role "$p" "$1") || continue
        printf '%s:%s:%s\n' "$1" "$p" "$tick" || return 1
    done < "$candidates" || return 1
    return 0
}

sv_search_roles() (
    phase=$1; shift
    jobs=
    for role in "$@"; do
        sv_scan_role "$role" > "$SV_RESTART_DIR/$role" &
        jobs="$jobs $!"
    done
    ok=1; count=0
    for job in $jobs; do
        wait "$job" || ok=0
        count=$((count+1))
    done
    [ "$ok" = 1 ] && [ "$count" = "$#" ] || exit 1
    for role in "$@"; do
        case "$phase" in
            scan) while IFS= read -r item; do printf '%s\n' "$item"; done < "$SV_RESTART_DIR/$role" || exit 1 ;;
            vacant) [ ! -s "$SV_RESTART_DIR/$role" ] || exit 1 ;;
            *) exit 1 ;;
        esac
    done
)
sv_snapshot() {
    if [ "$1" != all ]; then sv_serial_snapshot "$1"; return; fi
    sv_search_roles scan runner resolver engine dns || sv_serial_snapshot all
}

# Preserve parent-before-worker ordering. Only sv_signal in sv-process.sh
# revalidates the full identity and sends a signal. All jobs must finish
# before grace starts. Keep abnormal large snapshots on the serial path.
sv_request_stop() {
    if [ "$#" -gt 8 ]; then
        for st_item in "$@"; do sv_signal TERM "$st_item"; done
        return
    fi
    for st_group in supervisors workers; do
        st_jobs=
        for st_item in "$@"; do
            case "$st_group:$st_item" in
                supervisors:runner:*|supervisors:resolver:*|workers:engine:*|workers:dns:*)
                    sv_signal TERM "$st_item" &
                    st_jobs="$st_jobs $!" ;;
            esac
        done
        for st_job in $st_jobs; do wait "$st_job" || :; done
    done
}

# Passive polling only. An unreadable stat is inconclusive, never proof of
# exit. An unchanged birth tick keeps waiting even across exec. Before KILL
# or removing state the pinned drain still performs complete fresh scans.
sv_still_here() {
    st_pid=${1#*:}; st_pid=${st_pid%:*}; st_birth=${1##*:}
    case "$st_pid" in ''|*[!0-9]*) return 0 ;; esac
    [ -d "/proc/$st_pid" ] || return 1
    IFS= read -r st_line < "/proc/$st_pid/stat" 2>/dev/null || return 0
    set -- ${st_line##*) }
    [ "$#" -ge 20 ] || return 0
    case "$1" in Z|X|x) return 1 ;; esac
    [ "${20}" = "$st_birth" ]
}
# Require the full grace period on platforms with unimplemented or rounded
# fractional sleeps. Linux exposes uptime in hundredths of a second.
sv_elapsed() {
    read -r sv_now sv_rest < /proc/uptime || return 1
    case "$sv_now:$1" in
        *[!0-9.:]*|*.*.*:*|*:*.*.*) return 1 ;;
        *.[0-9][0-9]:*.[0-9][0-9]) : ;;
        *) return 1 ;;
    esac
    sv_seconds=$(( ${sv_now%%.*} - ${1%%.*} ))
    [ "$sv_seconds" -gt "$2" ] || {
        [ "$sv_seconds" = "$2" ] && [ "1${sv_now#*.}" -ge "1${1#*.}" ]
    }
}
# Run *only* the previous service's shutdown in a private session. The
# control shell, new services and real module processes never join it.
# Do not leave a sleep holding su's pipes or wait for it on the fast path.
sv_stop_leader() {
    sp_pid=$1; sp_expected=$2
    case "$sp_pid" in ''|*[!0-9]*|0|1) return 1 ;; esac
    IFS= read -r sp_stat < "/proc/$sp_pid/stat" || return 1
    set -- ${sp_stat##*) }
    [ "$#" -ge 20 ] && [ "$3" = "$sp_pid" ] && [ "$4" = "$sp_pid" ] &&
        [ "$1" != Z ] && [ -n "${20}" ] && [ "${20}" = "${sp_expected:-${20}}" ] || return 1
    sp_tick=${20}
}
sv_stop_watch() {
    sw_pid=$1; sw_tick=$2; sw_start=$3
    # Require our own membership too. The group number cannot be reused
    # while we are still in it, even if the worker exits during this check.
    while sleep 3; do
        [ -d "$sw_dir" ] && [ ! -f "$sw_dir/done" ] || return 0
        sv_stop_leader "$sw_pid" "$sw_tick" || return 0
        sv_elapsed "$sw_start" 60 || continue
        IFS= read -r sw_stat < /proc/self/stat || return 1
        set -- ${sw_stat##*) }
        [ "$3" = "$sw_pid" ] && [ "$4" = "$sw_pid" ] || return 1
        sv_stop_leader "$sw_pid" "$sw_tick" && [ ! -f "$sw_dir/done" ] || return 0
        : > "$sw_dir/expired" || return 1
        kill -KILL "-$sw_pid"
        return 1
    done
}
sv_stop_worker() {
    case "$1" in first|serial) ;; *) return 1 ;; esac
    sw_dir="$SV_RESTART_DIR/$1"
    sv_stop_leader "$$" "" && read -r sw_start sw_rest < /proc/uptime || return 1
    printf '%s\n' "$$" > "$sw_dir/leader" || return 1
    if [ "$1" = serial ]; then
        sv_snapshot() { sv_serial_snapshot "$1"; }
        sv_request_stop() { for st_item in "$@"; do sv_signal TERM "$st_item"; done; }
    fi
    # Redirect the whole subshell permanently. A temporary redirection
    # on a shell function keeps a saved copy of the output pipe until EOF.
    sw_owner=$$
    ( exec </dev/null >/dev/null 2>&1; sv_stop_watch "$sw_owner" "$sp_tick" "$sw_start" ) &
    stop_module_service || return 1
    if [ -n "$sv_d" ]; then
        printf '%s %s %s %s\n' "$sv_a" "$sv_b" "$sv_c" "$sv_d" > "$SV_RESTART_DIR/stop" || :
    fi
    : > "$sw_dir/done"
}
sv_stop_group_live() {
    # After an expiry, wait for the private group to drain under the
    # original action lock. Android may still be reaping defunct tasks.
    for sg_proc in /proc/[0-9]*/stat; do
        IFS= read -r sg_line < "$sg_proc" 2>/dev/null || continue
        set -- ${sg_line##*) }
        [ "$3" = "$sg_id" ] && [ "$4" = "$sg_id" ] && [ "$1" != Z ] && [ "$1" != X ] && return 0
    done
    return 1
}
sv_guarded_stop() {
    if [ -z "$SV_STOP_SHELL" ] || ! command -v setsid >/dev/null 2>&1; then
        stop_module_service || return 1
        if [ -n "$sv_d" ]; then
            printf '%s %s %s %s\n' "$sv_a" "$sv_b" "$sv_c" "$sv_d" > "$SV_RESTART_DIR/stop" || :
        fi
        return 0
    fi
    : > "$SV_RESTART_DIR/stopping" || return 1
    for sg_attempt in first serial; do
        sg_dir="$SV_RESTART_DIR/$sg_attempt"
        mkdir "$sg_dir" || return 1
        if setsid "$SV_STOP_SHELL" "$0" sv-stop-worker "$sg_attempt" </dev/null &&
           [ -f "$sg_dir/done" ] && [ ! -f "$sg_dir/expired" ]; then
            if [ "$sg_attempt" = serial ]; then
                [ ! -e "$MODPATH/disable" ] && [ ! -e "$MODPATH/remove" ] &&
                    [ ! -L "$CURRENT_STRATEGY_FILE" ] && [ -f "$CURRENT_STRATEGY_FILE" ] &&
                    [ "$(cat "$CURRENT_STRATEGY_FILE")" = "$SV_STOP_TARGET" ] || return 1
            fi
            rm -f "$SV_RESTART_DIR/stopping" || return 1
            return 0
        fi
        [ -s "$sg_dir/leader" ] && read -r sg_id < "$sg_dir/leader" || return 1
        case "$sg_id" in ''|*[!0-9]*|0|1) return 1 ;; esac
        while sv_stop_group_live; do sleep 1 || return 1; done
        # A single fresh serial pass only for an interrupted process scan.
        # Never retry a failed rollback, selection, start or readiness check.
        [ "$sg_attempt" = first ] && [ -f "$sg_dir/expired" ] &&
            read -r sg_phase < "$sg_dir/phase" && [ "$sg_phase" = processes ] &&
            [ ! -e "$MODPATH/disable" ] && [ ! -e "$MODPATH/remove" ] &&
            [ -n "$SV_STOP_TARGET" ] && [ -f "$CURRENT_STRATEGY_FILE" ] &&
            [ ! -L "$CURRENT_STRATEGY_FILE" ] && [ "$(cat "$CURRENT_STRATEGY_FILE")" = "$SV_STOP_TARGET" ] || return 1
    done
    return 1
}

sv_poll_stop() (
    set -f
    # Keep the five-second grace even on shells that round sleeps to zero.
    read -r st_start st_rest < /proc/uptime || exit 1
    for st_second in 1 2 3 4 5; do
        for st_part in 1 2 3 4 5 6 7 8 9 10; do
            st_busy=
            for st_entry in "$@"; do
                sv_still_here "$st_entry" && { st_busy=1; break; }
            done
            [ -n "$st_busy" ] || exit 0
            sleep 0.1 || exit 1
        done
    done
    sv_elapsed "$st_start" 5
)

if [ "$1" = sv-stop-worker ]; then sv_stop_worker "$2"; exit $?; fi

# A pidfile or a receipt can only trigger a probe; it cannot pass a trial.
# Avoid walking procfs while the supervisors are still publishing their files.
sv_published() {
    [ -s "$RUN_DIR/sv-active" ] && [ -s "$NFQWS_PID_FILE" ] &&
        [ -s "$ZAPRET_PID_FILE" ] && [ -s "$DNSCRYPT_SUP_PID_FILE" ] &&
        [ -s "$DNSCRYPT_PID_FILE" ]
}
sv_probe_stack() (
    zapret_core_running & core=$!
    dnscrypt_supervisor_is_running & resolver=$!
    dnscrypt_is_running & proxy=$!
    ok=1
    for job in "$core" "$resolver" "$proxy"; do wait "$job" || ok=0; done
    [ "$ok" = 1 ]
)
sv_wait_stack() {
    # Never consume a retry for an early probe. Keep the stock 15 full
    # one-second opportunities if a stack publishes but fails verification.
    read -r sv_started sv_rest < /proc/uptime || return 1
    _waited=0
    while [ "$_waited" -lt 15 ]; do
        if sv_published; then
            sv_probe_stack && return 0
            sleep 1
        else
            for sv_part in 1 2 3 4 5; do
                sleep 0.2 || { sleep 1; break; }
                if sv_published; then
                    sv_probe_stack && return 0
                    sleep 1
                    break
                fi
            done
        fi
        _waited=$((_waited+1))
    done
    sv_elapsed "$sv_started" 15
}

# The five local validations are independent. If the stock function wants
# to activate, fetch or repair even one list, leave ALL writes to the original
# sequential implementation. No list, URL, or credentials in the timing log.
sv_confirm_list() (
    id=$1; boot=$2
    sv_list_vars "$id" || { [ "$?" = 1 ]; exit $?; }
    [ -d "$pool" ] && [ -f "$pool/used-$id" ] || exit 1
    marker=$(cat "$pool/used-$id") || exit 1
    [ "${marker%% *}" = "$key" ] || exit 1
    if [ -f "$slot/ready" ]; then
        read -r fetched digest < "$slot/ready" || exit 1
        case "$digest" in ''|*[!0-9a-f]*) exit 1;; esac
        [ "${#digest}" = 64 ] || exit 1
        if [ "$fetched" != "$boot" ]; then
            [ "$marker" = "$key $digest" ] && sv_list_ok "$id" "$dest"
            exit $?
        fi
    fi
    sv_existing_list "$id"
)
sv_lists_unchanged() (
    IFS= read -r boot < /proc/sys/kernel/random/boot_id || exit 1
    [ -d "$SERVICE_DIR/sv-list-cache" ] || exit 1
    jobs=
    for id in general cloaking names ips ipset; do
        sv_confirm_list "$id" "$boot" >/dev/null 2>&1 &
        jobs="$jobs $!"
    done
    ok=1; count=0
    for job in $jobs; do
        wait "$job" || ok=0
        count=$((count+1))
    done
    [ "$ok" = 1 ] && [ "$count" = 5 ]
)

# Only read local lists while waiting for connectivity. If the check ends
# before the route is ready, repeat it afterwards. Fetches, repairs and
# activation always run sequentially after connectivity and after the join.
sv_prepare_connected() {
    (
        sv_lists_unchanged || exit 1
        [ -f "$SV_RESTART_DIR/online" ] || exit 2
    ) &
    sv_check=$!
    wait_for_internet
    : > "$SV_RESTART_DIR/online" || { wait "$sv_check" || :; return 1; }
    sv_mark_restart
    wait "$sv_check" && return 0
    sv_check_rc=$?
    if [ "$sv_check_rc" = 2 ]; then sv_lists_unchanged && return 0; fi
    sv_prepare_lists
}
# SV_RESTART_END

restart_runner_hash=93debbe8b68633ae8686bedc1433771610eda5d6ef0218e68fb55ce66940c077
prepare_restart_runner() (
    [ "$(version_code "$MOD")" = 74 ] && sv_pins && grep -qx 'version=v74-sv[12]' "$MOD/module.prop" || exit 1
    for part in "$MOD" "$MOD/system" "$MOD/system/bin" "$CLI" "$MOD/zapret" "$MOD/dnscrypt" \
        "$MOD/sv-process.sh" "$MOD/sv-lists.sh" "$MOD/zapret/zapret.sh" "$MOD/dnscrypt/dnscrypt.sh"; do
        [ ! -L "$part" ] || exit 1
    done
    [ "$(fast_start_mode)" != unsupported ] &&
        [ "$(file_hash "$CLI")" = "$sv_cli" ] &&
        [ "$(file_hash "$MOD/sv-process.sh")" = "$sv_proc" ] &&
        [ "$(file_hash "$MOD/sv-lists.sh")" = a77ce5c60ace40ab0a3a2395b235d1709b76aa300de4190d138448acee746279 ] &&
        [ "$(file_hash "$MOD/zapret/zapret.sh")" = "$sv_live" ] &&
        [ "$(file_hash "$MOD/dnscrypt/dnscrypt.sh")" = a3b8ba4b91b571159c556cc9c33de4bdfad72ef762359515bd0b222c0c367c5c ] || exit 1
    sv2=0
    [ "$sv_restart_pin" = "$restart_runner_hash" ] || sv2=1
    LC_ALL=C awk -v sv2="$sv2" '
        FILENAME==ARGV[1] {
            if ($0=="# SV_RESTART_BEGIN") copy=1
            if ($0=="# SV_RESTART_END") copy=0
            if (copy) helpers=helpers $0 "\n"
            next
        }
        FILENAME==ARGV[2] {
            if ($0=="sv_snapshot() {") { copy=1; sub(/^sv_snapshot/, "sv_serial_snapshot") }
            if ($0=="sv_drain() (") copy=2
            if ($0=="stop_module_service() {") copy=3
            # On the pinned sv2 source an absent backup is a no-op. Avoid
            # launching a subshell and a command substitution per empty slot.
            if ($0=="restore_managed_sysctl() (" && sv2) {
                serial=serial "restore_managed_sysctl() {\n    [ -f \"$STATE_DIR/$1.state\" ] || return 0\n    sv_restore_saved \"$@\"\n}\n"
                copy=4; sub(/^restore_managed_sysctl/, "sv_restore_saved")
            }
            if (copy==3 && $0=="    sv_drain all || return 1")
                serial=serial "    [ -z \"$sw_dir\" ] || echo processes > \"$sw_dir/phase\"\n"
            if (copy==3 && ($0=="    sv_clean_tables" || $0=="    cleanup_all_firewall"))
                serial=serial "    [ -z \"$sw_dir\" ] || echo tables > \"$sw_dir/phase\"\n"
            if (copy==3 && $0=="    restore_dnscrypt_runtime_tweaks")
                serial=serial "    [ -z \"$sw_dir\" ] || echo settings > \"$sw_dir/phase\"\n"
            if (copy==2 && $0=="        for item in $list; do sv_signal TERM \"$item\"; done") {
                serial=serial "        sv_request_stop $list\n        if ! sv_poll_stop $list; then\n"
                next
            }
            if (copy==2 && $0=="        done") { serial=serial "        done\n        fi\n"; next }
            # These four paths are exactly sv_pid_path from the two
            # pinned modules. Batch the unlinks only after the final scan.
            if (copy==2 && $0=="    roles=\"resolver dns\"; [ \"$kind\" != all ] || roles=\"runner engine resolver dns\"") {
                serial=serial "    if [ \"$kind\" = all ]; then\n"
                serial=serial "        rm -f \"$ZAPRET_PID_FILE\" \"$NFQWS_PID_FILE\" \"$DNSCRYPT_SUP_PID_FILE\" \"$DNSCRYPT_PID_FILE\"\n"
                serial=serial "        exit $?\n    fi\n"
            }
            # On sv2 the original guard checks every pending state file.
            # Skip nine empty restore calls only if the guard is already clear.
            if (copy==3 && sv2 && $0=="    restore_dnscrypt_runtime_tweaks")
                serial=serial "    if ! sv_rollback_done 2>/dev/null; then\n"
            if (copy) serial=serial $0 "\n"
            if (copy==3 && sv2 && $0=="    restore_optional_network_tweaks")
                serial=serial "    fi\n"
            if ($0=="}" || $0==")") copy=0
            next
        }
        # Both module migrations call this function. Do not fork rm
        # twice per missing legacy file. Still remove dangling links.
        FILENAME==ARGV[3] {
            if ($0=="cleanup_deprecated_layout() {") cleanup=1
            if (cleanup && $0=="        rm -f \"$path\"")
                serial=serial "        [ -e \"$path\" ] || [ -L \"$path\" ] || continue\n"
            if (cleanup) serial=serial $0 "\n"
            if ($0=="}") cleanup=0
            next
        }
        FNR==26 { printf "%s%s",serial,helpers; print; print "if [ \"$1\" = sv-safe-stop ]; then sv_guarded_stop; exit $?; fi"; next }
        FNR==612 { print "    sv_prepare_connected || return 1"; next }
        FNR==613 { next }
        FNR==638 { print "    sv_mark_restart" }
        FNR==644 { print "    if ! sv_search_roles vacant runner resolver engine dns; then" }
        FNR==647 { print; print "    fi"; next }
        FNR==669 { print "    sv_mark_restart" }
        FNR==673 { print "    if ! sv_wait_stack; then" }
        FNR==678 { print; print "    fi"; next }
        FNR==708 { print; print "    sv_mark_restart"; next }
        FNR==709 { print "    sv_guarded_stop || return 1"; next }
        FNR==710 {
            print "    sv_mark_restart"; print; print "    sv_rc=$?; sv_mark_restart; return \"$sv_rc\""; next }
        { print }
    ' "$0" "$MOD/sv-process.sh" "$MOD/common.sh" "$CLI" > "$1" || exit 1
    [ "$(file_hash "$1")" = "$sv_restart_pin" ] && "$SHELL_BIN" -n "$1"
)

video_trial_start() (
    if [ "$1" != restart ] && [ "$2" != recover ]; then video_cli "$1"; exit $?; fi
    # Direct, user-initiated changes retain the CLI streams. A failed
    # restart never triggers a second attempt on a partially running stack.
    sv_stock() {
        if [ "$2" = direct ]; then "$SHELL_BIN" "$CLI" restart
        else video_cli "$1"; fi
    }
    SV_RESTART_DIR=$(mktemp -d "$BASE/.trial.XXXXXX") || { sv_stock "$@"; exit $?; }
    trap 'rm -rf "$SV_RESTART_DIR"' EXIT
    if ! prepare_restart_runner "$SV_RESTART_DIR/restart.sh"; then
        sv_stock "$@"; exit $?
    fi
    SV_STOP_SHELL=$SHELL_BIN
    SV_STOP_TARGET=
    if [ -f "$MOD/config/current-strategy" ]; then
        IFS= read -r SV_STOP_TARGET < "$MOD/config/current-strategy" || :
    fi
    export SV_RESTART_DIR SV_STOP_SHELL SV_STOP_TARGET
    CLI="$SV_RESTART_DIR/restart.sh"
    if [ "$2" = direct ]; then "$SHELL_BIN" "$CLI" restart; exit $?; fi
    # Expose only the six existing timestamps to a matching recovery.
    # The private stop worker has a separate deadline, never a readiness shortcut.
    if [ "$timed" = 1 ] && [ -f "$LOCK/video-key" ]; then
        ( : > "$SV_RESTART_DIR/clock" && ln "$SV_RESTART_DIR/clock" "$LOCK/video-clock" ) 2>/dev/null || :
    fi
    verb=restart; [ "$1" != stop ] || verb=sv-safe-stop
    if ! video_cli "$verb"; then
        if [ -f "$SV_RESTART_DIR/stopping" ]; then
            for pass in first serial; do
                where=init; why=failed
                if [ -f "$SV_RESTART_DIR/$pass/phase" ]; then
                    read -r where < "$SV_RESTART_DIR/$pass/phase" || where=unknown
                fi
                [ -d "$SV_RESTART_DIR/$pass" ] || continue
                [ ! -f "$SV_RESTART_DIR/$pass/expired" ] || why=deadline
                field VIDEO_STOP_FAILURE "$pass $where $why"
            done
            echo 'Не удалось завершить остановку прежней службы.' >&2
            exit 76
        fi
        exit 1
    fi
    if [ -e "$SV_RESTART_DIR/first/expired" ]; then field VIDEO_STOP_RETRY processes; fi
    if [ -s "$SV_RESTART_DIR/stop" ] && read -r stamps < "$SV_RESTART_DIR/stop"; then
        field VIDEO_STOP "$stamps"
    fi
    if [ -s "$SV_RESTART_DIR/clock" ]; then
        awk 'NF==1 { stamps=stamps " " $1 } END { if (NR==6) print "@@VIDEO_RESTART" stamps }' "$SV_RESTART_DIR/clock"
    fi
    exit 0
)

video_cli() (
    # Stock Pocket prints its selection prompt to stderr WITHOUT a newline.
    # su merges streams. Keep all CLI chatter (also from restart) off the
    # protocol channel; report only bounded, clearly labelled errors.
    trace=$(mktemp "$BASE/.video-cli.XXXXXX") || fail 'Не удалось подготовить журнал переключения.'
    trap 'rm -f "$trace"' EXIT
    "$SHELL_BIN" "$CLI" "$@" >"$trace" 2>&1 && exit 0
    rc=$?
    printf '\nPocket %s: код %s\n' "$1" "$rc" >&2
    tail -c 1600 "$trace" | sed 's/^/Pocket: /' >&2
    printf '\n' >&2
    exit "$rc"
)
video_select() {
    [ "$(value "$MOD/config/current-strategy")" = "$1" ] && return 0
    printf '%s\n' "$1" | video_cli strategy &&
        [ "$(value "$MOD/config/current-strategy")" = "$1" ]
}
# Only this edition's strategy menu is equivalent to save_current_strategy
# (copy metadata, write one name, rename). Skip its two full initializations
# in *temporary* trials only. Start, restart and live checks always use Pocket.
trial_cli=4cd16297c33bb0144eb34e3e365fc94dc44c2ec6a6eaaa3f66b19d9ed72d836c
trial_stage() {
    case "$original$wanted" in *[!A-Za-z0-9._-]*) return 1;; esac
    [ "$(version_code "$MOD")" = 74 ] && sv_pins && grep -qx 'version=v74-sv[12]' "$MOD/module.prop" || return 1
    for part in "$MOD" "$MOD/config" "$MOD/strategy" "$MOD/system" "$MOD/system/bin" "$CLI" \
                "$choice" "$MOD/strategy/$wanted.sh" "$MOD/strategy/$original.sh"; do
        [ ! -L "$part" ] || return 1
    done
    [ -f "$choice" ] && [ -f "$MOD/strategy/$wanted.sh" ] && [ -f "$MOD/strategy/$original.sh" ] &&
        [ "$(file_hash "$CLI")" = "$sv_cli" ] && [ "$(fast_start_mode)" != unsupported ] || return 1
    saved=$(mktemp "$MOD/config/.sv-saved.XXXXXX") || return 1
    staged=$(mktemp "$MOD/config/.sv-trial.XXXXXX") || return 1
    cp -p "$choice" "$saved" && cp -p "$saved" "$staged" &&
        [ "$(value "$saved")" = "$original" ] && printf '%s\n' "$wanted" > "$staged" || return 1
    attrs=$(stat -c '%u:%g:%a' "$choice") && [ -n "$attrs" ] || return 1
    for copy in "$saved" "$staged"; do
        [ "$(stat -c '%u:%g:%a' "$copy")" = "$attrs" ] || return 1
        if [ -f /sys/fs/selinux/enforce ]; then
            label=$(ls -Zd "$choice" | awk '{print $1}')
            case "$label" in *:*:*:*) ;; *) return 1;; esac
            [ "$(ls -Zd "$copy" | awk '{print $1}')" = "$label" ] ||
                { chcon "$label" "$copy" && [ "$(ls -Zd "$copy" | awk '{print $1}')" = "$label" ]; } || return 1
        fi
    done
    trial_id=$(stat -c '%d:%i' "$staged") && [ -n "$trial_id" ]
}
trial_restore() {
    [ "$mode" != unchanged ] || return 0
    [ "$(value "$choice")" = "$wanted" ] || return 1
    if [ "$mode" = atomic ]; then
        # Do not undo a choice made by another tool during a slow restart.
        [ ! -L "$choice" ] && [ ! -L "$MOD/config" ] && [ ! -L "$MOD" ] &&
            [ "$(stat -c '%d:%i' "$choice")" = "$trial_id" ] &&
            [ -f "$saved" ] && [ ! -L "$saved" ] && [ "$(value "$saved")" = "$original" ] &&
            mv -f "$saved" "$choice" && [ "$(value "$choice")" = "$original" ]
    else
        video_select "$original"
    fi
}
trial_cleanup() {
    if [ "$mode" != unchanged ]; then trial_restore || :; fi
    if [ -n "$staged" ]; then rm -f "$staged"; fi
    if [ -n "$saved" ]; then rm -f "$saved"; fi
}
video_stage() {
    [ "$timed" = 1 ] || return 0
    # Metadata is best effort. Never interrupt trial cleanup on a broken pipe.
    ( printf '%s\n' "$1" > "$LOCK/video-phase"; field VIDEO_PHASE "$1" ) 2>/dev/null || :
}
video_wait_previous() {
    # su may have returned or timed out while its original worker still
    # holds the lock. Only wait for our own exact pending trial or commit.
    [ -f "$LOCK/video-key" ] || return 0
    previous_owner=$(value "$LOCK/owner")
    [ -n "$previous_owner" ] && [ "$(value "$LOCK/video-key")" = "$video_key" ] &&
        alive "$LOCK/owner" && [ "$(value "$LOCK/owner")" = "$previous_owner" ] || return 0
    last_stage=$(value "$LOCK/video-phase")
    if [ "$last_stage" = restart ] && [ -s "$LOCK/video-clock" ]; then
        case "$(awk 'END {print NR}' "$LOCK/video-clock" 2>/dev/null)" in
            1) last_stage=stop ;;
            2) last_stage=network ;;
            3) last_stage=lists ;;
            4) last_stage=launch ;;
            5) last_stage=readiness ;;
            6) last_stage=finish ;;
        esac
    fi
    field VIDEO_WAIT "${last_stage:-preflight}"
    waited=0
    while [ "$waited" -lt 30 ] && [ -d "$LOCK" ] &&
          [ "$(value "$LOCK/owner")" = "$previous_owner" ] && alive "$LOCK/owner"; do
        sleep 1 || break
        waited=$((waited + 1))
    done
    field VIDEO_WAIT_SECONDS "$waited"
    # No lock removal or process termination. Normal acquire and the full
    # identity, catalogue and service checks below still have the final say.
}
video_transition() {
    action=$1; session=$2; fingerprint=$3; original=$4; wanted=$5
    # Read the monotonic boot clock with shell builtins. Timing is optional
    # and never gates a transition or the EXIT trap restoring the selection.
    timed=0
    if [ "${7:-}" = timings ] && [ -r /proc/uptime ] && read -r vt0 vtdummy </proc/uptime; then timed=1; fi
    case "$action" in try|commit|restore-on|restore-off) ;; *) fail 'Неизвестная операция видеотеста.' ;; esac
    require_module
    if [ "$timed" = 1 ]; then
        video_key=$(printf '%s\n' "$session" "$fingerprint" "$original" "$wanted" "$6")
        case "$action" in restore-*) video_wait_previous ;; esac
    fi
    acquire; idle_required
    if [ "$timed" = 1 ]; then
        case "$action" in try|commit)
            ( printf '%s\n' "$video_key" > "$LOCK/video-key" ) 2>/dev/null || :
        ;; esac
        field VIDEO_PHASE preflight
    fi
    case "$(version_code "$MOD")" in 71|72|73|74) ;; *) field VIDEO changed; return ;; esac
    # Manual video-only requests bind to the observed live id (possibly
    # empty). A concurrent network run or module update invalidates them.
    if [ "$(value "$SESSION/id")" != "$session" ] || [ -z "$fingerprint" ] ||
       [ "$(catalog_id)" != "$fingerprint" ]; then
        field VIDEO changed; return
    fi
    if [ "$6" != direct ]; then
        if [ -z "$session" ] || [ "$(value "$SESSION/state")" != completed ] ||
           [ "$(value "$SESSION/profile")" != youtube ] ||
           [ "$(value "$SESSION/catalog-id")" != "$fingerprint" ]; then
            field VIDEO changed; return
        fi
    fi
    names=$(catalog)
    for n in "$original" "$wanted"; do
        case "$n" in ''|*/*|.|..) fail 'Недопустимое название стратегии.' ;; esac
        printf '%s\n' "$names" | grep -Fx -- "$n" >/dev/null || { field VIDEO changed; return; }
    done
    chosen=$(value "$MOD/config/current-strategy")
    if [ "$chosen" != "$original" ]; then
        case "$action" in restore-*) [ "$chosen" = "$wanted" ] || { field VIDEO changed; return; } ;;
            *) field VIDEO changed; return ;; esac
    fi
    video_stage service
    before=$(service_status) || fail 'Не удалось проверить состояние перед видеотестом.'
    case "$before" in stopped) run=start ;; running|degraded) run=restart ;; *) fail 'Неизвестное состояние сервиса.' ;; esac
    video_stage select
    case "$action" in
        try)
            # Best-effort cleanup on signals, and a checked cleanup on the normal path.
            ( choice="$MOD/config/current-strategy"; mode=unchanged; saved=; staged=
              trap trial_cleanup EXIT
              trap 'exit 1' HUP INT TERM
              if [ "$timed" = 1 ]; then read -r vt1 vtdummy </proc/uptime || timed=0; fi
              if [ "$original" != "$wanted" ]; then
                  if trial_stage; then
                      [ ! -L "$choice" ] && [ ! -e "$STAGING/module.prop" ] &&
                          [ ! -e "$MOD/disable" ] && [ ! -e "$MOD/remove" ] &&
                          [ "$(value "$choice")" = "$original" ] || exit 1
                      mode=atomic
                      mv -f "$staged" "$choice" || exit 1
                  else
                      [ "$(value "$choice")" = "$original" ] || exit 1
                      mode=menu
                      video_select "$wanted" || exit 1
                  fi
              fi
              [ "$(value "$choice")" = "$wanted" ] || exit 1
              if [ "$timed" = 1 ]; then read -r vt2 vtdummy </proc/uptime || timed=0; fi
              ok=0; switch_rc=0
              video_stage "$run"
              if video_trial_start "$run"; then
                  video_stage confirm
                  if confirm_live "$wanted"; then ok=1; fi
              else switch_rc=$?; fi
              video_stage rollback
              if [ "$timed" = 1 ]; then read -r vt3 vtdummy </proc/uptime || timed=0; fi
              trial_restore && [ "$(value "$choice")" = "$original" ] || exit 1
              selector=$mode; mode=unchanged
              if [ "$timed" = 1 ] && read -r vt4 vtdummy </proc/uptime; then
                  field VIDEO_SELECTOR "$selector"
                  field VIDEO_TIMES "$vt0 $vt1 $vt2 $vt3 $vt4"
              fi
              [ "$switch_rc" != 76 ] || exit 76
              if [ "$ok" = 1 ]; then field VIDEO ready; else field VIDEO no_service; fi ) ;;
        commit)
            video_select "$wanted" || fail 'Не удалось выбрать победителя видеотеста.'
            video_stage "$run"
            video_trial_start "$run" || { rc=$?; [ "$rc" != 76 ] || exit 76; fail 'Не удалось включить победителя видеотеста.'; }
            video_stage confirm && confirm_live "$wanted" && [ "$(value "$MOD/config/current-strategy")" = "$wanted" ] ||
                fail 'Не удалось включить победителя видеотеста.'
            field VIDEO committed ;;
        restore-on|restore-off)
            video_select "$original" || fail 'Не удалось вернуть сохранённую стратегию.'
            if [ "$action" = restore-on ]; then
                video_stage "$run"
                video_trial_start "$run" recover && video_stage confirm && confirm_live "$original" || fail 'Не удалось восстановить прежний обход.'
            elif [ "$before" != stopped ]; then
                video_trial_start stop recover && [ "$(service_status)" = stopped ] || fail 'Не удалось вернуть выключенное состояние.'
            fi
            field VIDEO restored ;;
    esac
}
# As in 1.2.13, re-applying the
# already selected name still restarts the live service. Keep the module's
# normal stdin/stdout/stderr here. The trial protocol is separate.
apply_direct() {
    if [ "$(value "$MOD/config/current-strategy")" != "$selected" ]; then
        printf '%s\n' "$selected" | "$SHELL_BIN" "$CLI" strategy || return 1
    fi
    [ "$(value "$MOD/config/current-strategy")" = "$selected" ] || return 1
    if [ "$before" = stopped ]; then "$SHELL_BIN" "$CLI" start
    else video_trial_start restart direct; fi
}
[ "$(id -u)" = 0 ] || fail 'Нет root-доступа. Разрешите SV Pocket права суперпользователя в Magisk.'
case "${1:-}" in
    update-status) update_status ;;
    install-update) install_update "$2" "$3" "$4" ;;
    run-update) run_update ;;
    reboot-after-update)
        acquire
        update_in_progress && fail 'Установка ещё продолжается.'
        active && fail 'Сначала завершите подбор стратегий.'
        [ -f "$STAGING/module.prop" ] || fail 'Нет обновления, ожидающего перезагрузки.'
        reboot ;;
    video-transition) video_transition "$2" "$3" "$4" "$5" "$6" "${7:-ranked}" "${8:-}" ;;
    inspect) inspect ;;
    tv-evidence) tv_evidence "$2" ;;
    tv-tcp-on|tv-tcp-off) tv_switch "$1" "$2" ;;
    auto-fast-start) auto_fast_start ;;
    fast-start) require_module; acquire; idle_required; set_fast_start "$2" ;;
    service-state) process_service_status ;;
    state) case "${2:-}" in full|quick) read_state "$2" ;; *) fail 'Неизвестный режим состояния.' ;; esac ;;
    poll) poll ;;
    log)
        boot_diagnostics
        printf 'TV TCP profile: %s\n' "$(tv_tcp_state)"
        tv_net_report
        if [ "$(tv_tcp_state)" = on ] && tv_id=$(tv_uid); then
            if tv_ready "$tv_id"; then echo "YouTube TCP rules: verified"; else echo "YouTube TCP rules: incomplete"; fi
        fi
        printf '\n=== preflight.log ===\n'
        tail -n 80 "$BASE/preflight.log" 2>/dev/null
        for file in test.log recovery.log runner.log network.log; do
            printf '\n=== %s ===\n' "$file"
            tail -n 4000 "$SESSION/$file" 2>/dev/null
        done
        printf '\n=== module-update.log ===\n'
        tail -n 400 "$UPDATE/install.log" 2>/dev/null
        true ;;
    launch-test)
        command -v setsid >/dev/null 2>&1 || fail 'В системе отсутствует setsid, безопасный фоновый запуск недоступен.'
        launch_test "$2" "$3" ;;
    run-test) run_test ;;
    cancel-test)
        acquire
        active || fail 'Подбор уже завершён или прерван.'
        touch "$SESSION/cancel"
        poll ;;
    start|stop|restart)
        require_module; acquire; idle_required
        "$SHELL_BIN" "$CLI" "$1" ;;
    apply|reapply|tv-apply)
        require_module; acquire; idle_required
        selected="${2:-}"
        case "$selected" in ''|*/*|.|..) fail 'Некорректное имя стратегии.' ;; esac
        catalog | grep -Fx -- "$selected" >/dev/null || fail 'Стратегия отсутствует в установленном каталоге Pocket.'
        before="$(service_status)" || fail 'Не удалось проверить состояние перед подключением.'
        previous="$(value "$MOD/config/current-strategy")"
        if [ "$1" = tv-apply ]; then
            [ "$previous" = "$3" ] && [ "$before" = running ] && confirm_live "$previous" &&
                [ "$(tv_tcp_state)" = "$4" ] && [ "$(catalog_id)" = "$5" ] ||
                fail 'Параметры изменились. Проверьте текущий выбор в диагностике.'
        fi
        if [ "$1" = reapply ] && [ "$previous" != "$selected" ]; then
            fail 'Текущая стратегия изменилась. Обновите состояние.'
        fi
        if apply_direct && confirm_live "$selected" &&
            [ "$(value "$MOD/config/current-strategy")" = "$selected" ]; then
            field APPLIED "$selected"
            exit 0
        fi
        # A failed restart can leave a broken boot choice. Never overwrite an
        # unrelated selection made in Pocket while this command was running.
        current="$(value "$MOD/config/current-strategy")"
        [ "$current" = "$selected" ] || [ "$current" = "$previous" ] ||
            fail 'Стратегия изменена вне SV Pocket. Сохранён внешний выбор.'
        if [ -n "$previous" ] && catalog | grep -Fx -- "$previous" >/dev/null && video_select "$previous"; then
            if [ "$before" = stopped ]; then
                if [ "$(service_status)" = stopped ] || { video_cli stop && [ "$(service_status)" = stopped ]; }; then
                    fail 'Не удалось включить стратегию. Возвращены прежний выбор и выключенное состояние.'
                fi
            elif video_trial_start restart recover && confirm_live "$previous"; then
                fail 'Не удалось включить стратегию. Прежняя стратегия восстановлена.'
            fi
        fi
        fail 'Не удалось включить стратегию и подтвердить восстановление. Проверьте обход в разделе «Помощь».' ;;
    *) fail 'Неизвестная команда SV Pocket.' ;;
esac
