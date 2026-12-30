#!/usr/bin/env bash
# =============================================================================
# Xteink Flasher for Android 16 + Termux + root
# =============================================================================
# Прошивка .bin и переключение OTA-слотов Xteink X3/X4 (ESP32-C3), X4 Classic/Pro (ESP32-S3)
# через USB-C OTG с Android-телефона.
#
# Требования:
#   - Android с root-доступом
#   - Termux с установленными: python, python-pip, pyserial, esptool==4.8.1
#   - Патч pyserial для Android (см. setup)
#   - USB-C OTG кабель + Xteink X4
#
# Использование:
#   chmod +x xteink_flash_android.sh
#   ./xteink_flash_android.sh
# =============================================================================

set -uo pipefail

# ---------------------------------------------------------------------------
# Константы
# ---------------------------------------------------------------------------
TERMUX_PREFIX="/data/data/com.termux/files/usr"
TERMUX_HOME="/data/data/com.termux/files/home"
PYTHON="${TERMUX_PREFIX}/bin/python"

CHIP="auto"
MODEL="UNKNOWN"
DEFAULT_PORT="/dev/ttyACM0"
DEFAULT_BAUD="115200"

# Адреса разделов Xteink X4 (flash 16 MiB)
OTADATA_ADDR=0x0E000
OTADATA_SIZE=0x2000
APP0_ADDR=0x10000
APP1_ADDR=0x650000
APP_SLOT_SIZE=0x640000     # 6400 KiB = 6553600 bytes
BOOTLOADER_ADDR=0x000000
PARTITIONS_ADDR=0x008000

# Каталог скрипта
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# ---------------------------------------------------------------------------
# Цвета
# ---------------------------------------------------------------------------
CYAN='\033[96m'
GREEN='\033[92m'
YELLOW='\033[93m'
RED='\033[91m'
BOLD='\033[1m'
RESET='\033[0m'

banner() {
    echo ""
    echo -e "${BOLD}${CYAN}------------------------------------------------------------${RESET}"
    echo -e "${BOLD}${CYAN}  $1${RESET}"
    echo -e "${BOLD}${CYAN}------------------------------------------------------------${RESET}"
    echo ""
}

ok()   { echo -e "${GREEN}[OK]${RESET} $1"; }
warn() { echo -e "${YELLOW}[!!]${RESET} $1"; }
err()  { echo -e "${RED}[XX]${RESET} $1"; }
info() { echo -e "     $1"; }

# ---------------------------------------------------------------------------
# Запуск команд через root (su -c)
# ---------------------------------------------------------------------------
# На Android обычные процессы не имеют доступа к /dev/ttyACM0.
# Все команды esptool выполняются через su -c с передачей Termux-окружения.
# ---------------------------------------------------------------------------
run_root() {
    local cmd_str
    cmd_str="$(printf '%q ' "$@")"
    su -c "export PATH=${TERMUX_PREFIX}/bin:\$PATH; export LD_LIBRARY_PATH=${TERMUX_PREFIX}/lib; ${cmd_str}"
}

# ---------------------------------------------------------------------------
# Обёртка esptool
# ---------------------------------------------------------------------------
run_esptool() {
    run_root "${PYTHON}" -m esptool \
        --chip "${CHIP}" \
        --port "${PORT}" \
        --baud "${BAUD}" \
        "$@"
}

# ---------------------------------------------------------------------------
# Ввод пользователя
# ---------------------------------------------------------------------------
ask_port() {
    local ans
    echo -en "${YELLOW}USB-порт [${DEFAULT_PORT}]: ${RESET}"
    read -r ans
    PORT="${ans:-$DEFAULT_PORT}"
}

ask_baud() {
    local ans
    echo -en "${YELLOW}Baud rate [${DEFAULT_BAUD}]: ${RESET}"
    read -r ans
    BAUD="${ans:-$DEFAULT_BAUD}"
}

ask_slot() {
    local prompt="$1"
    local ans
    while true; do
        echo -en "${YELLOW}${prompt} [0/1]: ${RESET}"
        read -r ans
        case "$ans" in
            0|1) REPLY="$ans"; return ;;
            *)   warn "Введите 0 (app0/ota_0) или 1 (app1/ota_1)." ;;
        esac
    done
}

