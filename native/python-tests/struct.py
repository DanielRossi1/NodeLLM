import struct
b = struct.pack("<hI", -2, 7)
print(b, struct.calcsize("<hI"))
print(struct.unpack("<hI", b), struct.pack(">H", 258))
print(struct.unpack(">f", b"\x3f\x80\x00\x00"))
