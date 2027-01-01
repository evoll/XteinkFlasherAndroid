# 1.1.8 — device-bound backups

Optional new .xtbackup format (opt-in; raw .bin export remains the default for compatibility). The format contains an 80-byte header followed by exactly 16 MiB raw flash. Header: 8-byte magic XTEINKB1, one-byte model identifier, one-byte chip ID, two reserved zero bytes, uint32 LE raw size, SHA-256 of chip ID and read-only factory MAC, SHA-256 of raw flash. File size: 16,777,296 bytes. Not encrypted, signed, or tamper-proof; identity and hash protect against accidental mix-ups and corruption, not malicious manipulation. Keep private.

Android compares model, raw SHA-256 and eFuse factory identity before writing any flash. Raw legacy BIN files still require explicit user confirmation and structural validation but cannot identify their original device. Damaged diagnostic dumps are retained but normal restore rejects invalid structures.

Factory MAC addresses verified in esptool v4.8.1 [C3](https://github.com/espressif/esptool/blob/v4.8.1/esptool/targets/esp32c3.py) and [S3](https://github.com/espressif/esptool/blob/v4.8.1/esptool/targets/esp32s3.py). No eFuse write is performed. Hardware validation on all four models and Termux package support are pending.