ask_yn() {
    local prompt="$1"
    local default="${2:-n}"
    local ans
    while true; do
        if [[ "$default" == "y" ]]; then
            echo -en "${YELLOW}${prompt} [Y/n]: ${RESET}"
        else
            echo -en "${YELLOW}${prompt} [y/N]: ${RESET}"
        fi
        read -r ans
        ans="${ans:-$default}"
        case "$ans" in
            [yY]|[yY][eE][sS]) return 0 ;;
            [nN]|[nN][oO])     return 1 ;;
            *)                 warn "Введите y или n." ;;
        esac
    done
}

# ---------------------------------------------------------------------------
# Генерация otadata
# ---------------------------------------------------------------------------
# Формат otadata (8 KiB = 2 сектора по 4 KiB):
#   Сектор 0: [ota_seq:4 LE] [padding:28 bytes 0xFF] [crc32:4 LE] [padding:4064 bytes 0xFF]
#   Сектор 1: все 0xFF (стёртый)
#
# Загрузчик выбирает слот: (ota_seq - 1) % num_ota_slots
#   slot 0 -> ota_seq=1 (или 3, 5, ...)
#   slot 1 -> ota_seq=2 (или 4, 6, ...)
# ---------------------------------------------------------------------------
build_otadata() {
    local slot="$1"
    local output_path="$2"
    "${PYTHON}" - "$slot" "$output_path" <<'PYEOF'
import sys, struct, binascii

slot = int(sys.argv[1])
output = sys.argv[2]

ota_seq = slot + 1
seq_bytes = struct.pack("<I", ota_seq)
crc = binascii.crc32(seq_bytes, 0xFFFFFFFF) & 0xFFFFFFFF

sector0 = seq_bytes + b"\xff" * 24 + struct.pack("<I", crc)
sector0 = sector0.ljust(0x1000, b"\xff")
sector1 = b"\xff" * 0x1000

with open(output, "wb") as f:
    f.write(sector0 + sector1)

print(f"otadata: slot={slot} ota_seq={ota_seq} crc=0x{crc:08X}", file=sys.stderr)
PYEOF
}

# ---------------------------------------------------------------------------
# Проверка окружения
# ---------------------------------------------------------------------------
check_environment() {
    banner "Проверка окружения"

    # Termux Python
    if [[ ! -x "$PYTHON" ]]; then
        err "Python не найден: $PYTHON"
        info "Установите: pkg install python"
        return 1
    fi
    ok "Python: $PYTHON"

    # esptool
    local ver
    ver="$(run_root "${PYTHON}" -m esptool version 2>&1)" || ver=""
    if [[ "$ver" == *"esptool.py v4.8.1"* || "$ver" == *"4.8.1"* ]]; then
        ok "esptool: $ver"
    else
        err "esptool не установлен или не запускается."
        info "Установка:"
        info "  python -m pip install --no-cache-dir pyserial reedsolo bitstring ecdsa pyyaml intelhex rich-click click"
        info "  python -m pip install --no-cache-dir esptool==4.8.1"
        return 1
    fi

    # pyserial patch
    local patch_check
    patch_check="$("${PYTHON}" - <<'PY'
from pathlib import Path
import serial
p = Path(serial.__file__).parent / "tools" / "list_ports_posix.py"
s = p.read_text()
print("patched" if "plat == 'android'" in s else "not_patched")
PY
)" 2>/dev/null || patch_check="error"

    if [[ "$patch_check" == "patched" ]]; then
        ok "pyserial: пропатчен для Android"
    else
        warn "pyserial не пропатчен для Android."
        info "Применить патч? (рекомендуется)"
        if ask_yn "Пропатчить pyserial сейчас?" "y"; then
            apply_pyserial_patch
        fi
    fi

    return 0
}

