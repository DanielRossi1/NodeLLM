import binascii
print(binascii.hexlify(b"\x01\xff"), binascii.unhexlify("41ff"))
print(binascii.b2a_base64(b"hi"), binascii.a2b_base64(b"aGk="))
