# Xteink X4: переключение ESP-IDF OTA-слота с Android-телефона с root

Дата подготовки: 2026-05-28  
Среда: Android 16 + Termux + root + USB-C OTG  
Устройство: Xteink X4 на ESP32-C3

---

## 1. Ключевой вывод

Xteink X4 **не является Android A/B-устройством**.  
У него нет `fastboot --set-active`, `adb bootctl`, Android A/B slot switching и т.п.

Xteink X4 — устройство на **ESP32-C3**. Его “два слота” — это ESP-IDF OTA-разделы:

- `app0` / `ota_0`
- `app1` / `ota_1`
- выбор активного слота хранится в `otadata`

Переключение слота делается через ESP-IDF OTA-механику, например через `otatool.py`, а не через Android fastboot.

---

## 2. Что реально удалось подтвердить

Телефон с root увидел X4 как USB CDC ACM serial:

```bash
su -c 'ls -l /dev/ttyACM0'
```

Вывод:

```text
crw-rw-rw- 1 radio radio 166, 0 2026-05-28 12:25 /dev/ttyACM0
```

`esptool` успешно подключился к X4:

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; /data/data/com.termux/files/usr/bin/python -m esptool --chip esp32c3 --port /dev/ttyACM0 --baud 115200 chip_id'
```

Вывод:

```text
esptool.py v4.8.1
Serial port /dev/ttyACM0
Connecting...
Chip is ESP32-C3 (QFN32) (revision v0.4)
Features: WiFi, BLE
Crystal is 40MHz
MAC: 8c:bf:ea:3a:42:60
Uploading stub...
Running stub...
Stub running...
Warning: ESP32-C3 has no Chip ID. Reading MAC instead.
MAC: 8c:bf:ea:3a:42:60
Hard resetting via RTS pin...
```

Итог: связка **Android-телефон → Termux/root → `/dev/ttyACM0` → Xteink X4 ESP32-C3** рабочая.

---

## 3. Установка Termux-инструментов

Первоначально `usbutils` в репозитории не нашёлся. Он не обязателен.

Рабочая установка:

```bash
pkg update
pkg install python-pip
pkg install root-repo
pkg install tsu git python python-pip python-cryptography clang make rust binutils
```

Важно: в Termux лучше **не делать**:

```bash
pip install --upgrade pip
```

Termux сам предупреждает, что это может сломать пакетный `python-pip`.

---

## 4. Установка esptool

Свежий `esptool` через обычный `pip install esptool` упирался в сборку `cryptography`/Rust.

Рабочий вариант:

```bash
python -m pip install --no-cache-dir pyserial reedsolo bitstring ecdsa pyyaml intelhex rich-click click
python -m pip install --no-cache-dir esptool==4.8.1
```

Проверка:

```bash
python -m esptool version
```

Рабочий результат:

```text
esptool.py v4.8.1
4.8.1
```

---

## 5. Патч pyserial для Android

На Android `pyserial 3.5` падал с ошибкой:

```text
ImportError: Sorry: no implementation for your platform ('posix') available
sys.platform = 'android'
```

Исправление: считать `android` Linux-подобной платформой в `list_ports_posix.py`.

Команда патча:

```bash
python - <<'PY'
from pathlib import Path
import serial

p = Path(serial.__file__).parent / "tools" / "list_ports_posix.py"
s = p.read_text()

backup = p.with_suffix(".py.bak")
if not backup.exists():
    backup.write_text(s)

old = "if plat[:5] == 'linux':"
new = "if plat[:5] == 'linux' or plat == 'android':"

if old not in s and new not in s:
    raise SystemExit(f"Не нашёл ожидаемую строку в {p}")

if new not in s:
    s = s.replace(old, new, 1)
    p.write_text(s)
    print("patched:", p)
else:
    print("already patched:", p)