# ---------------------------------------------------------------------------
# Патч pyserial для Android
# ---------------------------------------------------------------------------
apply_pyserial_patch() {
    info "Применяю патч pyserial для Android..."
    "${PYTHON}" - <<'PY'
from pathlib import Path
import serial

p = Path(serial.__file__).parent / "tools" / "list_ports_posix.py"
s = p.read_text()

backup = p.with_suffix(".py.bak")
if not backup.exists():
    backup.write_text(s)

old = "if plat[:5] == 'linux':"
new = "if plat[:5] == 'linux' or plat == 'android':"

if new in s:
    print("already patched:", p)
elif old in s:
    s = s.replace(old, new, 1)
    p.write_text(s)
    print("patched:", p)
else:
    print("ERROR: expected string not found in", p)
    raise SystemExit(1)
PY
    if [[ $? -eq 0 ]]; then
        ok "pyserial пропатчен."
    else
        err "Ошибка патча pyserial."
    fi
}

# ---------------------------------------------------------------------------
# Проверка подключения устройства
# ---------------------------------------------------------------------------
check_device() {
    banner "Проверка устройства"

    info "Проверяю порт ${PORT}..."
    local dev_info
    dev_info="$(run_root ls -l "${PORT}" 2>&1)" || { err "USB-порт недоступен: ${PORT}"; return 1; }

    if [[ "$dev_info" == *"No such file"* ]] || [[ "$dev_info" == *"cannot access"* ]]; then
        err "Устройство не найдено на порту ${PORT}"
        info "Подключите устройство Xteink через USB OTG."
        info "Проверьте: su -c 'ls -l /dev/ttyACM* /dev/ttyUSB* 2>/dev/null'"
        return 1
    fi
    ok "Порт: $dev_info"

    detect_model || return 1
}

detect_model() {
    local output result chip model
    info "Определяю чип и периферию (I2C), это может занять некоторое время..."
    output="$(run_root "${PYTHON}" "${SCRIPT_DIR}/tools/xteink_probe.py" detect "$PORT" "$BAUD")" || return 1
    result="$(printf '%s\n' "$output" | grep '^XTEINK_RESULT ' | tail -1)"
    read -r _ chip model <<< "$result" || return 1
    case "$chip" in
        esp32c3|esp32s3) ;;
        *) err "Неизвестный чип"; return 1 ;;
    esac
    if [[ -z "$model" ]]; then return 1; fi
    if [[ "$model" == UNKNOWN ]]; then
        warn "Точная модель не определена. Проверьте устройство."
        if [[ "$chip" == esp32c3 ]]; then
            echo "1 - X3, 2 - X4"
            read -r model
            case "$model" in 1) model=X3 ;; 2) model=X4 ;; *) return 1 ;; esac
        else
            echo "1 - X4 Classic, 2 - X4 Pro"
            read -r model
            case "$model" in 1) model=X4_CLASSIC ;; 2) model=X4_PRO ;; *) return 1 ;; esac
        fi
    fi
    case "$chip:$model" in
        esp32c3:X3|esp32c3:X4) APP1_ADDR=0x650000; APP_SLOT_SIZE=0x640000 ;;
        esp32s3:X4_CLASSIC|esp32s3:X4_PRO) APP1_ADDR=0x7F0000; APP_SLOT_SIZE=0x7E0000 ;;
        *) err "Модель и чип несовместимы"; return 1 ;;
    esac
    CHIP="$chip"
    MODEL="$model"
    ok "Модель: $MODEL; чип: $CHIP; app1: $APP1_ADDR; размер слота: $APP_SLOT_SIZE"
}

validate_file() {
    "${PYTHON}" "${SCRIPT_DIR}/tools/xteink_probe.py" "$1" "$MODEL" "$2"
}

validate_connected_layout() {
    local tmp
    tmp="$(mktemp "${SCRIPT_DIR}/.partition.XXXXXX")" || return 1
    if run_esptool --no-stub read_flash "$PARTITIONS_ADDR" 0x1000 "$tmp" && validate_file partitions "$tmp"; then
        rm -f "$tmp"
        return 0
    fi
    rm -f "$tmp"
    err "Разметка подключённого устройства не соответствует выбранному профилю."
    return 1
}

