import unittest
import struct
from xteink_probe import MODELS, classify, image, partitions, Probe, GPIO, validate, is_16mib_jedec, prepare_flash
import tempfile
from pathlib import Path

class ProbeTests(unittest.TestCase):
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
