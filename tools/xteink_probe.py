#!/usr/bin/env python3
"""Termux companion: ROM GPIO fingerprint and fail-closed image/layout validation."""
import hashlib
import struct
import sys
import time

GPIO, MUX = 0x60004000, 0x60009000
FLASH_SIZE = 0x1000000
MODELS = {"X3": ("esp32c3", 5, 0x650000, 0x640000),
          "X4": ("esp32c3", 5, 0x650000, 0x640000),
          "X4_CLASSIC": ("esp32s3", 9, 0x7F0000, 0x7E0000),
          "X4_PRO": ("esp32s3", 9, 0x7F0000, 0x7E0000)}
PREFIXES = {b"X4BB02CN": "X4_CLASSIC", b"X4CB02CN": "X4_PRO", b"X4CB02EN": "X4_PRO"}


def classify(chip, prefix=None, scores=None, touch=False, imu=False):
    if chip == "esp32c3":
        if scores and min(scores) >= 2:
            return "X3"
        if scores == (0, 0):
            return "X4"
        return "UNKNOWN"
    factory = PREFIXES.get(prefix)
    live = "X4_PRO" if touch and not imu else "X4_CLASSIC" if imu and not touch else None
    if (touch and imu) or (factory and live and factory != live):
        raise ValueError("Conflicting hardware and factory identity")
    return live or factory or "UNKNOWN"


class RestoreError(RuntimeError):
    pass


class Probe:
    def __init__(self, esp, chip):
        self.esp, self.chip, self.saved = esp, chip, {}

    def write(self, addr, value, mask):
        self.esp.write_reg(addr, value, mask)

    def change(self, addr, mask, value):
        key = (addr, mask)
        if key not in self.saved:
            self.saved[key] = self.esp.read_reg(addr)
        self.write(addr, value, mask)

    @staticmethod
    def bit(pin): return 1 << (pin % 32)
    @staticmethod
    def enable(pin): return GPIO + (0x20 if pin < 32 else 0x2C)

    def drive(self, pin, low):
        self.write(self.enable(pin), self.bit(pin) if low else 0, self.bit(pin))

    def level(self, pin):
        return bool(self.esp.read_reg(GPIO + (0x3C if pin < 32 else 0x40)) & self.bit(pin))

    def prepare(self, pin, high=False):
        bit = self.bit(pin)
        self.change(self.enable(pin), bit, 0)
        self.change(GPIO + (4 if pin < 32 else 0x10), bit, bit if high else 0)
        c3 = self.chip == "esp32c3"
        self.change(GPIO + 0x554 + pin * 4, 0x7FF if c3 else 0xFFF,
                    (128 | (1 << 9)) if c3 else (256 | (1 << 10)))
        self.change(GPIO + 0x74 + pin * 4, 4, 0)
        self.change(MUX + 4 + pin * 4, 0x7380, 0x1200 if high else 0x1300)

    def restore(self):
        enables = [k for k in self.saved if k[0] in (GPIO + 0x20, GPIO + 0x2C)]
        operations = [(a, 0, m) for a, m in enables]
        operations += [(a, self.saved[a, m], m) for a, m in reversed(self.saved) if (a, m) not in enables]
        operations += [(a, self.saved[a, m], m) for a, m in enables]
        failure = None
        for a, v, m in operations:
            try:
                self.write(a, v, m)
            except Exception as exc:
                failure = exc
        if failure is not None:
            raise RestoreError("GPIO restore failed; reconnect before flashing") from failure

    def detect(self):
        try:
            if self.chip == "esp32c3":
                if self.esp.read_reg(0x3FCDF07C) & 255 != 3:
                    raise ValueError("Native USB Serial/JTAG required for C3 GPIO20 probe")
                self.prepare(20)
                self.prepare(0)
                bus = Bus(self, 20, 0)

                def score():
                    soc = bus.read(0x55, 0x2C, 2)
                    mv = bus.read(0x55, 8, 2) if soc and int.from_bytes(soc, "little") <= 100 else None
                    sec = bus.read(0x68, 0)
                    imu = bus.read(0x6B, 0) == b"\x05" or bus.read(0x6A, 0) == b"\x05"
                    return int(mv is not None and 2500 <= int.from_bytes(mv, "little") <= 5000) + int(
                        sec is not None and (sec[0] & 15) <= 9 and ((sec[0] >> 4) & 7) <= 5) + int(imu)

                return (score(), score()), False, False
            self.prepare(1, high=True)
            self.write(self.enable(1), self.bit(1), self.bit(1))
            self.prepare(2)
            self.drive(2, True)
            time.sleep(0.15)
            self.prepare(39)
            self.prepare(38)
            bus = Bus(self, 39, 38)

            def touch():
                return any((bus.read(addr, 0x8140, 4, True) or b"")[:3] == b"911" for addr in (0x5D, 0x14))

            def imu():
                return bus.read(0x6B, 0) == b"\x05" or bus.read(0x6A, 0) == b"\x05"

            t1, i1, t2, i2 = touch(), imu(), touch(), imu()
            return None, t1 and t2, i1 and i2
        finally:
            self.restore()