# ---------------------------------------------------------------------------
# Чтение текущего OTA-состояния
# ---------------------------------------------------------------------------
read_ota_status() {
    banner "Текущее OTA-состояние"

    local tmp_otadata
    tmp_otadata="$(mktemp "${SCRIPT_DIR}/.otadata-read.XXXXXX")" || return 1
    validate_connected_layout || { rm -f "$tmp_otadata"; return 1; }

    info "Читаю otadata с 0x$(printf '%X' "$OTADATA_ADDR")..."
    if ! run_esptool --no-stub read_flash \
        "0x$(printf '%X' "$OTADATA_ADDR")" "0x$(printf '%X' "$OTADATA_SIZE")" \
        "$tmp_otadata" 2>&1; then
        err "Ошибка чтения otadata."
        rm -f "$tmp_otadata"
        return 1
    fi

    # Парсинг otadata
    "${PYTHON}" - "$tmp_otadata" "$APP1_ADDR" <<'PYEOF'
import sys, struct

path = sys.argv[1]
with open(path, "rb") as f:
    data = f.read()

import binascii
if len(data) != 0x2000:
    raise SystemExit("Invalid otadata size")
valid = []
for offset in (0, 0x1000):
    seq, state, crc = struct.unpack_from("<I20xII", data, offset)
    expected = binascii.crc32(struct.pack("<I", seq), 0xFFFFFFFF) & 0xFFFFFFFF
    if seq not in (0, 0xFFFFFFFF) and state not in (3, 4) and crc == expected:
        valid.append(seq)
if not valid:
    print("  Нет действительной OTA-записи")
else:
    seq = max(valid)
    slot = (seq - 1) % 2
    print(f"  ota_seq: {seq}; активный слот: {slot}; адрес: 0x{(0x10000 if slot == 0 else int(sys.argv[2], 0)):06X}")
PYEOF

    rm -f "$tmp_otadata"
}

# ---------------------------------------------------------------------------
# Прошивка app-only (один .bin в один слот + переключение)
# ---------------------------------------------------------------------------
flash_app_only() {
    local bin_file="$1"
    local bin_path="${SCRIPT_DIR}/${bin_file}"
    local bin_size

    validate_file app "$bin_path" || return 1
    validate_connected_layout || return 1
    ask_yn "Подтвердите совместимость прошивки с $MODEL" "n" || return 1
    bin_size="$(stat -c %s "$bin_path" 2>/dev/null || stat -f %z "$bin_path" 2>/dev/null)"

    if (( bin_size > APP_SLOT_SIZE )); then
        err "Файл слишком большой: ${bin_size} bytes (лимит: ${APP_SLOT_SIZE})"
        return 1
    fi

    info "Файл: ${bin_file} (${bin_size} bytes)"

    ask_slot "В какой слот прошить?"
    local slot="$REPLY"
    local addr
    if [[ "$slot" == "0" ]]; then
        addr=$APP0_ADDR
    else
        addr=$APP1_ADDR
    fi

    echo ""
    info "Запись ${bin_file} в слот ${slot} (0x$(printf '%X' "$addr"))..."
    info "Используется --no-stub для надёжности через USB CDC ACM."
    echo ""

    if ! run_esptool --no-stub write_flash \
        "0x$(printf '%X' "$addr")" "$bin_path" 2>&1; then
        err "Ошибка записи прошивки."
        return 1
    fi

    ok "Прошивка записана в слот ${slot}."

    echo ""
    if ask_yn "Сделать слот ${slot} активным?" "y"; then
        set_active_slot "$slot"
    fi
}

