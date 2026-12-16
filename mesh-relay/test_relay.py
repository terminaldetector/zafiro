# 保护：未经认证的连接不能加入；密文仅转发给在线的其他设备，且受大小、频率和人数限制。
import asyncio
import os
import unittest
from unittest.mock import patch

from websockets.asyncio.client import connect
from websockets.exceptions import InvalidStatus

import relay

ROOM = "a5" * 32
AUTH = ("Authorization", "Bearer " + ROOM)


class RelayTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.server = await self.enterAsyncContext(relay.serve(ROOM, port=0))
        host, port = self.server.sockets[0].getsockname()
        self.assertEqual(host, "127.0.0.1")
        self.base = f"ws://127.0.0.1:{port}"

    async def join(self, path="/mesh", headers=(AUTH,)):
        return await self.enterAsyncContext(connect(
            self.base + path, additional_headers=headers, proxy=None,
            open_timeout=2, close_timeout=1, compression=None,
        ))

    async def receive(self, client):
        return await asyncio.wait_for(client.recv(), 2)

    async def test_missing_or_malformed_room_fails_closed(self):
        for room in ("", "f" * 63, "A" * 64, "g" * 64, ROOM + "\n"):
            with self.subTest(room_length=len(room)), patch.dict(os.environ, {"ZEPHYR_ROOM": room}):
                with self.assertRaises(ValueError):
                    relay.serve(port=0)

    async def test_rejects_wrong_path_and_ambiguous_credentials_before_upgrade(self):
        for path, headers, status in (
            ("/mesh?token=x", [AUTH], 404),
            ("/mesh/", [AUTH], 404),
            ("/mesh", [], 401),
            ("/mesh", [("Authorization", "Bearer " + "0" * 64)], 401),
            ("/mesh", [AUTH, AUTH], 401),
        ):
            with self.subTest(path=path, header_count=len(headers)):
                with self.assertRaises(InvalidStatus) as caught:
                    await self.join(path, headers)
                self.assertEqual(caught.exception.response.status_code, status)

    async def test_only_other_online_peers_receive_exact_text_without_echo_or_history(self):
        first, second = await self.join(), await self.join()
        await first.send("OLD_")
        self.assertEqual(await self.receive(second), "OLD_")
        last = await self.join()
        body = "aB7-" * (48 * 1024 // 4)
        await second.send(body)
        self.assertEqual(await self.receive(first), body)
        self.assertEqual(await self.receive(last), body)
        await last.send("ACK_")
        self.assertEqual(await self.receive(second), "ACK_")

    async def test_invalid_input_never_reaches_another_device(self):
        listener = await self.join()
        for payload, code in (
            ("", 1008), ("ab==", 1008), ("ab\n", 1008), ("ab+/", 1008),
            ("абв", 1008), (b"AAAA", 1003), ("a" * 49153, 1009),
        ):
            with self.subTest(code=code, size=len(payload)):
                sender = await self.join()
                await sender.send(payload)
                await asyncio.wait_for(sender.wait_closed(), 2)
                self.assertEqual(sender.close_code, code)
        sender = await self.join()
        await sender.send("SAFE")
        self.assertEqual(await self.receive(listener), "SAFE")

    async def test_thirteenth_connection_rejected_until_slot_released(self):
        clients = await asyncio.gather(*(self.join() for _ in range(12)))
        with self.assertRaises(InvalidStatus) as caught:
            await self.join()
        self.assertEqual(caught.exception.response.status_code, 503)
        await clients[0].close()
        await self.join()

    async def test_twenty_fifth_frame_closes_only_its_sender(self):
        sender, receiver, other = await self.join(), await self.join(), await self.join()
        for i in range(25):
            await sender.send(f"AA{i:02d}")
        await asyncio.wait_for(sender.wait_closed(), 2)
        self.assertEqual(sender.close_code, 1008)
        await other.send("SAFE")
        received = [await self.receive(receiver) for _ in range(25)]
        self.assertEqual(received, [f"AA{i:02d}" for i in range(24)] + ["SAFE"])

    async def test_frame_budget_recovers_after_one_second(self):
        sender, receiver = await self.join(), await self.join()
        for _ in range(24):
            await sender.send("AAAA")
        for _ in range(24):
            await self.receive(receiver)
        await asyncio.sleep(1.05)
        await sender.send("NEXT")
        self.assertEqual(await self.receive(receiver), "NEXT")

    async def test_fragmentation_cannot_bypass_frame_limit(self):
        sender = await self.join()
        await sender.send(["a"] * 25)
        await asyncio.wait_for(sender.wait_closed(), 2)
        self.assertEqual(sender.close_code, 1008)


if __name__ == "__main__":
    unittest.main()
