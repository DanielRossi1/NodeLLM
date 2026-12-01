import random
random.seed(42)
a = [random.random() for _ in range(3)]
random.seed(42)
b = [random.random() for _ in range(3)]
print(a == b, all(0 <= x < 1 for x in a))
random.seed(7)
print(1 <= random.randint(1, 6) <= 6, random.choice(["x"]), random.randrange(5, 6))
print(random.uniform(2.0, 2.0))
