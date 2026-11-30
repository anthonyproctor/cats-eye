"""Test helper: wait until a test server on 127.0.0.1 really answers a connect (1.16.2).

On a busy Mac (and on main's hub too, final-1.16.1), the first TCP connect to a freshly listening loopback port can
stall for 2 to 6 s, so a test that connects with a 5 s timeout straight after starting a server fails on the host,
not on the hub. Tests call warm() right after starting a server; nothing in the product uses it.
"""
import socket
import time


def warm(server, limit=30.0):
    port = getattr(server, "port", None) or server.server_address[1]
    end = time.monotonic() + limit
    while True:
        try:
            socket.create_connection(("127.0.0.1", port), timeout=2).close()
            return
        except OSError:
            if time.monotonic() > end:
                raise