PY
```

После этого:

```bash
python -m esptool version
```

должен показывать версию без падения.

---

## 6. Доступ к `/dev/ttyACM0`

Обычный Termux может не читать `/dev/ttyACM0`, даже если права выставлены:

```bash
su -c 'chmod 666 /dev/ttyACM0'
ls -l /dev/ttyACM0
```

Может быть:

```text
ls: cannot access '/dev/ttyACM0': Permission denied
```

Поэтому `esptool` запускается через `su -c` с Termux-путями:

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; /data/data/com.termux/files/usr/bin/python -m esptool --chip esp32c3 --port /dev/ttyACM0 --baud 115200 chip_id'
```

---

## 7. Полный бэкап flash

Первая попытка полного чтения через stub упала:

```text
A fatal error occurred: Corrupt data, expected 0x1000 bytes but received 0xfee bytes
```

Маленькие области читались нормально. Полный дамп успешно прочитался через `--no-stub`.

Команда полного бэкапа:

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; /data/data/com.termux/files/usr/bin/python -m esptool --chip esp32c3 --port /dev/ttyACM0 --baud 115200 --no-stub read_flash 0x0 0x1000000 /sdcard/Download/x4_backup.bin'
```

Успешный результат:

```text
Read 16777216 bytes at 0x00000000 in 1817.4 seconds (73.9 kbit/s)...
```

Проверка размера и SHA-256:

```bash
su -c 'stat -c "%s" /sdcard/Download/x4_backup.bin'
su -c 'sha256sum /sdcard/Download/x4_backup.bin'
```

Результат:

```text
16777216
ad612140bd8b4db3d8626f2e4fbbdd5c13d01ce4b6f481b3e9d007055f52e3ae  /sdcard/Download/x4_backup.bin
```

---

## 8. Чтение важных маленьких областей

Partition table:

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; /data/data/com.termux/files/usr/bin/python -m esptool --chip esp32c3 --port /dev/ttyACM0 --baud 115200 read_flash 0x8000 0x1000 /sdcard/Download/x4_partitions.bin'
```

`otadata`:

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; /data/data/com.termux/files/usr/bin/python -m esptool --chip esp32c3 --port /dev/ttyACM0 --baud 115200 read_flash 0xe000 0x2000 /sdcard/Download/x4_otadata.bin'
```

Проверка:

```bash
ls -lh /sdcard/Download/x4_partitions.bin /sdcard/Download/x4_otadata.bin
```

Результат:

```text
-rw-rw----. 1 u0_a276 media_rw 8.0K May 28 12:32 /sdcard/Download/x4_otadata.bin
-rw-rw----. 1 u0_a276 media_rw 4.0K May 28 12:32 /sdcard/Download/x4_partitions.bin
```

Если обычный Termux не может читать `/sdcard/Download/...`, скопировать в home можно так:

```bash
cd ~
su -c 'cat /sdcard/Download/x4_partitions.bin' > ~/x4_partitions.bin
su -c 'cat /sdcard/Download/x4_otadata.bin' > ~/x4_otadata.bin
ls -lh ~/x4_partitions.bin ~/x4_otadata.bin
```

---

## 9. Реальная partition table Xteink X4

Парсер:

```bash
python - <<'PY'
from pathlib import Path
import struct

p = Path.home() / "x4_partitions.bin"
data = p.read_bytes()

type_names = {
    0x00: "app",
    0x01: "data",
}

subtype_names = {
    (0x00, 0x00): "factory",
    (0x00, 0x10): "ota_0",
    (0x00, 0x11): "ota_1",
    (0x01, 0x00): "ota",
    (0x01, 0x01): "phy",
    (0x01, 0x02): "nvs",
    (0x01, 0x82): "spiffs",
    (0x01, 0x03): "coredump",
}

for i in range(0, len(data), 32):
    e = data[i:i+32]
    if len(e) < 32:
        continue
    magic, ptype, subtype, offset, size, label, flags = struct.unpack("<HBBLL16sL", e)
    if magic != 0x50AA:
        continue
    label = label.split(b"\0", 1)[0].decode(errors="replace")
    print(f"{label:16} type={type_names.get(ptype,hex(ptype)):5} subtype={subtype_names.get((ptype,subtype),hex(subtype)):8} offset=0x{offset:06x} size=0x{size:06x}")
