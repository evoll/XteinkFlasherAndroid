# XteinkFlasher Android

Нативное Android-приложение для прошивки и обслуживания **Xteink X3 / X4** (ESP32-C3) и экспериментальной поддержки **X4 Classic / X4 Pro** (ESP32-S3) через USB-C OTG.  
Протокол ROM bootloader ESP32-C3/S3 реализован на Kotlin. Работает без внешних зависимостей (Termux, esptool, root).

## Поддержка четырёх моделей (ветка разработки 1.1.10)

- По умолчанию модель определяется автоматически: ROM проверяет чип, I²C различает X3/X4 и Classic/Pro, для ESP32-S3 дополнительно считывается восьмисимвольный заводской префикс из eFuse. Неопределённый результат оставляет ручной выбор.
- Classic и Pro используют 16 МиБ flash, app0 `0x10000`, app1 `0x7F0000`, размер слота `0x7E0000`; остальные адреса C3 ниже описывают прежнюю платформу.
- Classic и Pro имеют одинаковую разметку и chip ID. Обнаруженные заводские префиксы `X4BB02CN` (Classic) и `X4CB02EN/CN` (Pro) помогают выбрать профиль; перед записью всё равно проверьте точную модель. Есть пользовательский отчёт об успешном переключении X4 Pro на 1.1.5, с необходимостью принудительного перезапуска Licorice; новые изменения ждут аппаратной проверки. [Метод автоопределения](docs/AUTO-DETECTION.md).
- Backup/Restore: физическая ёмкость 16 МиБ проверяется по JEDEC, сырой BIN сверяется с ROM MD5. Восстановление требует правильной таблицы и образов для чипа. Сохраняйте бэкап только своего экземпляра; NVS содержит персональные данные и калибровки. [Итоговый аудит](docs/FINAL-AUDIT.md).
- USB Serial/JTAG: все четыре модели используют `303A:1001` в режиме прошивки; USB Drive/MSC не является портом прошивки, даже если VID/PID совпадают. В 1.1.4 восстановлена совместимость CDC, исправлен запрос разрешения Android, повторное подключение и диагностика этапов. В 1.1.5 после перезагрузки старый USB-порт закрывается; следующая операция заново открывает актуальный порт и распознаёт уже активный ROM. [Проверка подключения](docs/USB-CONNECTION.md).
- [Подробности, ограничения и план тестирования S3](docs/ESP32-S3.md). Корневой APK пока прежний; тестовые APK собираются в GitHub Actions для PR.

### Этапы повышения надёжности

- [1.1.6](docs/SAFETY-1.1.6.md): строгая проверка ESP-образов, ROM MD5 для каждой записанной области, переключение OTA через один сектор и RTC watchdog для S3.
- [1.1.7](docs/RELIABILITY-1.1.7.md): потоковая буферизация SLIP и устойчивость Android SAF к отсутствующим метаданным.
- [1.1.8](docs/BACKUP-1.1.8.md): опциональный `.xtbackup` с привязкой к физическому ридеру и SHA-256; обычный BIN остаётся по умолчанию.
- [1.1.9](docs/TERMUX-1.1.9.md): parity Termux для OTA и `.xtbackup`.
- [1.1.10](docs/CANCELLATION-1.1.10.md): отмена до начала стирания, блокировка отмены во время разрушительной записи. Не отключайте USB до окончания верификации.

Версия 1.2.0 и слияние в `main` требуют отдельного решения после аппаратных тестов.

## Содержание

