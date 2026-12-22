# SQLAlchemy ORM model and in-memory SQLite database of the FastAPI and Flask applications of the
# suite "web". Django uses its own ORM (djangoapp/models.py) with the same table.
#
# The database is SQLite's shared-cache in-memory database, so that every thread of the server sees the
# same tables. The pool is the one SQLAlchemy uses for a database file (QueuePool, connections not tied
# to a thread), and the connection kept by setup() keeps the database alive.
import uuid

from sqlalchemy import Float, Integer, String, create_engine
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column, sessionmaker
from sqlalchemy.pool import QueuePool

import webdata


class Base(DeclarativeBase):
    pass


class Product(Base):
    __tablename__ = "product"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    name: Mapped[str] = mapped_column(String(100))
    category: Mapped[str] = mapped_column(String(20), index=True)
    price: Mapped[float] = mapped_column(Float)
    stock: Mapped[int] = mapped_column(Integer)


_keep_alive = []


def setup():
    name = "webbench-%s" % uuid.uuid4().hex
    engine = create_engine(
        "sqlite:///file:%s?mode=memory&cache=shared&uri=true" % name,
        poolclass=QueuePool,
        connect_args={"check_same_thread": False},
    )
    _keep_alive.append(engine.connect())
    Base.metadata.create_all(engine)
    SessionLocal = sessionmaker(engine)
    with SessionLocal() as session, session.begin():
        session.add_all(
            Product(id=i, name=name, category=category, price=price, stock=stock)
            for i, name, category, price, stock in webdata.PRODUCTS
        )
    return engine, SessionLocal