PY
```

Реальный вывод:

```text
nvs              type=data  subtype=nvs      offset=0x009000 size=0x005000
otadata          type=data  subtype=ota      offset=0x00e000 size=0x002000
app0             type=app   subtype=ota_0    offset=0x010000 size=0x640000
app1             type=app   subtype=ota_1    offset=0x650000 size=0x640000
spiffs           type=data  subtype=spiffs   offset=0xc90000 size=0x360000
coredump         type=data  subtype=coredump offset=0xff0000 size=0x010000
```

Итог:

| Раздел | Роль | Offset | Size |
|---|---:|---:|---:|
| `otadata` | выбор OTA-слота | `0x00e000` | `0x002000` |
| `app0` | `ota_0`, slot 0 | `0x010000` | `0x640000` |
| `app1` | `ota_1`, slot 1 | `0x650000` | `0x640000` |
| `spiffs` | данные | `0xc90000` | `0x360000` |
| `coredump` | core dump | `0xff0000` | `0x010000` |

---

## 10. Установка `otatool.py`

Минимально скачан ESP-IDF sparse checkout:

```bash
cd ~
git clone --depth 1 --filter=blob:none --sparse https://github.com/espressif/esp-idf.git esp-idf-lite
cd esp-idf-lite
git sparse-checkout set components/app_update components/partition_table
```

Проверка:

```bash
ls components/app_update/otatool.py
```

---

## 11. Патч ESP-IDF tools под esptool 4.8.1

Свежий `otatool.py` / `parttool.py` вызывал `esptool` с новыми subcommand-именами:

```text
read-flash
write-flash
erase-region
```

А установленный `esptool 4.8.1` понимает старые:

```text
read_flash
write_flash
erase_region
```

Ошибка была такой:

```text
esptool: error: argument operation: invalid choice: 'read-flash'
```

Патч:

```bash
cd ~/esp-idf-lite

python - <<'PY'
from pathlib import Path

files = [
    Path("components/partition_table/parttool.py"),
    Path("components/app_update/otatool.py"),
]

replacements = {
    "read-flash": "read_flash",
    "write-flash": "write_flash",
    "erase-region": "erase_region",
    "erase-flash": "erase_flash",
    "verify-flash": "verify_flash",
}

for f in files:
    s = f.read_text()
    backup = f.with_suffix(f.suffix + ".bak")
    if not backup.exists():
        backup.write_text(s)

    old = s
    for a, b in replacements.items():
        s = s.replace(a, b)

    f.write_text(s)
    print(f"{f}: changed={s != old}")
PY
```

Проверка без backup/cache:

```bash
grep -R --exclude='*.bak' --exclude-dir='__pycache__' "read-flash\|write-flash\|erase-region\|erase-flash\|verify-flash" -n components/partition_table components/app_update
```

Если вывода нет — патч применился.

---

## 12. Чтение текущего OTA-состояния

Команда:

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; export IDF_PATH=/data/data/com.termux/files/home/esp-idf-lite; cd /data/data/com.termux/files/home/esp-idf-lite; /data/data/com.termux/files/usr/bin/python components/app_update/otatool.py --port /dev/ttyACM0 read_otadata'
```

Рабочий результат:

```text
Running /data/data/com.termux/files/usr/bin/python -m esptool --port /dev/ttyACM0 read_flash 32768 3072 /data/data/com.termux/files/usr/tmp/tmpsg8952hb...
...
Read 3072 bytes at 0x00008000 in 0.3 seconds (93.9 kbit/s)...
...
Running /data/data/com.termux/files/usr/bin/python -m esptool --port /dev/ttyACM0 read_flash 57344 8192 /data/data/com.termux/files/usr/tmp/tmpj2xn6lab...
...
Read 8192 bytes at 0x0000e000 in 0.7 seconds (92.4 kbit/s)...
...
             OTA_SEQ      CRC      |      OTA_SEQ         CRC
Firmware:  0x000002     0x55f63774 |    0xffffffff      0xffffffff
```

