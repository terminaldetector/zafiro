"""Single-room loopback relay. Only clients understand the encrypted payload."""

import asyncio
import hmac
import logging
import os
import re
from collections import deque
from http import HTTPStatus

from websockets.asyncio.server import ServerConnection, serve as websocket_server
from websockets.exceptions import ConnectionClosed
from websockets.http11 import Request, Response

MAX_BYTES = 48 * 1024
MAX_PEERS = 12
MAX_FRAMES = 24
ALPHABET = re.compile(r"[-_A-Za-z0-9]+")
ROOM = re.compile(r"[0-9a-f]{64}")

# Protocol debug logs may contain the handshake credentials or message bodies.
_silent = logging.Logger("zephyr.mesh")
_silent.disabled = True
_silent.propagate = False


async def _deliver(peer: ServerConnection, message: str) -> None:
    try:
        async with asyncio.timeout(2):
            await peer.send(message)
    except TimeoutError:
        # No per-peer backlog. A stalled receiver must reconnect.
        await peer.close(1013)
    except ConnectionClosed:
        pass


async def _relay(sender: ServerConnection) -> None:
    clock = asyncio.get_running_loop().time
    recent: deque[float] = deque()
    try:
        while True:
            parts = []
            # Count continuation frames too, including empty fragments.
            async for part in sender.recv_streaming():
                now = clock()
                while recent and recent[0] <= now - 1.0:
                    recent.popleft()
                if len(recent) >= MAX_FRAMES:
                    await sender.close(1008)
                    return
                recent.append(now)
                if not isinstance(part, str):
                    await sender.close(1003)
                    return
                parts.append(part)

            message = "".join(parts)
            if not ALPHABET.fullmatch(message):
                await sender.close(1008)
                return
            await asyncio.gather(*(
                _deliver(peer, message)
                for peer in sender.server.connections
                if peer is not sender
            ))
    except ConnectionClosed:
        pass


def serve(room_id: str | None = None, port: int | None = None):
    """Use as an async context manager. Pass port=0 for an ephemeral test port."""
    if room_id is None:
        room_id = os.environ.get("ZEPHYR_ROOM", "")
    if not ROOM.fullmatch(room_id):
        raise ValueError("ZEPHYR_ROOM must be 64 lowercase hexadecimal characters")
    if port is None:
        raw = os.environ.get("PORT", "8787")
        if not re.fullmatch(r"[0-9]{1,5}", raw) or not 1 <= int(raw) <= 65535:
            raise ValueError("PORT must be in 1..65535")
        port = int(raw)
    expected = "Bearer " + room_id

    def authorize(connection: ServerConnection, request: Request) -> Response | None:
        if request.path != "/mesh":
            return connection.respond(HTTPStatus.NOT_FOUND, "Not found\n")
        values = request.headers.get_all("Authorization")
        if len(values) != 1 or not values[0].isascii() or not hmac.compare_digest(values[0], expected):
            return connection.respond(HTTPStatus.UNAUTHORIZED, "Unauthorized\n")
        # Synchronous check before upgrade on the server's single event loop.
        if len(connection.server.connections) >= MAX_PEERS:
            return connection.respond(HTTPStatus.SERVICE_UNAVAILABLE, "Room full\n")
        return None

    return websocket_server(
        _relay, "127.0.0.1", port,
        process_request=authorize,
        compression=None,
        server_header=None,
        open_timeout=5,
        close_timeout=2,
        max_size=MAX_BYTES,
        max_queue=4,
        logger=_silent,
    )


async def main() -> None:
    async with serve() as server:
        await server.serve_forever()


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except ValueError as exc:
        raise SystemExit(str(exc)) from None
    except KeyboardInterrupt:
        pass