# ---------------------------------------------------------------------------
# Полная прошивка (bootloader + partitions + otadata + app0 + app1)
# ---------------------------------------------------------------------------
full_flash() {
    local app_bin="$1"
    local app_path="${SCRIPT_DIR}/${app_bin}"
    local bootloader_path="${SCRIPT_DIR}/bootloader.bin"
    local partitions_path="${SCRIPT_DIR}/partitions.bin"

    local app_size
    app_size="$(stat -c %s "$app_path" 2>/dev/null || stat -f %z "$app_path" 2>/dev/null)"
    if (( app_size > APP_SLOT_SIZE )); then
        err "App .bin слишком большой: ${app_size} bytes (лимит: ${APP_SLOT_SIZE})"
        return 1
    fi

    for f in "$bootloader_path" "$partitions_path"; do
        if [[ ! -f "$f" ]]; then
            err "Не найден: $(basename "$f")"
            return 1
        fi
    done

    validate_file app "$app_path" || return 1
    validate_file bootloader "$bootloader_path" || return 1
    validate_file partitions "$partitions_path" || return 1
    ask_yn "Подтвердите полную запись для $MODEL" "n" || return 1
    ask_slot "Какой слот сделать активным после полной прошивки?"
    local active="$REPLY"

    info "Генерирую otadata для слота ${active}..."
    local tmp_otadata
    tmp_otadata="$(mktemp "${SCRIPT_DIR}/.otadata-write.XXXXXX")" || return 1
    build_otadata "$active" "$tmp_otadata" || { rm -f "$tmp_otadata"; return 1; }

    info "Полная прошивка: bootloader + partitions + otadata + app0 + app1"
    info "Оба OTA-слота получат одну прошивку, чтобы не загрузился старый."
    echo ""

    # write_flash с несколькими адресами — одна команда, не атомарная операция.
    if ! run_esptool --no-stub write_flash \
        "0x$(printf '%X' "$BOOTLOADER_ADDR")" "$bootloader_path" \
        "0x$(printf '%X' "$PARTITIONS_ADDR")" "$partitions_path" \
        "0x$(printf '%X' "$OTADATA_ADDR")" "$tmp_otadata" \
        "0x$(printf '%X' "$APP0_ADDR")" "$app_path" \
        "0x$(printf '%X' "$APP1_ADDR")" "$app_path" 2>&1; then
        err "Полная прошивка завершилась с ошибкой."
        rm -f "$tmp_otadata"
        return 1
    fi

    rm -f "$tmp_otadata"
    ok "Полная прошивка завершена. Активный слот: ${active}."
}

# ---------------------------------------------------------------------------
# Установка активного слота (запись otadata)
# ---------------------------------------------------------------------------
set_active_slot() {
    local slot="$1"
    local ota_seq=$(( slot + 1 ))

    info "Подготовка otadata: slot=${slot}, ota_seq=${ota_seq}..."

    validate_connected_layout || return 1
    local tmp_otadata slot_header addr
    slot_header="$(mktemp "${SCRIPT_DIR}/.slot-header.XXXXXX")" || return 1
    if [[ "$slot" == 0 ]]; then addr="$APP0_ADDR"; else addr="$APP1_ADDR"; fi
    if ! run_esptool --no-stub read_flash "$addr" 24 "$slot_header" || ! validate_file header "$slot_header"; then
        rm -f "$slot_header"
        err "Выбранный слот не содержит совместимый ESP-образ."
        return 1
    fi
    rm -f "$slot_header"
    ask_yn "Сделать слот $slot активным на $MODEL?" "n" || return 1
    tmp_otadata="$(mktemp "${SCRIPT_DIR}/.otadata-write.XXXXXX")" || return 1
    build_otadata "$slot" "$tmp_otadata" || { rm -f "$tmp_otadata"; return 1; }

    # write_flash itself erases the addressed sectors; never erase the full chip.
    info "Записываю otadata..."
    if ! run_esptool --no-stub write_flash \
        "0x$(printf '%X' "$OTADATA_ADDR")" "$tmp_otadata" 2>&1; then
        err "Не удалось записать otadata."
        rm -f "$tmp_otadata"
        return 1
    fi

    rm -f "$tmp_otadata"
    ok "Активный слот: ${slot} (app${slot} / ota_${slot} / ota_seq=${ota_seq})"
}

