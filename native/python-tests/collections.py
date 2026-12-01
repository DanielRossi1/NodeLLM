import collections
d = collections.deque([1, 2, 3], 3)
d.append(4)
d.appendleft(0)
print(list(d), len(d))
print(d.popleft(), list(d))
od = collections.OrderedDict()
od["b"] = 1
od["a"] = 2
print(list(od.keys()), list(od.items()))
P = collections.namedtuple("P", ["x", "y"])
p = P(1, y=2)
print(p.x, p.y, p)