Расшифровка:

```text
OTA_SEQ = 0x000002
number_of_ota_slots = 2
slot = (OTA_SEQ - 1) % number_of_ota_slots
slot = (2 - 1) % 2 = 1
```

Значит, текущий активный слот:

```text
slot 1 = app1 = ota_1 = offset 0x650000
```

Вторая копия `0xffffffff` — не ошибка; это стёртый второй сектор `otadata`. Валидная запись есть в первой копии.

---

## 13. Переключение OTA-слота

### Переключить на `app0 / ota_0 / slot 0`

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; export IDF_PATH=/data/data/com.termux/files/home/esp-idf-lite; cd /data/data/com.termux/files/home/esp-idf-lite; /data/data/com.termux/files/usr/bin/python components/app_update/otatool.py --port /dev/ttyACM0 switch_ota_partition --slot 0'
```

После переключения проверить:

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; export IDF_PATH=/data/data/com.termux/files/home/esp-idf-lite; cd /data/data/com.termux/files/home/esp-idf-lite; /data/data/com.termux/files/usr/bin/python components/app_update/otatool.py --port /dev/ttyACM0 read_otadata'
```

Ожидаемо для `slot 0` может появиться `OTA_SEQ = 0x000003`, потому что:

```text
(3 - 1) % 2 = 0
```

### Переключить обратно на `app1 / ota_1 / slot 1`

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; export IDF_PATH=/data/data/com.termux/files/home/esp-idf-lite; cd /data/data/com.termux/files/home/esp-idf-lite; /data/data/com.termux/files/usr/bin/python components/app_update/otatool.py --port /dev/ttyACM0 switch_ota_partition --slot 1'
```

---

## 14. Откат и восстановление

### Обычный откат

Если после переключения слот не загрузился, подключить X4 снова и переключить обратно через `otatool.py`:

```bash
# обратно на slot 1
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; export IDF_PATH=/data/data/com.termux/files/home/esp-idf-lite; cd /data/data/com.termux/files/home/esp-idf-lite; /data/data/com.termux/files/usr/bin/python components/app_update/otatool.py --port /dev/ttyACM0 switch_ota_partition --slot 1'
```

или:

```bash
# на slot 0
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; export IDF_PATH=/data/data/com.termux/files/home/esp-idf-lite; cd /data/data/com.termux/files/home/esp-idf-lite; /data/data/com.termux/files/usr/bin/python components/app_update/otatool.py --port /dev/ttyACM0 switch_ota_partition --slot 0'
```

### Полное восстановление из дампа

Только если нужно вернуть весь flash к состоянию бэкапа:

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; /data/data/com.termux/files/usr/bin/python -m esptool --chip esp32c3 --port /dev/ttyACM0 --baud 115200 --no-stub write_flash 0x0 /sdcard/Download/x4_backup.bin'
```

Полный дамп:

```text
/sdcard/Download/x4_backup.bin
size:   16777216
sha256: ad612140bd8b4db3d8626f2e4fbbdd5c13d01ce4b6f481b3e9d007055f52e3ae
```

---

## 15. Быстрый рабочий набор команд

### Проверка порта

```bash
su -c 'ls -l /dev/ttyACM0'
```

### Проверка чипа

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; /data/data/com.termux/files/usr/bin/python -m esptool --chip esp32c3 --port /dev/ttyACM0 --baud 115200 chip_id'
```

### Прочитать OTA-состояние

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; export IDF_PATH=/data/data/com.termux/files/home/esp-idf-lite; cd /data/data/com.termux/files/home/esp-idf-lite; /data/data/com.termux/files/usr/bin/python components/app_update/otatool.py --port /dev/ttyACM0 read_otadata'
```

