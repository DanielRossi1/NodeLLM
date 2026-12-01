import heapq
h = []
for v in [5, 1, 3]:
    heapq.heappush(h, v)
print(heapq.heappop(h), heapq.heappop(h), h)
items = [3, 1, 2]
heapq.heapify(items)
print(items[0])
