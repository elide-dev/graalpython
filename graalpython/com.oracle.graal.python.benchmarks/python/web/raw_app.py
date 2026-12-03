# A bare ASGI application for the diagnosis of the suite "web" (.github/elide/web-bench --diagnose):
# no framework, so that a row of it measures only the server (uvicorn with its event loop and HTTP
# parser) and, for /thread and /newthread, the hand-off of a request to a thread and back:
#   uvicorn raw_app:app
# /plain      answers in the event loop, as the frameworks' async endpoints do;
# /thread     computes the answer in a pool of one worker thread (as a2wsgi with workers=1 and
#             FastAPI's sync endpoints do: one hand-off to a thread and back per request);
# /newthread  starts a thread per request (as Django's ASGI handler does through asgiref, twice).
import asyncio
import threading
from concurrent.futures import ThreadPoolExecutor

import webdata

_BODY = webdata.PLAIN_TEXT.encode()
_HEADERS = [(b"content-type", b"text/plain; charset=utf-8"), (b"content-length", str(len(_BODY)).encode())]
_NOT_FOUND = b"not found"
_pool = ThreadPoolExecutor(max_workers=1)


def _answer():
    return _BODY


async def _in_new_thread():
    loop = asyncio.get_running_loop()
    future = loop.create_future()

    def run():
        result = _answer()
        loop.call_soon_threadsafe(future.set_result, result)
    threading.Thread(target=run).start()
    return await future


async def app(scope, receive, send):
    if scope["type"] == "lifespan":
        while True:
            message = await receive()
            if message["type"] == "lifespan.startup":
                await send({"type": "lifespan.startup.complete"})
            elif message["type"] == "lifespan.shutdown":
                await send({"type": "lifespan.shutdown.complete"})
                return
    path = scope["path"]
    if path == "/plain":
        body = _BODY
    elif path == "/thread":
        body = await asyncio.get_running_loop().run_in_executor(_pool, _answer)
    elif path == "/newthread":
        body = await _in_new_thread()
    else:
        await send({"type": "http.response.start", "status": 404, "headers": []})
        await send({"type": "http.response.body", "body": _NOT_FOUND})
        return
    await send({"type": "http.response.start", "status": 200, "headers": _HEADERS})
    await send({"type": "http.response.body", "body": body})