### Переключить на slot 0 / app0

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; export IDF_PATH=/data/data/com.termux/files/home/esp-idf-lite; cd /data/data/com.termux/files/home/esp-idf-lite; /data/data/com.termux/files/usr/bin/python components/app_update/otatool.py --port /dev/ttyACM0 switch_ota_partition --slot 0'
```

### Переключить на slot 1 / app1

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; export IDF_PATH=/data/data/com.termux/files/home/esp-idf-lite; cd /data/data/com.termux/files/home/esp-idf-lite; /data/data/com.termux/files/usr/bin/python components/app_update/otatool.py --port /dev/ttyACM0 switch_ota_partition --slot 1'
```

---

## 16. Troubleshooting

### `E: Unable to locate package usbutils`

Не критично. `usbutils` нужен только для `lsusb`. Можно обойтись:

```bash
su -c 'dmesg | tail -120'
su -c 'ls -l /dev/ttyACM* /dev/ttyUSB* 2>/dev/null'
```

### `pip install esptool` падает на `cryptography` / `maturin` / Rust

Ставить `python-cryptography` через Termux:

```bash
pkg install python-cryptography
```

И ставить `esptool==4.8.1`, а не самый новый.

### `pyserial` падает с `sys.platform = android`

Применить патч из раздела 5.

### Обычный Termux не видит `/dev/ttyACM0`

Запускать команды через `su -c` и передавать Termux `PATH`/`LD_LIBRARY_PATH`.

### Длинный `read_flash` падает с `Corrupt data`

Использовать:

```bash
--no-stub
```

Пример:

```bash
su -c 'export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib; /data/data/com.termux/files/usr/bin/python -m esptool --chip esp32c3 --port /dev/ttyACM0 --baud 115200 --no-stub read_flash 0x0 0x1000000 /sdcard/Download/x4_backup.bin'
```

### `otatool.py` вызывает `read-flash`, а esptool ругается

Применить патч из раздела 11.

---

## 17. Важные замечания

1. Не писать вручную в `0xe000`, если работает `otatool.py`.  
   `otadata` — это не просто один байт выбора слота, там есть OTA sequence и CRC.

2. Перед переключением слотов обязательно сохранить полный дамп flash.

3. `slot 0` и `slot 1` в `otatool.py` соответствуют:
   - `slot 0` → `app0` → `ota_0` → offset `0x010000`
   - `slot 1` → `app1` → `ota_1` → offset `0x650000`

4. На момент чтения `read_otadata` активным был:
   - `slot 1`
   - `app1`
   - `ota_1`
   - `OTA_SEQ = 0x000002`

5. Телефон с root подходит для этой задачи, если ядро создаёт `/dev/ttyACM0`. В этом случае ПК не обязателен.

---

## 18. Итоговая короткая формула

Рабочий способ переключения Xteink X4 с Android-телефона:

```text
rooted Android + Termux
→ /dev/ttyACM0
→ esptool 4.8.1
→ pyserial patch
→ ESP-IDF otatool.py + patch read-flash/read_flash
→ read_otadata
→ switch_ota_partition --slot 0/1
```

Проверено на Xteink X4 с ESP32-C3, flash 16 MiB, partition table:

```text
app0 0x010000 size 0x640000
app1 0x650000 size 0x640000
otadata 0x00e000 size 0x002000
```

---

## 19. Автоматизированный скрипт `xteink_flash_android.sh`

С версии 1.1.2 скрипт определяет ESP32-C3/S3 и модель, использует соответствующую разметку и проверяет образы. Старые ручные примеры выше относятся только к C3 X4. Для S3 app1 = `0x7F0000`, размер слота = `0x7E0000`. См. [автоопределение](docs/AUTO-DETECTION.md).

Вместо ручного ввода команд из разделов 3-15 используется bash-скрипт с Python-компаньоном `tools/xteink_probe.py` (оба файла обязательны), который объединяет все наработки и адаптирует логику Windows-флешера (`flash.py`) под Android/Termux.

