import re
print(re.sub(r"(\d+)", r"<\1>", "a12b3"))
m = re.match(r"(a)(b)?", "ac")
print(m.group(1), m.group(2))
print(re.search("z", "abc"))
print(re.compile("x+").sub("-", "axxbx"))
print(re.sub("a", "b", "aXa"))
print(re.match(r"\w+@\w+", "me@host").group(0))
print(re.match("(a+)+$", "aaab") is None)
