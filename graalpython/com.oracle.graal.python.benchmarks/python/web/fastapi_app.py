# The FastAPI application of the suite "web" (.github/elide/web-bench), served by uvicorn:
#   uvicorn fastapi_app:app
# Pydantic models validate the POST body, Jinja2 renders the page, SQLAlchemy's ORM reads the
# in-memory SQLite database (a sync endpoint, which FastAPI runs in its thread pool).
import os
from typing import Annotated

from fastapi import Depends, FastAPI, Request
from fastapi.responses import HTMLResponse, PlainTextResponse
from fastapi.templating import Jinja2Templates
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.orm import Session

import webdata
import webdb

app = FastAPI()
templates = Jinja2Templates(directory=os.path.join(os.path.dirname(os.path.abspath(__file__)), "templates"))
engine, SessionLocal = webdb.setup()


class Address(BaseModel):
    street: str = Field(min_length=1, max_length=200)
    city: str = Field(min_length=1, max_length=100)
    zip: str = Field(pattern=r"^\d{5}$")


class Item(BaseModel):
    name: str = Field(min_length=1, max_length=100)
    price: float = Field(gt=0)
    quantity: int = Field(ge=1, le=1000)
    tags: list[str] = Field(max_length=10)
    address: Address


class ItemOut(Item):
    total: float


class ProductOut(BaseModel):
    id: int
    name: str
    price: float
    stock: int


class Products(BaseModel):
    products: list[ProductOut]


def get_session():
    with SessionLocal() as session:
        yield session


SessionDep = Annotated[Session, Depends(get_session)]


@app.get("/plain", response_class=PlainTextResponse)
async def plain():
    return webdata.PLAIN_TEXT


@app.get("/json")
async def json_document():
    return webdata.catalogue_document()


@app.post("/echo")
async def echo(item: Item) -> ItemOut:
    return ItemOut(**item.model_dump(), total=round(item.price * item.quantity, 2))


@app.get("/template", response_class=HTMLResponse)
async def template(request: Request):
    return templates.TemplateResponse(request, "items.html", {"title": "Catalogue", "items": webdata.catalogue_items()})


@app.get("/db")
def db(category: str, session: SessionDep) -> Products:
    rows = session.scalars(
        select(webdb.Product).where(webdb.Product.category == category).order_by(webdb.Product.id).limit(webdata.DB_LIMIT)
    )
    return Products(products=[ProductOut(id=p.id, name=p.name, price=p.price, stock=p.stock) for p in rows])