### Файл

```text
xteink_flash_android.sh
```

### Быстрый старт

```bash
# Первичная установка зависимостей (esptool, pyserial, патч)
./xteink_flash_android.sh --setup

# Обычный запуск
chmod +x xteink_flash_android.sh
./xteink_flash_android.sh
```

Скрипт интерактивно запрашивает порт (по умолчанию `/dev/ttyACM0`) и baud rate (по умолчанию `115200`), затем проверяет окружение и подключение устройства.

### Режимы

| # | Режим | Описание |
|---|---|---|
| 1 | App-only | Прошить `.bin` в выбранный OTA-слот + переключение активного |
| 2 | Full flash | `bootloader.bin` + `partitions.bin` + otadata + app в оба слота |
| 3 | Switch slot | Переключить активный слот без прошивки (запись otadata) |
| 4 | Read status | Прочитать текущее OTA-состояние (ota_seq, CRC, активный слот) |
| 5 | Backup | Полный дамп 16 MiB flash через `--no-stub` |
| 6 | Restore | Восстановление flash из бэкапа |

### Отличия от ручного способа

- **Не нужен `otatool.py` и ESP-IDF** (разделы 10-13). Скрипт генерирует otadata самостоятельно с правильным CRC32:

  ```text
  slot 0: ota_seq=1, CRC=0x4743989A
  slot 1: ota_seq=2, CRC=0x55F63774
  ```

- **Не нужен патч ESP-IDF `read-flash`/`read_flash`** (раздел 11). Скрипт использует `esptool 4.8.1` напрямую с underscore-командами.

- **Все команды через `su -c`** с автоматической передачей `PATH` и `LD_LIBRARY_PATH` Termux.

- **`--no-stub` для операций записи** — надёжность через USB CDC ACM на Android.

- **Патч pyserial** (раздел 5) проверяется и применяется автоматически.

### Что нужно для работы

| Компонент | Назначение |
|---|---|
| `bootloader.bin` | Только для режима Full flash |
| `partitions.bin` | Только для режима Full flash |
| `*.bin` (app прошивка) | Для режимов 1 и 2 |

Файлы должны лежать в том же каталоге, что и скрипт. Скрипт автоматически находит `.bin` файлы и предлагает выбор через меню.

### Структура otadata

Скрипт генерирует otadata (8 KiB = 2 сектора по 4 KiB):

```text
Сектор 0: [ota_seq:4 LE] [padding:28 bytes 0xFF] [crc32:4 LE] [padding:4064 bytes 0xFF]
Сектор 1: все 0xFF (стёртый)
```

Загрузчик ESP32 выбирает слот: `(ota_seq - 1) % 2`.

### Полный flash (режим 2)

Записывает за одну операцию:

| Адрес | Файл |
|---|---|
| `0x000000` | `bootloader.bin` |
| `0x008000` | `partitions.bin` |
| `0x00E000` | сгенерированный otadata |
| `0x010000` | app `.bin` в `app0` |
| `0x650000` | тот же app `.bin` в `app1` |

Оба OTA-слота получают одну прошивку, чтобы загрузчик не ушёл в старую.

### Откат

- **Быстрый**: режим 3 (Switch slot) — переключить на другой слот.
- **Полный**: режим 6 (Restore) — восстановить flash из бэкапа, сделанного режимом 5.

---

## 20. Нативное Android-приложение (APK)

Альтернатива bash-скрипту — нативное Android-приложение на Kotlin с полным портом протокола ROM bootloader ESP32-C3. Не требует Termux, root, esptool или любых других внешних зависимостей.

### Файл проекта

```text
XteinkFlasherAndroid/
```

### Отличия от bash-скрипта

