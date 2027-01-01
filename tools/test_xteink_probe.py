import unittest
import struct
import hashlib
from xteink_probe import MODELS, classify, image, partitions, Probe, GPIO, validate, is_16mib_jedec, prepare_flash, ota_plan, valid_ota_entries, switch_connected, bound_encode, bound_decode, factory_identity, reset_rom
import tempfile
from pathlib import Path

class ProbeTests(unittest.TestCase):
    def test_reset_policy_s3(self):
        class Fake:
            def __init__(self):
                self.events = []
            def read_reg(self, address):
                self.events.append(("read", address))
                return 4 if address == 0x3FCEF14C else 0
            def write_reg(self, address, value, mask=None):
                self.events.append(("write", address, value))
            def hard_reset(self):
                self.events.append(("hard_reset",))
        dev = Fake()
        reset_rom(dev, "X4_PRO")
        self.assertEqual(dev.events, [])
        reset_rom(dev, "X4_CLASSIC", "auto")
        self.assertIn(("hard_reset",), dev.events)
        self.assertFalse(any(x[0] == "write" and x[1] == 0x60008098 for x in dev.events))

    def test_classification(self):
        self.assertEqual(classify("esp32c3", scores=(2,3)), "X3")
        self.assertEqual(classify("esp32c3", scores=(0,0)), "X4")
        self.assertEqual(classify("esp32c3", scores=(1,3)), "UNKNOWN")
        self.assertEqual(classify("esp32s3", touch=True), "X4_PRO")
        self.assertEqual(classify("esp32s3", imu=True), "X4_CLASSIC")
        self.assertEqual(classify("esp32s3"), "UNKNOWN")
        self.assertEqual(classify("esp32s3", b"X4CB02EN"), "X4_PRO")
        with self.assertRaises(ValueError):
            classify("esp32s3", b"X4BB02CN", touch=True)
        with self.assertRaises(ValueError):
            classify("esp32s3", touch=True, imu=True)

    def test_geometry_and_images(self):
        for model, (chip, chip_id, app1, slot_size) in MODELS.items():
            rows = [(1,2,0x9000,0x5000),(1,0,0xE000,0x2000),(0,0x10,0x10000,slot_size),(0,0x11,app1,slot_size)]
            if chip == "esp32s3":
                rows += [(1,0x83,0xFD0000,0x14000),(1,3,0xFE4000,0x1C000)]
            else:
                rows += [(1,0x82,0xC90000,0x360000),(1,3,0xFF0000,0x10000)]
            table = b"".join(struct.pack("<HBBII20x",0x50AA,*row) for row in rows) + b"\xff"*32
            partitions(table, model)
            wrong = "X4_PRO" if chip == "esp32c3" else "X4"
            with self.assertRaises(ValueError):
                partitions(table, wrong)
            header = bytearray(48)
            header[0], header[1], header[12], header[28], header[47] = 0xE9, 1, chip_id, 4, 0xEF
            image(header, model, slot_size)
            bad = bytearray(header)
            bad[32] ^= 1
            with self.assertRaises(ValueError):
                image(bad, model, slot_size)
            with self.assertRaises(ValueError):
                image(header, wrong, slot_size)
            if chip == "esp32s3":
                spiffs = bytearray(table)
                spiffs[4*32+3] = 0x82
                partitions(spiffs, model)
            with tempfile.TemporaryDirectory() as directory:
                path = Path(directory) / 'flash.bin'
                raw = bytearray(b'\xff') * 0x1000000
                raw[:48] = header
                raw[0x8000:0x8000+len(table)] = table
                path.write_bytes(raw)
                with self.assertRaises(ValueError):
                    validate('full', model, path)
                raw[0x10000:0x10030] = header
                raw[app1:app1+48] = header
                path.write_bytes(raw)
                validate('full', model, path)
                with self.assertRaises(ValueError):
                    validate('full', wrong, path)
                raw[app1+12] = MODELS[wrong][1]
                path.write_bytes(raw)
                with self.assertRaises(ValueError):
                    validate('full', model, path)

    def test_ota_transaction_and_verification(self):
        model = "X4_PRO"
        _, chip_id, app1, slot_size = MODELS[model]
        rows = [(1,2,0x9000,0x5000),(1,0,0xE000,0x2000),(0,0x10,0x10000,slot_size),
                (0,0x11,app1,slot_size),(1,0x83,0xFD0000,0x14000),(1,3,0xFE4000,0x1C000)]
        table = (b"".join(struct.pack("<HBBII20x",0x50AA,*row) for row in rows) + b"\xff"*32).ljust(0x1000,b"\xff")
        img = bytearray(48)
        img[0], img[1], img[12], img[28], img[47] = 0xE9,1,chip_id,4,0xEF
        raw = bytearray(b"\xff") * 0x2000
        offset, seq, sector = ota_plan(raw, 0)
        self.assertEqual((offset,seq),(0,1))
        raw[offset:offset+0x1000] = sector
        class Fake:
            FLASH_WRITE_SIZE = 0x400
            def __init__(self):
                self.data = raw.copy()
                self.address = None
                self.corrupt = False
            def read_flash(self, address, length):
                if address == 0x8000: return table
                if address >= app1: return img[address-app1:address-app1+length]
                return self.data[address-0xE000:address-0xE000+length]
            def flash_begin(self, size, address):
                self.address = address
                self.data[address-0xE000:address-0xE000+size] = b"\xff"*size
                return size//self.FLASH_WRITE_SIZE
            def flash_block(self, block, seq):
                pos = self.address - 0xE000 + seq*self.FLASH_WRITE_SIZE
                self.data[pos:pos+len(block)] = block
            def flash_md5sum(self, addr, length):
                return "bad" if self.corrupt else hashlib.md5(self.read_flash(addr,length)).hexdigest()
        fake = Fake()
        switch_connected(fake, model, 1)
        self.assertEqual(fake.address, 0xF000)
        self.assertEqual(fake.data[:0x1000], raw[:0x1000])
        self.assertEqual(max(valid_ota_entries(fake.data))[0], 2)
        fake.corrupt = True
        with self.assertRaises(ValueError):
            switch_connected(fake, model, 1)

    def test_bound_format_and_factory_words(self):
        class Fake:
            def read_reg(self, address):
                return {0x60007044: 0x12345678, 0x60007048: 0x9ABC}[address]
        model = "X4_PRO"
        identity = factory_identity(Fake(), model)
        self.assertEqual(identity, hashlib.sha256(bytes.fromhex("099abc12345678")).digest())
        raw = bytes(0x1000000)
        package = bound_encode(raw, model, identity)
        self.assertEqual(len(package), 16777296)
        self.assertEqual(bound_decode(package, model), (raw, identity))
        with self.assertRaises(ValueError):
            bound_decode(package, "X4_CLASSIC")
        with self.assertRaises(ValueError):
            bound_decode(package[:-1]+b"\x01", model)

    def test_physical_flash_capacity_and_security(self):
        class Fake:
            IS_STUB = False
            secure_download_mode = False
            def __init__(self, flash_id=0x1840EF, flags=0, crypt=0):
                self.id, self.flags, self.crypt = flash_id, flags, crypt
                self.size = None
            def get_security_info(self):
                return {"chip_id": 9, "flags": self.flags, "flash_crypt_cnt": self.crypt}
            def flash_spi_attach(self, arg): pass
            def flash_id(self): return self.id
            def flash_set_parameters(self, size): self.size = size
        for id in (0x1840EF, 0x3840EF):
            self.assertTrue(is_16mib_jedec(id))
            fake = Fake(id)
            prepare_flash(fake, "esp32s3")
            self.assertEqual(fake.size, 0x1000000)
        for fake in (Fake(0x1740EF), Fake(0x1940EF), Fake(0xFFFFFF), Fake(flags=1), Fake(crypt=1)):
            with self.assertRaises(ValueError):
                prepare_flash(fake, "esp32s3")
            self.assertIsNone(fake.size)

    def test_restore_even_when_bus_fails(self):
        class Fake:
            def __init__(self):
                self.regs = {0x3FCDF07C: 3}
                self.writes = []
            def read_reg(self, address):
                return self.regs.get(address, 0)
            def write_reg(self, address, value, mask):
                self.writes.append((address,value,mask))
                self.regs[address] = (self.regs.get(address,0) & ~mask) | (value & mask)
        for chip in ("esp32c3","esp32s3"):
            fake = Fake()
            with self.assertRaises(ValueError):
                Probe(fake, chip).detect()
            self.assertTrue(fake.writes)
            self.assertEqual(fake.regs[GPIO+0x20], 0)
            self.assertTrue(all(v == 0 for k,v in fake.regs.items() if k != 0x3FCDF07C))

if __name__ == "__main__":
    unittest.main()