class Bus:
    def __init__(self, probe, sda, scl):
        self.p, self.sda, self.scl = probe, sda, scl
    def data(self, low): self.p.drive(self.sda, low)
    def clock(self, low):
        self.p.drive(self.scl, low)
        if not low and not self.p.level(self.scl) and not self.p.level(self.scl):
            raise ValueError("I2C clock held low")
    def start(self):
        self.data(False)
        self.clock(False)
        if not self.p.level(self.sda):
            raise ValueError("I2C data held low")
        self.data(True)
        self.clock(True)
    def stop(self):
        self.clock(True)
        self.data(True)
        self.clock(False)
        self.data(False)
    def send(self, value):
        for i in range(7, -1, -1):
            self.data(not (value & (1 << i)))
            self.clock(False)
            self.clock(True)
        self.data(False)
        self.clock(False)
        ack = not self.p.level(self.sda)
        self.clock(True)
        return ack
    def receive(self, ack):
        value = 0
        self.data(False)
        for _ in range(8):
            self.clock(False)
            value = (value << 1) | self.p.level(self.sda)
            self.clock(True)
        self.data(ack)
        self.clock(False)
        self.clock(True)
        self.data(False)
        return value
    def read(self, addr, reg, length=1, wide=False):
        self.start()
        try:
            if not self.send(addr << 1):
                return None
            if wide and not self.send(reg >> 8):
                return None
            if not self.send(reg & 255):
                return None
            self.start()
            if not self.send((addr << 1) | 1):
                return None
            return bytes(self.receive(i + 1 < length) for i in range(length))
        finally:
            self.stop()


def is_16mib_jedec(flash_id):
    return (flash_id & 255) not in (0, 255) and ((flash_id >> 16) & 255) in (0x18, 0x38)


def prepare_flash(esp, chip):
    if esp.IS_STUB or esp.secure_download_mode:
        raise ValueError("Unrestricted ROM mode required")
    info = esp.get_security_info()
    expected = 5 if chip == "esp32c3" else 9
    if info["chip_id"] != expected or info["flags"] & 5 or bin(info["flash_crypt_cnt"]).count("1") % 2:
        raise ValueError("Unsupported secure boot, encrypted flash or chip mismatch")
    esp.flash_spi_attach(0)
    flash_id = esp.flash_id()
    if not is_16mib_jedec(flash_id):
        raise ValueError(f"Expected physical 16 MiB flash, JEDEC ID {flash_id:#x}")
    esp.flash_set_parameters(FLASH_SIZE)


def verify_rom(port, baud, chip, path):
    import esptool
    with open(path, "rb") as f:
        data = f.read(FLASH_SIZE + 1)
    if len(data) != FLASH_SIZE:
        raise ValueError("Backup length must be exactly 16 MiB")
    esp = esptool.detect_chip(port, int(baud), connect_mode="no_reset")
    try:
        if esp.CHIP_NAME != {"esp32c3": "ESP32-C3", "esp32s3": "ESP32-S3"}[chip]:
            raise ValueError("Connected chip changed")
        prepare_flash(esp, chip)
        expected = hashlib.md5(data).hexdigest()
        actual = esp.flash_md5sum(0, FLASH_SIZE).lower()
        if actual != expected:
            raise ValueError("Full flash MD5 mismatch")
        print("Verified ROM MD5:", actual)
        print("SHA-256:", hashlib.sha256(data).hexdigest())
    finally:
        esp._port.close()


def detect(port, baud):
    import esptool
    esp = esptool.detect_chip(port, int(baud))
    try:
        chip = {"ESP32-C3": "esp32c3", "ESP32-S3": "esp32s3"}.get(esp.CHIP_NAME)
        if not chip or esp.IS_STUB or esp.secure_download_mode:
            raise ValueError("Unsupported chip or unavailable ROM probe")
        prepare_flash(esp, chip)
        prefix = None
        if chip == "esp32s3":
            try:
                prefix = struct.pack("<II", esp.read_reg(0x6000707C), esp.read_reg(0x60007080))
            except Exception:
                pass
        try:
            scores, touch, imu = Probe(esp, chip).detect()
        except RestoreError:
            raise
        except Exception as exc:
            print("Hardware probe unavailable:", exc, file=sys.stderr)
            scores, touch, imu = None, False, False
        model = classify(chip, prefix, scores, touch, imu)
        print(f"I2C scores={scores}; GT911={touch}; Classic IMU={imu}", file=sys.stderr)
        print("XTEINK_RESULT", chip, model)
    finally:
        esp._port.close()