- [Возможности](#возможности)
- [Требования](#требования)
- [Сборка](#сборка)
- [Установка и запуск](#установка-и-запуск)
- [Режимы работы](#режимы-работы)
- [Архитектура проекта](#архитектура-проекта)
- [Технологический стек](#технологический-стек)
- [Протокол ESP32-C3 ROM bootloader](#протокол-esp32-c3-rom-bootloader)
- [Автоматический вход в bootloader](#автоматический-вход-в-bootloader)
- [Разделы flash Xteink X4](#разделы-flash-xteink-x4)
- [Otadata](#otadata)
- [USB-совместимость](#usb-совместимость)
- [Troubleshooting](#troubleshooting)
- [Связанные проекты](#связанные-проекты)

---

## Возможности

| # | Режим | Описание |
|---|---|---|
| 1 | **App-only** | Прошивка `.bin` в выбранный OTA-слот + переключение активного |
| 2 | **Full Recovery** | Запись `bootloader.bin` + `partitions.bin` + otadata + app в оба слота |
| 3 | **Switch Slot** | Переключение активного OTA-слота без файла прошивки |
| 4 | **Read OTA Status** | Чтение текущего OTA-состояния (ota_seq, CRC, активный слот) |
| 5 | **Backup** | Полный дамп 16 MiB flash |
| 6 | **Restore** | Восстановление flash из бэкапа |

Дополнительно:
- Автоматический вход в bootloader через DTR/RTS (кнопки на устройстве нажимать не нужно)
- Выбор скорости соединения: `115200`, `230400`, `460800` (по умолчанию), `921600`
- Выбор файла прошивки через Storage Access Framework (SAF)
- Лог операций в реальном времени с цветовой индикацией и кнопкой копирования
- Подтверждение перед опасными операциями (смена слота, восстановление)
- Вычисление SHA-256 при бэкапе

---

## Требования

| Параметр | Значение |
|---|---|
| Android | 8.0+ (API 26) |
| USB | USB Host (OTG) |
| Устройство | X3 / X4 (ESP32-C3), X4 Classic / X4 Pro (ESP32-S3, экспериментально); USB Serial/JTAG VID:PID `0x303A:0x1001`; CDC ACM (не USB Drive/MSC) |
| Кабель | USB-C OTG |
| Root | Не требуется |
| Termux | Не требуется |

---

## Сборка

### Через build.bat (Windows)

```cmd
cd XteinkFlasherAndroid
build.bat
```

Скрипт устанавливает `ANDROID_HOME` и `JAVA_HOME`, затем вызывает Gradle.

### Через Gradle напрямую

```bash
cd XteinkFlasherAndroid
./gradlew assembleDebug
```

Или для release:

```bash
./gradlew assembleRelease
```

### Результат

```text
app/build/outputs/apk/debug/app-debug.apk
```

### Иконка приложения

APK собирается с launcher-иконкой X4 из изображения:

```text
C:/Users/Alexander/OneDrive/Desktop/photo_2026-05-29_07-18-16.jpg
```

Ресурсы иконки:
- `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`
- `app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml`
- `app/src/main/res/mipmap-*/ic_launcher.png`
- `app/src/main/res/mipmap-*/ic_launcher_foreground.png`

### Требования для сборки

| Компонент | Версия |
|---|---|
| JDK | 17 |
| Android SDK | compileSdk 36 |
| Gradle | 8.9 (wrapper) |
| AGP | 8.7.3 |
| Kotlin | 2.1.0 |

---

## Установка и запуск

1. Скопируйте `app-debug.apk` на телефон
2. Разрешите установку из неизвестных источников
3. Установите APK
4. Подключите Xteink X4 через USB-C OTG
5. При появлении диалога «Открыть приложение при подключении USB?» — нажмите «ОК»
6. Или запустите приложение вручную из списка приложений

### Первый запуск

1. На экране **Connection** нажмите **Refresh** для поиска USB-устройств
2. Выберите Xteink X4 (VID:PID `303A:1001`)
3. Выберите скорость. Рекомендуется `460800`; `921600` можно попробовать, если соединение стабильно
4. Нажмите **Connect** — приложение запросит разрешение на доступ к USB
5. После подключения откроется главный экран с 6 режимами

---

## Режимы работы

### 1. App-Only Flash

Записывает файл прошивки `.bin` в выбранный OTA-слот (app0 или app1) и переключает активный слот.

**Файлы:** app `.bin` (выбор через SAF)

**Последовательность:**
1. Подключение → вход в bootloader → sync → смена скорости → SPI attach
2. Запись app в выбранный слот (блоками по 1024 байта)
3. Запись otadata для активации слота
4. Перезагрузка устройства

### 2. Full Recovery

Полное восстановление: bootloader + таблица разделов + otadata + прошивка в оба слота.

**Файлы:** `bootloader.bin`, `partitions.bin`, app `.bin`

**Записывает за одну операцию:**

| Адрес | Файл |
|---|---|
| `0x000000` | `bootloader.bin` |
| `0x008000` | `partitions.bin` |
| `0x00E000` | сгенерированный otadata |
| `0x010000` | app в `app0` |
| `0x650000` | app в `app1` |

Оба слота получают одну прошивку — загрузчик не сможет уйти в старую версию.

### 3. Switch Slot

Переключение активного OTA-слота **без файла прошивки**. После проверки OTA запрашивается перезагрузка; фактический запуск выбранной прошивки необходимо подтвердить на устройстве.

Применение:
- Откат на предыдущую прошивку
- Переключение между двумя уже записанными прошивками

### 4. Read OTA Status

Читает оба сектора раздела `otadata` (8 КиБ), выбирает действительную запись с наибольшим номером и показывает:
- `ota_seq` — номер OTA-последовательности
- `CRC` — сохранённый и ожидаемый
- Активный слот (app0 / app1)
- Адрес активного слота

### 5. Backup Flash

Полный дамп 16 MiB flash через SPI_READ (блоки по 64 байта, без stub).

**Время:** зависит от выбранной скорости USB/ROM bootloader. По умолчанию используется `460800`.

Результат сохраняется через SAF (SaveDocument). После чтения вычисляется SHA-256.

### 6. Restore Flash

Восстановление flash из файла бэкапа. Требует подтверждения (диалог).

После записи выполняется перезагрузка устройства.

---

## Архитектура проекта

```text
app/src/main/kotlin/com/xteink/flasher/
├── MainActivity.kt                # NavHost, маршрутизация экранов
│
├── esp/                           # Протокол ROM bootloader
│   ├── SlipCodec.kt               # SLIP framing (0xC0 delimiter)
│   ├── EspCommand.kt              # Команды, payload builders, парсинг ответов
│   ├── EspCommandExecutor.kt      # Отправка команд, чтение SLIP-ответов, trySync
│   ├── EspBootloader.kt           # sync, chip probe, SPI attach, change baud
│   ├── EspFlashWriter.kt          # writeFlash: FLASH_BEGIN/DATA/END, 1024-byte blocks
│   └── EspFlashReader.kt          # readFlash: SPI_READ, 64-byte chunks
│
├── flash/                         # Логика прошивки
│   ├── FlashConfig.kt             # Адреса и размеры разделов
│   ├── FlashEngine.kt             # 6 режимов прошивки, оркестрация
│   ├── FlashProgress.kt           # Sealed class: Connecting → Syncing → Writing → Complete
│   └── OtadataBuilder.kt          # Генерация/парсинг otadata с CRC32
│
├── usb/                           # USB Host API
│   ├── CdcAcmDevice.kt            # CDC ACM bulk transfer, DTR/RTS, enterBootloader
│   ├── UsbDeviceWatcher.kt        # BroadcastReceiver: USB attach/detach
│   └── UsbSerialManager.kt        # UsbManager, permission, CDC ACM device discovery
│
├── ui/                            # Jetpack Compose UI
│   ├── screens/
│   │   ├── ConnectionScreen.kt    # Список USB-устройств, подключение
│   │   ├── HomeScreen.kt          # 6 карточек режимов
│   │   ├── FlashScreen.kt         # App/full flash: file pickers, slot selector, progress
│   │   ├── SlotSwitchScreen.kt    # Переключение слота с подтверждением
│   │   ├── OtaStatusScreen.kt     # Чтение и отображение OTA-состояния
│   │   └── BackupScreen.kt        # Backup/restore с SAF и подтверждением
│   ├── viewmodel/
│   │   ├── ConnectionViewModel.kt # USB device state, permission, connect/disconnect
│   │   └── FlashViewModel.kt      # Flash operation state, file picking, progress
│   ├── components/
│   │   ├── LogViewer.kt           # Scrollable log с цветовой индикацией
│   │   ├── FilePickerButton.kt    # SAF OpenDocument / CreateDocument
│   │   └── SlotSelector.kt        # Radio buttons: app0 / app1
│   └── theme/
│       ├── Color.kt               # Material 3 dark palette
│       ├── Theme.kt               # MaterialTheme wrapper
│       └── Type.kt                # Monospace typography
│
└── util/                          # Утилиты
    ├── Hex.kt                     # Hex formatting (toHex, toHex08, bytesToHex)
    ├── Logger.kt                   # Ring buffer logger, StateFlow<List<Entry>>
    └── FileUtils.kt               # SAF helpers: getDisplayName, getSize, copyToTempFile
```

---

## Технологический стек

| Слой | Технология |
|---|---|
| UI | Jetpack Compose + Material 3 |
| Навигация | Navigation Compose |
| Состояние | ViewModel + StateFlow |
| Файлы | Storage Access Framework (SAF) |
| USB | Android USB Host API (`UsbManager`, `UsbDeviceConnection`) |
| Протокол | ROM bootloader (чистый Kotlin, без esptool; stub отключён по умолчанию) |
| Язык | Kotlin 2.1.0 |
| Сборка | AGP 8.7.3, Gradle 8.9 |

### Зависимости (app/build.gradle.kts)

```text
androidx.core:core-ktx:1.15.0
androidx.lifecycle:lifecycle-runtime-ktx:2.8.7
androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7
androidx.activity:activity-compose:1.9.3
androidx.navigation:navigation-compose:2.8.5
androidx.compose:compose-bom:2024.12.01
androidx.compose.material3:material3
androidx.compose.material:material-icons-extended
androidx.documentfile:documentfile:1.0.1
```

Никаких внешних библиотек для USB или протокола прошивки не используется.

---

## Протокол ESP32-C3 ROM bootloader

Приложение реализует прямое взаимодействие с ROM bootloader ESP32-C3 без загрузки stub-программы в рабочем режиме. Экспериментальный загрузчик stub оставлен в коде, но отключён по умолчанию: текущая реализация stub запускается, однако не обслуживает все нужные команды flash/read в этом приложении.

### SLIP framing

Каждый пакет оборачивается в SLIP (Serial Line Internet Protocol):

| Байт | Значение |
|---|---|
| `0xC0` | Делитель кадра (начало и конец) |
| `0xDB 0xDC` | Экранирование `0xC0` внутри данных |
| `0xDB 0xDD` | Экранирование `0xDB` внутри данных |

### Формат команды (request)

```text
[direction:1] [command:1] [size:2 LE] [checksum:4 LE] [payload:N]
```

- `direction` = `0x00` (request)
- `checksum` = XOR байтов payload начиная с offset 16, init = `0xEF`

### Формат ответа (response)

```text
[direction:1] [command:1] [size:2 LE] [value:4 LE] [payload:N]
```

- `direction` = `0x01` (response)
- `value` = возвращаемое значение (для READ_REG — содержимое регистра)
- первые 2 байта после ожидаемых данных ответа = `status` и `error_code`
- ROM может добавить ещё 2 зарезервированных байта после статуса

### Команды ROM bootloader

| ID | Команда | Назначение |
|---|---|---|
| `0x02` | FLASH_BEGIN | Начало записи flash (size, blocks, block_size, addr) |
| `0x03` | FLASH_DATA | Блок данных (data + padding до block_size) |
| `0x04` | FLASH_END | Завершение записи (execute: 0=reboot, 1=stay) |
| `0x08` | SYNC | Синхронизация с bootloader |
| `0x0A` | READ_REG | Чтение регистра (chip detect, MAC) |
| `0x0B` | SPI_SET_PARAMS | Параметры flash (size, block, sector, page) |
| `0x0D` | SPI_ATTACH | Подключение к SPI flash |
| `0x0E` | SPI_READ | Чтение flash (без stub, 64 байта за раз) |
| `0x0F` | CHANGE_BAUD | Смена baud rate |

### SYNC-пакет

```text
0x07 0x07 0x12 0x20 0x55 x 32
```

Отправляется до 100 раз с интервалом 10 мс до получения ответа.

### Определение чипа

USB Serial/JTAG VID:PID `303A:1001` определяет тип интерфейса, не чип. Семейство ESP32-C3/S3 определяется по ответу ROM, модель — по аппаратным признакам.

В логе также выводится probe-значение регистра `0x40001000`, например:

```text
Chip: ESP32-C3 (USB Serial/JTAG, probe=0x1B31506F)
```

Для ESP32-C3 это probe-значение не является универсальным chip ID. Поэтому старый вывод `Unknown (0x1B31506F)` вводил в заблуждение и заменён на явное `ESP32-C3`.

### Flash write sequence

1. `FLASH_BEGIN(size, blocks, block_size=1024, addr)` — подготовка области
2. `FLASH_DATA(seq, data)` x N — отправка блоков по 1024 байта
3. `FLASH_END(execute)` — завершение (reboot или stay)

### Flash read sequence (без stub)

Используется `SPI_READ` (0x0E) с порцией 64 байта за запрос. Медленнее, чем stub-чтение, но не требует загрузки дополнительной программы в RAM. Для экрана OTA Status читаются оба сектора `otadata` (8 КиБ).

---

## Автоматический вход в bootloader

Все четыре модели в режиме прошивки используют USB Serial/JTAG (`VID:PID 303A:1001`). Для них используется специальная USB Serial/JTAG reset-последовательность через CDC ACM `SET_CONTROL_LINE_STATE`, совместимая с esptool-js. Нажимать кнопки на устройстве обычно **не нужно**, если USB Serial/JTAG download mode не отключён и текущая прошивка не глушит USB.

### Механизм

USB CDC ACM `SET_CONTROL_LINE_STATE` (request `0x22`) передаёт состояние DTR/RTS во встроенный USB Serial/JTAG контроллер ESP32-C3/S3. Это **не** классическая схема USB-UART, где DTR физически подключён к GPIO9, а RTS к EN.

### Последовательность входа

```text
Шаг 1: DTR=OFF, RTS=OFF (100 мс)
Шаг 2: DTR=ON,  RTS=OFF (100 мс)
Шаг 3: DTR=OFF, RTS=ON
Шаг 4: DTR=OFF, RTS=ON  (повтор)
Шаг 5: DTR=OFF, RTS=OFF (100 мс)
```

### USB control transfer

```text
requestType = 0x21  (OUT | CLASS | INTERFACE)
request     = 0x22  (SET_CONTROL_LINE_STATE)
value       = (DTR ? 0x1 : 0) | (RTS ? 0x2 : 0)
index       = control interface ID
buffer      = null
timeout     = 5000 мс
```

### Реализация

```text
CdcAcmDevice.setDtrRts(dtr, rts)    — отправка control transfer
CdcAcmDevice.enterBootloader()      — USB Serial/JTAG reset-последовательность
FlashEngine.connect()               — вызывает enterBootloader() перед sync
```

---

## Разделы flash Xteink X4

Xteink X4 — ESP32-C3 с 16 MiB flash. Таблица разделов:

| Раздел | Тип | Адрес | Размер |
|---|---|---|---|
| `nvs` | data/nvs | `0x009000` | 20 KB |
| `otadata` | data/ota | `0x00E000` | 8 KB |
| `app0` / `ota_0` | app | `0x010000` | 6400 KB |
| `app1` / `ota_1` | app | `0x650000` | 6400 KB |
| `spiffs` | data/spiffs | `0xC90000` | 3456 KB |
| `coredump` | data/coredump | `0xFF0000` | 64 KB |

Максимальный размер app-прошивки для одного слота: **6 553 600 байт** (`0x640000`).

---

## Otadata

Раздел `otadata` (8 KB = 2 сектора по 4 KB) хранит информацию об активном OTA-слоте.

### Формат

```text
Каждый сектор: [ota_seq:4 LE] [OTA label/state:24] [crc32:4 LE] [padding:4064]
При переключении перезаписывается только сектор, не содержащий последнюю действительную запись.
```

### Алгоритм выбора слота

```text
slot = (ota_seq - 1) % 2
```

### CRC32

CRC считается только по 4 байтам `ota_seq`, как в рабочем Windows-проекте `Xteink_Flasher`:

```text
binascii.crc32(struct.pack("<I", ota_seq), 0xFFFFFFFF)
```

| Слот | ota_seq | CRC |
|---|---|---|
| app0 | 1 | `0x4743989A` |
| app1 | 2 | `0x55F63774` |

### Реализация

`OtadataBuilder.planUpdate(data, slot)` вычисляет следующий номер с правильной чётностью и готовит только один сектор 4 КиБ. Старая действительная запись сохраняется до подтверждения новой. `OtadataBuilder.parse(data)` выбирает действительную запись с наибольшим номером. Запись проверяется ROM MD5 и повторным чтением OTA.

---

## USB-совместимость

### USB device filter

Приложение распознаёт устройства по `device_filter.xml`:

| Описание | VID | PID | Class |
|---|---|---|---|
| ESP32-C3/S3 USB-Serial/JTAG | `0x303A` (12346) | `0x1001` (4097) | — |
| Generic CDC ACM | — | — | `0x02` / sub `0x02` |

### CDC ACM интерфейсы

ESP32-C3 USB-JTAG представляет два интерфейса:

| Интерфейс | Класс | Назначение |
|---|---|---|
| 0 | `0x02` (CDC Control) | Control transfers (DTR/RTS, SET_LINE_CODING) |
| 1 | `0x0A` (CDC Data) | Bulk IN/OUT (данные прошивки) |

### Работа без root

Приложение использует стандартный Android USB Host API:
- `UsbManager.getDeviceList()` — поиск устройств
- `UsbManager.requestPermission()` — запрос доступа
- `UsbDeviceConnection.controlTransfer()` — DTR/RTS
- `UsbDeviceConnection.bulkTransfer()` — данные

Root, `/dev/ttyACM0`, Termux и `su -c` не требуются.

---

## Troubleshooting

### Bootloader sync failed

- Проверьте USB-C OTG кабель
- Отключите и подключите устройство заново
- Убедитесь, что устройство не в состоянии глубокого сна (deep sleep)
- Попробуйте другой USB-порт или OTG-адаптер

### USB device not found

- Проверьте, что Xteink X4 подключён и определён в настройках Android → USB
- Убедитесь, что VID:PID = `303A:1001`
- Нажмите **Refresh** на экране Connection

### controlTransfer failed

- Некоторые устройства/кабели не поддерживают CDC ACM control transfers
- Попробуйте другой кабель (не все USB-C кабели передают все линии)
- Проверьте, что приложение получило разрешение на USB-доступ

### Файл прошивки слишком большой

Максимальный размер: **6 553 600 байт** (`0x640000`) для X3/X4, **8 257 536 байт** (`0x7E0000`) для X4 Classic/Pro.  
Проверьте, что выбран правильный файл (app firmware, а не полный дамп).

### Бэкап занимает очень много времени

Чтение flash без stub использует `SPI_READ` по 64 байта за раз.  
16 MiB в ROM-only режиме читается медленно; при меньшей скорости это может занять десятки минут.

### Приложение не запускается

- Минимум Android 8.0 (API 26)
- Требуется USB Host (OTG) — не все планшеты/телефоны поддерживают
- Убедитесь, что в настройках разрешена установка из неизвестных источников

---

## Связанные проекты

| Проект | Описание |
|---|---|
| `Xteink_Flasher/` | Windows GUI (CustomTkinter + PyInstaller + esptool) |
| [`xteink_flash_android.sh`](xteink_flash_android.sh) | Bash-скрипт для Android/Termux (root), все четыре модели; рядом нужен `tools/xteink_probe.py` |
| `ESPFlasher-X4/` | C# reference implementation (прототип для порта) |


### 1.1.11 — ESP32-S3 reset and USB recovery (hardware validation pending)

- Native USB Serial/JTAG ROM entry uses the ordered DTR/RTS transitions from esptool v4.8.1. ROM SYNC retries reopen the current Android USB port rather than repeatedly using a stale descriptor.
- Disable the RTC watchdog and enable SWD auto-feed for the S3 USB ROM console, following esptool's S3 initialization. On exit, clear forced download, use native RTS reset for high boot strap or RTC watchdog reset for manual low boot strap.
- A failed ROM metadata read can retry once on a fresh verified session **before any flash erase**. After writing the alternate OTA sector, verify both sectors with a ROM MD5 rather than another series of SPI_READ calls. Never retry a destructive write automatically.
- Logs distinguish verified OTA selection from unverified firmware startup. If USB serial is missing, record the Android USB inventory (VID/PID, interface classes, permission) without serial numbers. A reader exposing only mass storage may still require manual ROM entry or a Power restart.
- No changes to partition geometry, stored NVS or filesystem in app-only/switch operations. A real X4 Pro/Classic retest is required; no assertion that a third-party firmware's startup crash has been fixed.


### 1.1.12 — historical reset regression audit

The 1.1.5 hardware report showed connection and slot writes working, with manual restart still required in one direction. 1.1.6 replaced the S3 FLASH_END/RTS path with unconditional watchdog reset. 1.1.11 narrowed watchdog use but still used GPIO0 alone to select it. Upstream esptool chooses the special watchdog reset only for USB-OTG with low strap, not native USB Serial/JTAG. 1.1.12 follows that distinction, initializes USB watchdogs immediately after ROM identification before slow I2C probing, and records the actual ROM console and strap in the log. S3 has an explicitly selectable compatibility reset (FLASH_END + RTS as in 1.1.5) in the app flash/switch confirmation dialog for A/B hardware tests; do not enable by default. Failed operations release stale handles, without an extra reset after a partial write. OTA metadata is checked by ROM MD5 before and after the write; no changes to partition maps, app content, NVS or filesystems. Hardware retest required.

Read-only disconnect now uses the same S3 force-download clearing and transport-aware reset rather than only toggling RTS; disconnect runs on the IO dispatcher. This is separate from the verified-write reset. The retry helper is covered by tests for transient failure, invalid geometry and the single-retry limit.

**Recommended S3 completion:** CrossPoint's [flasher change 917c705](https://github.com/crosspoint-reader/crosspoint-tools/commit/917c705d16d16fdc33004a01c0ab71008517bf64) explicitly skips hard reset for X4 Pro, and the [installation guide](https://crosspoint.kr/en/install) calls for reconnecting USB and holding Power on X4 Pro and Classic. Android therefore defaults to Manual Power for S3, permits one native RTS or 1.1.5 compatibility reset when explicitly selected, and keeps ROM available for repeat work if manual boot is not yet requested. Termux similarly defaults to manual completion; `XTEINK_S3_BOOT_MODE=auto bash xteink_flash_android.sh` opts into native reset for OTA/identity-bound restore. Raw restore remains manual. Neither ROM MD5 nor reset acknowledgment proves that firmware has started. C3 behavior is unchanged.
