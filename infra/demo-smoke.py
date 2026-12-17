"""Consume one free demo place and check the signed ticket through the VM gateway."""
import json
import time
import uuid
from datetime import datetime, timedelta, timezone
from urllib.parse import urlencode
from urllib.request import Request, urlopen


def request(path, body=None, **headers):
    data = None
    if body is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(body).encode()
    with urlopen(Request("http://127.0.0.1:18080/public/" + path, data, headers), timeout=20) as response:
        return json.load(response), response.headers


def check_booking():
    offers, _ = request("demo-studio/offerings")
    tour = next(item for item in offers if item["name"] == "Studio Tour")
    offering_id = uuid.UUID(tour["id"])
    now = datetime.now(timezone.utc)
    dates = urlencode({"from": now.isoformat(), "to": (now + timedelta(days=15)).isoformat()})
    slots, _ = request(f"demo-studio/offerings/{offering_id}/availability?{dates}")
    slot = next(item for item in slots["slots"] if item["remainingCapacity"] > 0)
    hold, _ = request("demo-studio/holds", {"slotId": slot["slotId"], "quantity": 1},
                      **{"Idempotency-Key": str(uuid.uuid4())})
    order, headers = request("orders", {
        "holdId": hold["holdId"],
        "customer": {"name": "Demo Guest", "email": f"demo-{uuid.uuid4().hex}@example.com", "phone": None},
        "tiers": [{"name": "Guest", "quantity": 1}],
    }, **{"Idempotency-Key": hold["holdId"]})
    if order["total"] != 0 or not headers.get("X-Order-Token"):
        raise RuntimeError("Expected free checkout with guest access")
    order_id = uuid.UUID(order["id"])
    for _ in range(30):
        receipt, _ = request(f"orders/{order_id}", **{"X-Order-Token": headers["X-Order-Token"]})
        if receipt["status"] == "CONFIRMED" and receipt["tickets"] and receipt["tickets"][0]["qrPayload"]:
            print("Free booking confirmed with QR payload")
            return
        time.sleep(1)
    raise RuntimeError("Ticket not issued within 30 polls")


if __name__ == "__main__":
    check_booking()