def header(data, model):
    _, chip_id, _, _ = MODELS[model]
    if not (len(data) >= 24 and data[0] == 0xE9 and 1 <= data[1] <= 16
            and int.from_bytes(data[12:14], "little") == chip_id and data[23] in (0, 1)):
        raise ValueError("Invalid image header or incompatible chip")


def image(data, model, limit):
    if not 24 <= len(data) <= limit:
        raise ValueError("Invalid image size")
    header(data, model)
    pos, checksum = 24, 0xEF
    for _ in range(data[1]):
        if len(data) - pos < 8:
            raise ValueError("Truncated segment header")
        length = struct.unpack_from("<I", data, pos + 4)[0]
        pos += 8
        if length > len(data) - pos:
            raise ValueError("Truncated segment")
        for value in memoryview(data)[pos:pos+length]:
            checksum ^= value
        pos += length
    pos |= 15
    if pos >= len(data) or data[pos] != checksum:
        raise ValueError("Image checksum mismatch")
    if data[23] == 1:
        end = pos + 1
        if len(data) - end < 32 or hashlib.sha256(data[:end]).digest() != data[end:end+32]:
            raise ValueError("Image SHA-256 mismatch")


def partitions(data, model):
    chip, _, app1, slot_size = MODELS[model]
    if not 32 <= len(data) <= 0x1000 or len(data) % 32:
        raise ValueError("Invalid partition table size")
    parts = []
    terminated = False
    for pos in range(0, len(data), 32):
        row = data[pos:pos+32]
        if row[:2] == b"\xff\xff":
            if any(b != 255 for b in data[pos:]):
                raise ValueError("Invalid partition padding")
            terminated = True
            break
        if row[:2] == b"\xeb\xeb":
            if row[2:16] != b"\xff"*14 or row[16:] != hashlib.md5(data[:pos]).digest() or any(b != 255 for b in data[pos+32:]):
                raise ValueError("Invalid partition MD5 or padding")
            terminated = True
            break
        magic, kind, subtype, offset, size = struct.unpack_from("<HBBII", row)
        if magic != 0x50AA or offset < 0x9000 or not size or offset+size > 0x1000000 or offset % 4096 or size % 4096:
            raise ValueError("Invalid partition entry")
        if any(offset < o+s and o < offset+size for _, _, o, s in parts):
            raise ValueError("Overlapping partitions")
        parts.append((kind, subtype, offset, size))
    required = {(1, 0, 0xE000, 0x2000), (0, 0x10, 0x10000, slot_size), (0, 0x11, app1, slot_size)}
    if not terminated or not required.issubset(parts) or sum(k == 0 and 0x10 <= t <= 0x1F for k,t,_,_ in parts) != 2:
        raise ValueError("OTA layout mismatch")
    common = required | {(1, 2, 0x9000, 0x5000)}
    if chip == "esp32s3":
        expected = [common | {(1, fs, 0xFD0000, 0x14000), (1, 3, 0xFE4000, 0x1C000)} for fs in (0x82, 0x83)]
    else:
        expected = [common | {(1, 0x82, 0xC90000, 0x360000), (1, 3, 0xFF0000, 0x10000)}]
    if not any(len(parts) == len(layout) and set(parts) == layout for layout in expected):
        raise ValueError("Partition layout mismatch")


def validate(kind, model, path):
    with open(path, "rb") as f:
        data = f.read(0x1000001)
    _, _, app1, slot_size = MODELS[model]
    if kind == "partitions":
        partitions(data, model)
    elif kind == "header":
        header(data, model)
    elif kind == "app":
        image(data, model, slot_size)
    elif kind == "bootloader":
        image(data, model, 0x8000)
    elif kind == "full":
        if len(data) != 0x1000000:
            raise ValueError("Backup must be exactly 16 MiB")
        image(data[:0x8000], model, 0x8000)
        partitions(data[0x8000:0x9000], model)
        for offset in (0x10000, app1):
            if data[offset] != 255:
                image(data[offset:offset+slot_size], model, slot_size)
            elif data[offset:offset+24] != b"\xff"*24:
                raise ValueError("Invalid erased app header")
    else:
        raise ValueError("Unknown validation type")


if __name__ == "__main__":
    try:
        if sys.argv[1] == "detect":
            detect(*sys.argv[2:])
        elif sys.argv[1] == "verify":
            verify_rom(*sys.argv[2:])
        else:
            validate(*sys.argv[1:])
    except Exception as exc:
        print("ERROR:", exc, file=sys.stderr)
        sys.exit(1)
