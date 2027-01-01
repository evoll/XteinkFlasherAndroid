# ESP32-S3 support (1.1.3 development)
 
Auto detect reads the ROM chip, probes I2C hardware and reads an observed S3 eFuse prefix. Inconclusive evidence requires manual selection; verify firmware compatibility in all cases. See [automatic identification](AUTO-DETECTION.md). Classic and Pro share USB identity, ESP32-S3 and identical partition geometry.

| Model | Chip | app0 | app1 | Slot size |
| --- | --- | --- | --- | --- |
| X3 / X4 | ESP32-C3 | 0x10000 | 0x650000 | 0x640000 |
| X4 Classic / X4 Pro | ESP32-S3 | 0x10000 | 0x7F0000 | 0x7E0000 |

Both S3 CSV fixtures are the supplied partition maps in app/src/test/resources/partitions. All profiles use 16 MiB flash, bootloader at 0x0, table at 0x8000, OTA data at 0xE000 (8 KiB). S3 validates all six partition entries before fixed-offset writes; the supplied LittleFS subtype 0x83 and independent stock Pro SPIFFS subtype 0x82 are accepted only at 0xFD0000/0x14000, and the ROM image header chip ID is checked before app/recovery/restore. Full image restore requires exactly 16 MiB; it also validates bootloader, table and populated app headers. Physical capacity is checked through JEDEC RDID and the entire flash compared with ROM MD5 before reboot. See [final audit](FINAL-AUDIT.md).

No C3 RAM stub is uploaded to S3: the ROM slow-read and write commands are used on both chips. ROM reference: [esptool v4.8.1 targets and loader](https://github.com/espressif/esptool/tree/v4.8.1/esptool). Backup remains slow. No physical-device test has been performed; use a verified backup before testing a firmware write, and do not treat this development branch as a production release.

CI: Android checks builds a debug APK and runs JVM tests. Manual acceptance: on each of four models enter download mode via USB, verify chip probe and OTA status, then backup, app-only flash, switch slots, full recovery, restore, and reboot. Test wrong-chip and wrong-layout rejection before writes. Classic/Pro firmware must be selected by the operator.

Base commit: 07ea3dc234941c205f387d7906fdfbefba9b3e9b. Existing root APK remains unchanged. The Termux script is renamed to `xteink_flash_android.sh`, supports both chips and uses `tools/xteink_probe.py`.
