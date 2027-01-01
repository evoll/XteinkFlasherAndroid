# USB connection regression audit — 1.1.4

Baseline: original main 07ea3dc234941c205f387d7906fdfbefba9b3e9b; previous development head feb1de53f5237539030938ecb23ceacad7c1d988. A user reported that a reader could not connect, but the model, OS, USB mode and failure stage were not provided. The exact physical cause is unconfirmed.

Confirmed changes compared with main:
- 1.1.3 required VID/PID AND class 2/subclass 2 AND bulk class 10; main used a broader filter. Restore manifest matching for native ESP VID/PID and generic ACM. A single shared runtime descriptor policy selects real serial endpoints, prefers CDC data to vendor bulk, permits native data-only and a narrowly scoped legacy vendor fallback, rejects storage-only, JTAG-only and ambiguous vendor interfaces.
- Android USB permission PendingIntents are mutable so Android can return the device and permission extras; use an explicit application package, per-device request code and bounded wait. Connect also requests permission if absent.
- After ROM reset, allow a missing serial descriptor rather than treating it as changed identity; reject differing known serials or multiple candidates. Wait up to 8 seconds for enumeration, longer when the user must grant permission.
- Original Connect only claimed USB; the new auto-detection performs ROM entry, synchronization and I2C fingerprinting at Connect. UI distinguishes these stages, preserves the cause of failure, auto-selects a single port, refreshes after errors and scrolls on small screens. No writes become available until ROM chip and model are verified or an exact model is manually chosen after chip identification.
- Bound USB input drain and SYNC write timeout to avoid an apparently frozen connection. DTR/RTS sequence unchanged.

## Physical verification required
For each X3, X4, X4 Classic and X4 Pro, on real Android OTG:
1. Connect in serial mode (not USB Drive), ensure enumeration and accept USB permission.
2. Connect; observe ROM entry, sync and hardware detection. If a second USB permission appears, accept it.
3. Confirm chip, model evidence, disconnect/reconnect. For unknown hardware choose the matching model only after chip identification. Test the USB Drive persona is not selected as a serial port.
4. Save the exact UI error, model, Android version, USB VID/PID, and stage if it fails.
5. Before any destructive maintenance, perform and verify a full backup. Existing partition checks are unchanged.

Automated tests cover descriptor selection and serial comparison; they cannot reproduce Android host permissions, device reset or physical I2C behavior.


## Repeat-operation regression — 1.1.5

Physical X4 Pro report from 30 December: GT911 confirmed, ESP32-S3 identified, 16 MiB detected; app0 at 0x10000 and OTA data were written successfully. Subsequent app1 attempt stopped at USB re-enumeration before any app1 write. The report does not establish an eFuse change or an invalid app1 offset.

Root defect in the code: after reboot, the claimed USB handle stayed marked open. DTR/RTS for the next operation used that handle even though firmware may have re-enumerated or hidden the serial interface. 1.1.5 closes the handle after every write-triggered reboot and reacquires the matching current USB serial interface before ROM entry. It tries a short ROM SYNC first (supports manually entered ROM), then DTR/RTS if necessary, and reopens after the reset. A stale reusable ROM session is invalidated on failed chip read. OTA status and backup leave a verified ROM session available. Known serial is cached before detach; model/chip/security/partition validation remains unchanged. Missing serial port or USB Drive mode still requires manual ROM entry or a physical reconnect when the running firmware disables USB Serial/JTAG.

Physical regression scenario: X4 Pro, write valid app0, allow reboot, without restarting Android app select valid app1 binary, write app1, confirm actual boot and OTA status. Repeat with manual ROM entry if the running firmware doesn't expose serial. Do not select mass storage or multiple readers. No success claim for app1 until real-device verification.
