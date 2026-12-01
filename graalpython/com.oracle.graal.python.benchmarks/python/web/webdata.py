# Data shared by the three applications of the suite "web" (.github/elide/web-bench) and by the
# driver's content checks, so that every framework serves the same responses.

PLAIN_TEXT = "Hello, World!"

# The catalogue behind /json and /template: 50 items, built into dicts per request.
CATALOGUE = tuple(
    (
        i,
        "Item %03d" % i,
        round(1.5 + i * 0.75, 2),
        ("red", "green", "blue", "<new>", "sale")[i % 5],
        ("small", "medium", "large")[i % 3],
        i % 3 != 0,
        round((i * 37 % 50) / 10, 1),
    )
    for i in range(1, 51)
)


def catalogue_items():
    """The items of the catalogue as a list of dicts, freshly built."""
    return [
        {"id": i, "name": name, "price": price, "tags": [colour, size], "in_stock": in_stock, "rating": rating}
        for i, name, price, colour, size, in_stock, rating in CATALOGUE
    ]


def catalogue_document():
    items = catalogue_items()
    return {
        "count": len(items),
        "in_stock": sum(1 for item in items if item["in_stock"]),
        "total_price": round(sum(item["price"] for item in items), 2),
        "items": items,
    }


# The rows of the database table "product", inserted at start-up. /db?category=books reads a few.
CATEGORIES = ("books", "games", "music", "tools")
PRODUCTS = tuple(
    (i, "Product %03d" % i, CATEGORIES[i % 4], round(2 + (i * 37 % 1000) / 10, 2), i * 7 % 50)
    for i in range(1, 201)
)
DB_CATEGORY = "books"
DB_LIMIT = 5


def expected_db_rows(category=DB_CATEGORY):
    rows = [p for p in PRODUCTS if p[2] == category][:DB_LIMIT]
    return [{"id": i, "name": name, "price": price, "stock": stock} for i, name, _, price, stock in rows]


# The body POSTed to /echo, and what the response must be: the validated fields and their total.
ECHO_INPUT = {
    "name": "Widget",
    "price": 12.5,
    "quantity": 4,
    "tags": ["blue", "small", "sale"],
    "address": {"street": "1 Main Street", "city": "Springfield", "zip": "12345"},
}
ECHO_OUTPUT = dict(ECHO_INPUT, total=50.0)
# Fails validation in every framework (empty name, negative price, zip not five digits).
ECHO_INVALID = {
    "name": "",
    "price": -1,
    "quantity": 4,
    "tags": ["blue"],
    "address": {"street": "1 Main Street", "city": "Springfield", "zip": "1234x"},
}