# ---------------------------------------------------------------------------
# Бэкап полной flash
# ---------------------------------------------------------------------------
backup_flash() {
    local backup_path="${SCRIPT_DIR}/xteink_${MODEL}_backup_$(date +%Y%m%d_%H%M%S).bin"

    echo ""
    echo -en "${YELLOW}Путь для бэкапа [${backup_path}]: ${RESET}"
    local ans
    read -r ans
    backup_path="${ans:-$backup_path}"

    if [[ -e "$backup_path" ]]; then
        err "Файл уже существует. Выберите новый путь."
        return 1
    fi
    local tmp
    tmp="$(mktemp "${backup_path}.partial.XXXXXX")" || return 1
    chmod 600 "$tmp" || { rm -f "$tmp"; return 1; }
    info "Читаю всю flash (16 MiB) через --no-stub, затем проверяю MD5 через ROM."
    if ! run_esptool --no-stub --after no_reset read_flash 0x0 0x1000000 "$tmp" ||
       ! run_root "${PYTHON}" "${SCRIPT_DIR}/tools/xteink_probe.py" verify "$PORT" "$BAUD" "$CHIP" "$tmp"; then
        err "Ошибка чтения или проверки; непроверенный файл не сохранён."
        rm -f "$tmp"
        return 1
    fi
    if ! validate_file full "$tmp"; then
        warn "Сохранён сырой дамп для диагностики; обычное восстановление его отклонит."
    fi
    if [[ -e "$backup_path" ]] || ! mv -n "$tmp" "$backup_path" || [[ -e "$tmp" ]]; then
        err "Не удалось сохранить файл. Проверенная копия: $tmp"
        return 1
    fi
    ok "Проверенный бэкап сохранён: $backup_path (16777216 bytes). Храните его приватно."
}

# ---------------------------------------------------------------------------
# Восстановление из полного бэкапа
# ---------------------------------------------------------------------------
restore_flash() {
    echo ""
    echo -en "${YELLOW}Путь к файлу бэкапа: ${RESET}"
    local backup_path
    read -r backup_path

    if [[ ! -f "$backup_path" ]]; then
        err "Файл не найден: ${backup_path}"
        return 1
    fi

    local fsize
    fsize="$(stat -c %s "$backup_path" 2>/dev/null || stat -f %z "$backup_path" 2>/dev/null)"
    validate_file full "$backup_path" || return 1
    ask_yn "Восстановить ВСЮ flash $MODEL из проверенного бэкапа именно этого устройства?" "n" || return 1

    info "Восстановление всей flash из: $(basename "$backup_path")"
    info "Используется --no-stub для надёжности."
    echo ""

    if ! run_esptool --no-stub --after no_reset write_flash --flash_mode keep --flash_freq keep --flash_size keep \
        "0x0" "$backup_path" 2>&1; then
        err "Ошибка восстановления flash."
        return 1
    fi

    if ! run_root "${PYTHON}" "${SCRIPT_DIR}/tools/xteink_probe.py" verify "$PORT" "$BAUD" "$CHIP" "$backup_path"; then
        err "Восстановление не подтверждено; не продолжайте запись."
        return 1
    fi
    ok "Flash восстановлена и проверена. Перезагрузите устройство для выхода из ROM."
}

