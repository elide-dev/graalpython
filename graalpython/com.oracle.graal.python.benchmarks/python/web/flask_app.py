# The Flask application of the suite "web" (.github/elide/web-bench), served by waitress:
#   waitress-serve flask_app:app
# Marshmallow validates the POST body, Jinja2 renders the page, SQLAlchemy's ORM reads the in-memory
# SQLite database.
from flask import Flask, jsonify, render_template, request
from marshmallow import Schema, ValidationError, fields, validate
from sqlalchemy import select

import webdata
import webdb

app = Flask(__name__)
engine, SessionLocal = webdb.setup()


class AddressSchema(Schema):
    street = fields.String(required=True, validate=validate.Length(min=1, max=200))
    city = fields.String(required=True, validate=validate.Length(min=1, max=100))
    zip = fields.String(required=True, validate=validate.Regexp(r"^\d{5}$"))


class ItemSchema(Schema):
    name = fields.String(required=True, validate=validate.Length(min=1, max=100))
    price = fields.Float(required=True, validate=validate.Range(min=0, min_inclusive=False))
    quantity = fields.Integer(required=True, strict=True, validate=validate.Range(min=1, max=1000))
    tags = fields.List(fields.String(), required=True, validate=validate.Length(max=10))
    address = fields.Nested(AddressSchema, required=True)


item_schema = ItemSchema()


@app.get("/plain")
def plain():
    return webdata.PLAIN_TEXT, 200, {"Content-Type": "text/plain; charset=utf-8"}


@app.get("/json")
def json_document():
    return jsonify(webdata.catalogue_document())


@app.post("/echo")
def echo():
    try:
        item = item_schema.load(request.get_json())
    except ValidationError as e:
        return jsonify(detail=e.messages), 422
    item["total"] = round(item["price"] * item["quantity"], 2)
    return jsonify(item)


@app.get("/template")
def template():
    return render_template("items.html", title="Catalogue", items=webdata.catalogue_items())


@app.get("/db")
def db():
    category = request.args["category"]
    with SessionLocal() as session:
        rows = session.scalars(
            select(webdb.Product)
            .where(webdb.Product.category == category)
            .order_by(webdb.Product.id)
            .limit(webdata.DB_LIMIT)
        )
        products = [{"id": p.id, "name": p.name, "price": p.price, "stock": p.stock} for p in rows]
    return jsonify(products=products)
