# 1.1.9 — Termux safety parity

- OTA switching connects in one ROM session, checks table and target segment boundaries, reads both select sectors, writes only the opposite sector, checks ROM MD5 and rereads the selection before reset.
- Full flash writes bootloader, table and both apps first; OTA selection is updated separately after esptool reports success. Full recovery is not atomic.
- App-only asks whether to activate before writing, keeps ROM active if activation was selected, and switches only after esptool write verification. Legacy raw backup/restore commands remain supported. Bound .xtbackup export is optional by path extension; restore detects the package size then validates header, raw SHA-256, full partition geometry and factory eFuse identity within the same connection before any erase. No eFuse write.
- S3 watchdog reboot is used for new single-session switching and bound restore; real Termux and USB behavior still require device verification.
- Tests use fake ROM and format fixtures, not a physical reader.
