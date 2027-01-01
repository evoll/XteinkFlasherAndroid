# Automatic reader identification (development 1.1.4)

Both the native APK and renamed Termux entry point `xteink_flash_android.sh` (with `tools/xteink_probe.py`) use actual ROM chip identification and two-pass hardware fingerprinting. Exact model is selected automatically when evidence is conclusive; manual matching-chip selection remains available for damaged, locked, unpowered or unknown revisions. Conflicting positive S3 identities stop operations. A firmware's chip ID and partition table validate geometry, not model.

| Chip | Hardware identification |
|---|---|
| C3 | X3: two passes, at least 2 of BQ27220 0x55 (SOC/voltage), DS3231 0x68 (BCD seconds), QMI8658 0x6B/0x6A (WHO_AM_I=0x05). X4: 0 plausible replies on both healthy bus passes. One or inconsistent score: unknown. |
| S3 | GT911 product-ID register 0x8140 returns ASCII 911 at 0x5D or 0x14 in both passes -> Pro; QMI8658 identity in both passes -> Classic; missing touch alone is never Classic. |

S3 factory prefix is independently read from eFuse BLOCK_USR_DATA shadow registers 0x6000707C and 0x60007080. Observed prefixes: X4BB02CN (Classic), X4CB02EN/X4CB02CN (Pro). A valid positive fingerprint conflicting with the prefix blocks operations. If no positive I2C fingerprint, the observed prefix is used but the UI reports that GT911/IMU was not confirmed. The first eight bytes only are retrieved. Classic EN and other prefixes are not assumed.

## USB identity
All four use the native USB Serial/JTAG VID:PID 303A:1001 in flashing mode. It is not a model discriminator. A mass-storage persona can share it; app discovery checks the serial data interfaces (standard CDC preferred, narrowly scoped legacy native fallback). See [connection audit](USB-CONNECTION.md). See [final audit](FINAL-AUDIT.md).

## Electrical constraints
- Pro and Classic share SDA39/SCL38 and GPIO1 (master peripheral power enable, active high). GPIO2 is Pro touch rail enable (active low) or Classic active-low input key. GPIO2 is only pulled low, never driven high. The ROM has no application button handler.
- Temporarily enable these shared/compatible rails on S3, wait 150 ms, probe GT911/QMI identity. No GT911 reset/INT sequence is sent: GPIO10 is Classic display reset. GPIO4, GPIO8/9, GPIO10 are not driven. A silent GT911 remains unconfirmed, not evidence for Classic.
- C3 SDA20/SCL0: GPIO20 doubles as UART0 RX; use the probe only when the ROM console reports native USB Serial/JTAG (not UART0).
- The I2C bus uses temporary GPIO mux selection and output-enable toggling: only low or high impedance, no push-pull high on the bus. Original affected register fields are restored even after NACK/error; restore failure blocks operations until reconnection. These are volatile MMIO writes, NOT eFuse or flash writes. This is an experimental implementation for the four supported Xteink boards, not a generic ESP32 board probe.
- Two passes reduce false identification but X3 with multiple broken peripherals could resemble X4; verify the model before writing firmware. Locked USB devices cannot be probed through ROM.

## Sources
- FreeInk SDK detection and pin maps: https://github.com/Free-Ink/freeink-sdk/blob/45ec66f3e790ed4dff5e0d17ba3063cb96605009/libs/hardware/XteinkDetect/src/XteinkDetect.cpp and https://github.com/Free-Ink/freeink-sdk/blob/45ec66f3e790ed4dff5e0d17ba3063cb96605009/libs/hardware/BoardConfig/include/BoardConfig.h
- ESP-IDF v5.4.2 SoC GPIO and IO_MUX register maps: https://github.com/espressif/esp-idf/tree/v5.4.2/components/soc
- esptool v4.8.1 C3 ROM native USB indicator: https://github.com/espressif/esptool/blob/v4.8.1/esptool/targets/esp32c3.py
- Pro hardware and raw eFuse dump: https://github.com/kycube/x4pro-emu/blob/7df1a46360e16ab9b1165f883572020dbf84b7c9/docs/hardware.md
- Observed Classic CN: https://github.com/crosspoint-reader/crosspoint-tools/issues/56 ; Pro CN: https://github.com/crosspoint-reader/crosspoint-reader/issues/4441

## Verification
CI checks Kotlin classification/firmware geometry, Python classification, geometry and mock restoration, bash syntax and debug APK. Actual GPIO/I2C signals, pin restoration, ROM transport and power sequencing must still be tested on X3, X4, Classic and Pro; only then verify flashing with backups.
