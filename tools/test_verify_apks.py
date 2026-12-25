import io
import struct
import unittest
import zipfile

from verify_apks import validate_elf, verify_native_pages


def elf(loads=((0, 0, 256, 256, 16384),)):
    ident = b"\x7fELF\x02\x01\x01" + bytes(9)
    header = struct.pack("<16sHHIQQQIHHHHHH", ident, 3, 183, 1, 0, 64, 0, 0,
                         64, 56, len(loads), 0, 0, 0)
    segments = b"".join(struct.pack("<IIQQQQQQ", 1, 5, off, addr, 0, filesz, memsz, align)
                        for off, addr, filesz, memsz, align in loads)
    return (header + segments).ljust(512, b"\0")


class PageSizeTests(unittest.TestCase):
    def test_valid_load_segments(self):
        data = elf(((0, 0, 256, 256, 16384), (256, 16640, 64, 64, 16384)))
        validate_elf(io.BytesIO(data), len(data))

    def test_invalid_load_segments(self):
        for segment in [(0, 0, 256, 256, 4096), (0, 0, 256, 256, 24576),
                        (0, 4096, 256, 256, 16384), (0, 0, 256, 128, 16384),
                        (512, 512, 1, 1, 16384)]:
            data = elf((segment,))
            with self.subTest(segment=segment), self.assertRaises(ValueError):
                validate_elf(io.BytesIO(data), len(data))

    def test_malformed_headers(self):
        data = elf()
        for bad in [b"", data[:63], b"BAD!" + data[4:], data[:18] + b"\x28\x00" + data[20:],
                    data[:32] + struct.pack("<Q", 500) + data[40:],
                    data[:64] + struct.pack("<I", 0) + data[68:],
                    data[:54] + struct.pack("<H", 1) + data[56:]]:
            with self.subTest(length=len(bad)), self.assertRaises(ValueError):
                validate_elf(io.BytesIO(bad), len(bad))

    def test_zip_compression_and_abi(self):
        for compression, abi, succeeds in [(zipfile.ZIP_DEFLATED, "arm64-v8a", True),
                                            (zipfile.ZIP_STORED, "arm64-v8a", False),
                                            (zipfile.ZIP_STORED, "armeabi-v7a", True)]:
            with self.subTest(compression=compression, abi=abi):
                buffer = io.BytesIO()
                with zipfile.ZipFile(buffer, "w", compression=compression) as archive:
                    archive.writestr(f"lib/{abi}/libtest.so", elf())
                with zipfile.ZipFile(buffer) as archive:
                    if succeeds:
                        verify_native_pages(archive, abi)
                    else:
                        with self.assertRaises(ValueError):
                            verify_native_pages(archive, abi)

    def test_aligned_stored_library(self):
        buffer = io.BytesIO()
        name = "lib/arm64-v8a/libtest.so"
        padding = (-30 - len(name)) % 16384
        info = zipfile.ZipInfo(name)
        info.extra = struct.pack("<HH", 0xcafe, padding - 4) + bytes(padding - 4)
        with zipfile.ZipFile(buffer, "w") as archive:
            archive.writestr(info, elf())
        with zipfile.ZipFile(buffer) as archive:
            verify_native_pages(archive, "arm64-v8a")

    def test_every_arm64_library_is_checked(self):
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            archive.writestr("lib/arm64-v8a/libgood.so", elf())
            archive.writestr("lib/arm64-v8a/libbad.so", elf(((0, 0, 256, 256, 4096),)))
        with zipfile.ZipFile(buffer) as archive, self.assertRaisesRegex(ValueError, "libbad"):
            verify_native_pages(archive, "arm64-v8a")

    def test_corrupt_compressed_library(self):
        buffer = io.BytesIO()
        name = "lib/arm64-v8a/libtest.so"
        with zipfile.ZipFile(buffer, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            archive.writestr(name, elf())
        data = bytearray(buffer.getvalue())
        data[30 + len(name)] = 0xff
        with zipfile.ZipFile(io.BytesIO(data)) as archive, self.assertRaisesRegex(ValueError, "libtest"):
            verify_native_pages(archive, "arm64-v8a")


if __name__ == "__main__":
    unittest.main()
