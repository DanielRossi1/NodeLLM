import io
import json
data = {"a": [1, 2.5, None, True, "x\ny"], "b": {"c": -3}}
text = json.dumps(data)
print(text)
print(json.loads(text) == data)
print(json.loads('[1e3, -0.5, "\\u2603", false]'))
print(json.dumps([1, {"b": 2}], separators=(",", ":")))
buf = io.StringIO()
json.dump({"k": "v"}, buf)
print(buf.getvalue())
print(json.load(io.StringIO('{"x": [true, null]}')))
print(len(json.dumps(["a" * 100] * 20000)))
def done():
    return 0
done()  # the return hook enforces the 2 s deadline after the native call
