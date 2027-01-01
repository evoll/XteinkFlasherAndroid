# XteinkFlasherAndroid 1.1.3 — final development audit

Branch: feature/esp32-s3; PR #1; base: 07ea3dc234941c205f387d7906fdfbefba9b3e9b. Previous checkpoint: 46e1c233d08b089e26247435974a5b4065779169. This is a review candidate, not an installed-device validation or production release.

## Geometry (all ranges end exclusive)

| Region | X3 / X4 (C3) | Classic / Pro (S3) |
|---|---|---|
| Full raw flash | 0x0–0x1000000 | 0x0–0x1000000 |
| Bootloader area | 0x0–0x8000 | same |
| Partition table sector | 0x8000–0x9000 | same |
| NVS | 0x9000–0xE000 | same |
| OTA data | 0xE000–0x10000 | same |
| app0 | 0x10000–0x650000 | 0x10000–0x7F0000 |
| app1 | 0x650000–0xC90000 | 0x7F0000–0xFD0000 |
| filesystem | 0xC90000–0xFF0000, SPIFFS 0x82 | 0xFD0000–0xFE4000, SPIFFS 0x82 or LittleFS 0x83 |
| coredump | 0xFF0000–0x1000000 | 0xFE4000–0x1000000 |

Two S3 supplied CSVs are identical. Independent physical Pro dump has SPIFFS rather than LittleFS at the same offset/size. Both recognized variants are checked with all six partition type/subtype/offset/size entries, alignment, boundaries, non-overlap, terminator and MD5 marker where present. The documented C3 layout is confirmed by Escape Hatch's shared X3/X4 partition CSV (not a local real-device dump). Other/custom layouts are not supported by fixed-offset writes. Raw BIN files are not self-identifying at device level: a same-chip/same-geometry file can belong to another reader. Never restore another unit's calibration or NVS.

## Backup / restore
- Both APK and Termux require ROM chip ID, 16 MiB physical JEDEC capacity (0x18/0x38 capacity codes), unrestricted unencrypted ROM; reject secure boot or secure download mode. No eFuse programming.
- Backup reads exactly 16,777,216 bytes at zero, including bootloader, table, NVS, both slots, filesystem and coredump. Device ROM MD5 must equal host MD5 before reporting verified data. SHA-256 is logged. APK reopens the SAF output and compares stored bytes; CLI saves verified temporary file without replacing an existing backup.
- A damaged table/header does not prevent raw backup after capacity/digest checks. A structurally invalid dump remains a diagnostic recovery artifact and is rejected by normal restore.
- Restore requires exact raw length, bootloader/application chip IDs and expected complete partition geometry. Erased slot headers accepted; invalid partial header rejected. The target's own damaged table is not required to match the backup: full recovery can repair it. Full write preserves original bytes; ROM MD5 verification before reset. File headers only prove structural chip compatibility, not firmware integrity or exact device identity, and a digest proves transfer integrity, not model compatibility.
- Flash erasure timeout scales with image size. Read/write range guards prevent crossing 16 MiB. No full erase command is issued during slot switching. The CLI uses esptool 4.8.1 and explicitly keeps bootloader parameters on full restore.
- An unplugged cable, cancelled write or failed verification may leave a partially written device. Do not treat it as successful. Restore only from a verified copy of the exact device.

## USB
All four models use ESP native USB Serial/JTAG 0x303A:0x1001 (decimal 12346:4097) in flashing mode, not a model discriminator. X4 Pro stock USB storage mode separately observed as 303A:4002; firmware can use 303A:1001 for MSC too. Classic/Pro shared USB ID is documented by Papyrix. The APK now requires native VID/PID and CDC ACM control + bulk-in/out data interfaces; generic unrelated CDC/MSC and vendor JTAG endpoints are not selectable. Exit USB Drive/MSC before connecting. USB OTG/DFU and factory locked units are not supported.

## Checks and acceptance
CI: bash syntax, Python tests with synthetic raw full images for all profiles, Kotlin tests against the supplied CSVs and independent Pro SPIFFS map, capacity/packet and detection regression tests, debug APK. Commands:
- `bash -n xteink_flash_android.sh`
- `python3 -m unittest discover -s tools -p 'test_*.py'`
- `java -classpath gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest :app:assembleDebug --no-daemon`

Manual physical acceptance before production: connect each model in normal USB Serial/JTAG mode; confirm ROM chip, I2C evidence, port ID; verify raw backup SHA/ROM MD5 and parse table independently; switch to a known valid slot, app-only flash a correct test image; perform same-unit restore from verified backup, compare digest and reboot; check bad images/alternate layout/MSC are rejected. No physical device testing performed. No root APK replacement, tag, release or merge. Only PR review is prepared.

## Sources
- Supplied CSV fixtures: app/src/test/resources/partitions/.
- C3 common partitions: https://github.com/crosspoint-reader/escape-hatch/blob/ac0da512ed42e1667081b4460d060cc3a1756b4c/partitions.csv
- Pro stock real-device table: https://github.com/kycube/x4pro-emu/blob/main/docs/device/partitions.md
- Pro USB modes: https://github.com/kycube/x4pro-emu/blob/main/docs/hardware.md
- Classic shared USB identity: https://github.com/bigbag/papyrix-reader/blob/main/docs/x4-classic-specifications.md
- Espressif USB filtering: https://docs.espressif.com/projects/esptool/en/latest/esp32s3/esptool/advanced-options.html
- ROM protocol and JEDEC implementation: https://github.com/espressif/esptool/tree/v4.8.1/esptool ; https://docs.espressif.com/projects/esptool/en/release-v4/esp32s3/advanced-topics/serial-protocol.html