| Характеристика | `xteink_flash_android.sh` | APK-приложение |
|---|---|---|
| Зависимости | Termux + esptool + pyserial + root | Нет (всё встроено) |
| Root | Обязателен | Не требуется |
| USB-доступ | Через `/dev/ttyACM0` + `su -c` | USB Host API (стандартный Android) |
| Протокол | `esptool` (Python) | Прямой ROM bootloader (Kotlin) |
| Интерфейс | CLI (Termux) | Jetpack Compose + Material 3 |
| Прошивка .bin | SAF file picker | SAF file picker |

### Архитектура

```text
app/src/main/kotlin/com/xteink/flasher/
├── esp/              # Протокол ROM bootloader
│   ├── SlipCodec.kt          # SLIP framing (0xC0)
│   ├── EspCommand.kt         # Команды: SYNC, FLASH_BEGIN/DATA/END, READ_REG, SPI_*
│   ├── EspCommandExecutor.kt # Отправка команд, чтение SLIP-ответов
│   ├── EspBootloader.kt      # sync, chip detect, SPI attach, change baud
│   ├── EspFlashWriter.kt     # writeFlash(addr, data) — 1024-byte blocks
│   └── EspFlashReader.kt     # readFlash(addr, size) — SPI_READ, 64-byte chunks
├── flash/            # Логика прошивки
│   ├── FlashConfig.kt        # Адреса/размеры разделов
│   ├── FlashEngine.kt        # 6 режимов прошивки
│   ├── FlashProgress.kt      # Sealed class прогресса
│   └── OtadataBuilder.kt     # Генерация otadata с CRC32
├── usb/              # USB Host API
│   ├── CdcAcmDevice.kt       # CDC ACM bulk transfer
│   ├── UsbDeviceWatcher.kt   # BroadcastReceiver attach/detach
│   └── UsbSerialManager.kt   # Permission, device discovery
├── ui/               # Jetpack Compose UI
│   ├── screens/              # 6 экранов (Connection, Home, Flash, SlotSwitch, OtaStatus, Backup)
│   ├── viewmodel/            # ConnectionViewModel, FlashViewModel
│   ├── components/           # LogViewer, FilePickerButton, SlotSelector
│   └── theme/                # Material 3 dark theme
└── MainActivity.kt   # NavHost routing
```

### Режимы

| # | Режим | Описание |
|---|---|---|
| 1 | App-only | Прошить `.bin` в выбранный OTA-слот + переключение |
| 2 | Full flash | bootloader + partitions + otadata + app в оба слота |
| 3 | Switch slot | **Только переключение слота без файла прошивки** |
| 4 | Read status | Чтение OTA-состояния |
| 5 | Backup | Полный дамп flash |
| 6 | Restore | Восстановление из бэкапа |

### Вход в bootloader

ESP32-C3 USB-JTAG не поддерживает DTR/RTS через CDC ACM. Для входа в bootloader:

1. Зажать кнопку **BOOT** на устройстве
2. Кратко нажать **RESET**
3. Отпустить BOOT
4. Подключить USB в приложении

### Сборка

```cmd
cd XteinkFlasherAndroid
build.bat
```

Или:

```bash
./gradlew assembleDebug
```

### Технические детали протокола

Порт с C# reference implementation (ESPFlasher-X4):

- **SLIP framing**: delimiter `0xC0`, escape `0xDB`, `0xC0 → 0xDB 0xDC`, `0xDB → 0xDB 0xDD`
- **Checksum**: XOR payload bytes from offset 16, init `0xEF`
- **SYNC pattern**: `0x07 0x07 0x12 0x20` + 32× `0x55` (100 retries)
- **Chip detect**: register `0x40001000`, ESP32-C3 magic `0x1B170A0F`
- **Flash block size**: 1024 bytes (ROM bootloader)
- **SPI read chunk**: 64 bytes (ROM limitation, без stub)
- **Otadata**: 8 KB, CRC32 over 4-byte `ota_seq`, `slot = (ota_seq - 1) % 2`

| Слот | ota_seq | CRC |
|---|---:|---|
| `app0` | `1` | `0x4743989A` |
| `app1` | `2` | `0x55F63774` |

