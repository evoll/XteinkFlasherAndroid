# 1.1.6 — safety hardening (PR test build)

- Validate ESP image chip, segment count, bounds, XOR checksum and optional SHA-256 before writes. Trailing vendor metadata is accepted, not authenticated. Chip ID does not distinguish models within a family.
- Verify every Android app/bootloader/partition/OTA write with ROM MD5 before selecting a slot; verify OTA selection by reading both sectors.
- Android OTA update writes only the opposite 4 KiB sector, preserving the newest valid record; sequence increases with slot parity. Full recovery still overwrites both apps and cannot be atomic.
- Fast switch validates target header and segment bounds, not payload checksums on previously installed firmware. A newly flashed file is verified.
- ESP32-S3 reset uses RTC watchdog, with force-download mode cleared; C3 retains previous reset path. A reboot request is not proof of firmware startup. Sources: [S3 target in esptool](https://github.com/espressif/esptool/blob/master/esptool/targets/esp32s3.py), [reset documentation](https://docs.espressif.com/projects/esptool/en/latest/esp32s3/esptool/advanced-options.html).
- Block overlapping Android operations and navigation while flash busy. Warn about overwriting active slot.
- Termux gains full image validation; OTA sector transaction and further CLI safety parity remain a later stage.

## Hardware acceptance, not yet performed
1. On X4 Pro, install InkMod in app1 and Licorice in app0 (prefer inactive slot); switch 1 → 0 → 1 without forced reboot. Capture full logs.
2. On X4 Classic and legacy X3/X4, verify boot and switching in both directions.
3. On all devices, compare known-good backups and verify restore only on the originating reader. Never test destructive interruption on a reader without a recovery plan.
4. Test USB unplug/reconnect and real Android 11–current devices.
