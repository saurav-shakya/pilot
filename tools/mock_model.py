#!/usr/bin/env python3
"""A stand-in for the AI model, so the app can be tested end to end with no key or cost.

It speaks both API formats the app uses and plays a fixed script against Demo Shop: search, add
to cart, open the cart, try the PIN field, ask the user, place the order. It checks what the app
sends and saves each screenshot. Run it, then see "Test without a key" in the README.
"""
import base64, json, pathlib, re, sys
from http.server import BaseHTTPRequestHandler, HTTPServer

OUT = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "mock_out")
OUT.mkdir(exist_ok=True)


def find(screen, label):
    m = re.search(r"\[(\d+)\] \w+ \"[^\"\n]*" + re.escape(label), screen)
    return int(m.group(1)) if m else -1


SCRIPT = [
    lambda s: [("open_app", {"name": "demo shop"})],
    lambda s: [("type_text", {"element": find(s, "Search products"), "text": "rice", "submit": True})],
    # A stale tap: the first one redraws the list, so the second number is no longer valid.
    lambda s: [("tap", {"element": find(s, "Add Basmati"), "purpose": "Add basmati rice"}),
               ("tap", {"element": find(s, "Cart"), "purpose": "Open the cart"})],
    lambda s: [("tap", {"element": find(s, "Cart (1)"), "purpose": "Open the cart"})],
    lambda s: [("type_text", {"element": find(s, "Card PIN"), "text": "1234"})],
    lambda s: [("ask_user", {"question": "Please type your card PIN into the shop, then press Done."})],
    lambda s: [("tap", {"element": find(s, "Place order"), "purpose": "Continue"})],
    lambda s: [("finish", {"success": "Order placed" in s, "summary": "Ordered basmati rice in Demo Shop."
                           if "Order placed" in s else "The order page never appeared."})],
]


class Handler(BaseHTTPRequestHandler):
    step = 0

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        claude = self.path.endswith("/v1/messages")
        last = body["messages"][-1]["content"]
        parts = last if isinstance(last, list) else [{"type": "text", "text": last}]
        if len(body["messages"]) <= 2:
            Handler.step = 0
        screen = "\n".join(p["text"] for p in parts if p["type"] == "text")
        results = [p for p in parts if p["type"] == "tool_result"] if claude else \
            [m for m in body["messages"][-6:] if m["role"] == "tool"]
        for p in parts:
            data = p.get("source", {}).get("data") or p.get("image_url", {}).get("url", "").partition(",")[2]
            if data:
                (OUT / f"step{Handler.step}.jpg").write_bytes(base64.b64decode(data))
        print(f"\n=== step {Handler.step}\nresults: {[(r['content'], r.get('is_error')) for r in results]}\n{screen}")
        calls = SCRIPT[min(Handler.step, len(SCRIPT) - 1)](screen)
        print("->", calls, flush=True)
        ids = [f"call_{Handler.step}_{i}" for i in range(len(calls))]
        Handler.step += 1
        if claude:
            reply = {"stop_reason": "tool_use", "usage": {"input_tokens": 100, "output_tokens": 10}, "content": [
                {"type": "tool_use", "id": i, "name": n, "input": a} for i, (n, a) in zip(ids, calls)]}
        else:
            reply = {"choices": [{"finish_reason": "tool_calls", "message": {"role": "assistant", "content": None, "tool_calls": [
                {"id": i, "type": "function", "function": {"name": n, "arguments": json.dumps(a)}} for i, (n, a) in zip(ids, calls)]}}]}
        data = json.dumps(reply).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args):
        pass


print("Mock model on port 8099", flush=True)
HTTPServer(("0.0.0.0", 8099), Handler).serve_forever()