# ---------------------------------------------------------------------------
# Меню выбора .bin файла
# ---------------------------------------------------------------------------
select_bin_file() {
    local -a bins=()
    for f in "${SCRIPT_DIR}"/*.bin; do
        [[ -f "$f" ]] || continue
        local name
        name="$(basename "$f")"
        if [[ ! "$name" =~ ^(bootloader\.bin|partitions\.bin|otadata\.bin)$ ]]; then
            bins+=("$name")
        fi
    done

    if [[ ${#bins[@]} -eq 0 ]]; then
        warn "App .bin файлов не найдено в ${SCRIPT_DIR}"
        return 1
    fi

    echo ""
    echo -e "${BOLD}Доступные .bin файлы:${RESET}"
    for i in "${!bins[@]}"; do
        local sz
        sz="$(stat -c %s "${SCRIPT_DIR}/${bins[$i]}" 2>/dev/null || stat -f %z "${SCRIPT_DIR}/${bins[$i]}" 2>/dev/null)"
        printf "  [%d] %-50s %s\n" "$i" "${bins[$i]}" "$(( sz / 1024 ))K"
    done

    echo ""
    local choice
    while true; do
        echo -en "${YELLOW}Выберите номер файла: ${RESET}"
        read -r choice
        if [[ "$choice" =~ ^[0-9]+$ ]] && (( choice >= 0 && choice < ${#bins[@]} )); then
            REPLY="${bins[$choice]}"
            return 0
        fi
        warn "Введите число от 0 до $(( ${#bins[@]} - 1 ))."
    done
}

# ---------------------------------------------------------------------------
# Главное меню
# ---------------------------------------------------------------------------
main_menu() {
    echo ""
    echo -e "${BOLD}Режимы:${RESET}"
    echo "  1 - Прошить .bin в OTA-слот (app-only)"
    echo "  2 - Полная прошивка (bootloader + partitions + app0 + app1)"
    echo "  3 - Переключить активный слот (без прошивки)"
    echo "  4 - Прочитать текущее OTA-состояние"
    echo "  5 - Бэкап всей flash"
    echo "  6 - Восстановление flash из бэкапа"
    echo "  0 - Выход"
    echo ""

    local choice
    echo -en "${YELLOW}Выбор режима [0-6]: ${RESET}"
    read -r choice

    case "$choice" in
        1)
            select_bin_file || return 1
            local bin_file="$REPLY"
            echo ""
            info "Выбран файл: ${bin_file}"
            flash_app_only "$bin_file"
            ;;
        2)
            select_bin_file || return 1
            local bin_file="$REPLY"
            echo ""
            info "Выбран файл: ${bin_file}"
            full_flash "$bin_file"
            ;;
        3)
            ask_slot "Какой слот сделать активным?"
            set_active_slot "$REPLY"
            ;;
        4)
            read_ota_status
            ;;
        5)
            backup_flash
            ;;
        6)
            restore_flash
            ;;
        0)
            info "Выход."
            exit 0
            ;;
        *)
            warn "Неизвестный режим."
            return 1
            ;;
    esac
}

# ---------------------------------------------------------------------------
# Установка зависимостей (для первичной настройки)
# ---------------------------------------------------------------------------
setup_deps() {
    banner "Установка зависимостей"

    info "Обновление пакетов Termux..."
    pkg update -y 2>/dev/null || true

    info "Установка базовых пакетов..."
    pkg install -y python python-pip git 2>/dev/null || true

    info "Установка зависимостей esptool..."
    "${PYTHON}" -m pip install --no-cache-dir \
        pyserial reedsolo bitstring ecdsa pyyaml intelhex rich-click click 2>&1

    info "Установка esptool 4.8.1..."
    "${PYTHON}" -m pip install --no-cache-dir esptool==4.8.1 2>&1

    info "Применение патча pyserial..."
    apply_pyserial_patch

    echo ""
    info "Проверка:"
    run_root "${PYTHON}" -m esptool version 2>&1 | head -2

    ok "Установка завершена."
}

# ===========================================================================
# Точка входа
# ===========================================================================
main() {
    banner "Xteink Flasher (Android)"
    info "Среда: Android 16 + Termux + root + USB-C OTG"
    info "Устройства: X3, X4, X4 Classic, X4 Pro"

    # Быстрая установка зависимостей
    if [[ "${1:-}" == "--setup" ]]; then
        setup_deps
        return
    fi

    # Порт и baud
    ask_port
    ask_baud

    # Проверка окружения
    if ! check_environment; then
        echo ""
        if ask_yn "Запустить установку зависимостей?" "y"; then
            setup_deps
        else
            err "Окружение не готово. Запустите: $0 --setup"
            exit 1
        fi
    fi

    # Проверка устройства
    if ! check_device; then
        err "Устройство не обнаружено."
        exit 1
    fi

    # Чтение текущего состояния
    read_ota_status

    # Цикл меню: перепроверка выполняется между операциями.
    while true; do
        if main_menu; then
            echo ""
            if ! ask_yn "Выполнить ещё одну операцию?" "y"; then
                break
            fi
        else
            echo ""
            if ! ask_yn "Попробовать ещё раз?" "y"; then
                break
            fi
        fi
        local old_model="$MODEL" old_chip="$CHIP"
        detect_model || exit 1
        if [[ "$MODEL" != "$old_model" || "$CHIP" != "$old_chip" ]]; then
            err "Устройство изменилось; запустите скрипт заново."
            exit 1
        fi
    done

    echo ""
    ok "Готово. Отключите устройство от USB."
}

main "$@"
