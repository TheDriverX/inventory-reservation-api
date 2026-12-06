#!/usr/bin/env python3
"""Synthetic HTTP walkthrough. Start Compose first; no third-party Python packages needed."""
import json
import os
import urllib.error
import urllib.request
import uuid

BASE = os.environ.get("API_URL", "http://127.0.0.1:8080").rstrip("/")


def request(method, path, body=None, key=None, expected=200):
    headers = {"Content-Type": "application/json"}
    if key:
        headers["Idempotency-Key"] = key
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        response = urllib.request.urlopen(req, timeout=25)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        uuid.UUID(response.headers["X-Request-ID"])
        value = json.load(response)
        assert response.code == expected, (path, response.code, value)
        return value


def main():
    assert request("GET", "/actuator/health")["status"] == "UP"
    product = request("POST", "/api/v1/products", {"name": "Synthetic smoke item", "availableStock": 10}, expected=201)
    key = "smoke-" + str(uuid.uuid4())
    body = {"productId": product["id"], "quantity": 3}
    reservation = request("POST", "/api/v1/reservations", body, key, expected=201)
    assert request("POST", "/api/v1/reservations", body, key)["id"] == reservation["id"]
    path = "/api/v1/reservations/" + reservation["id"]
    assert request("POST", path + "/cancel")["status"] == "CANCELLED"
    assert request("POST", path + "/cancel")["status"] == "CANCELLED"
    assert request("POST", path + "/confirm", expected=409)["code"] == "INVALID_TRANSITION"
    assert request("GET", "/api/v1/products/" + product["id"])["availableStock"] == 10
    events = request("GET", path + "/events")
    assert [event["type"] for event in events] == ["RESERVED", "CANCELLED"], events
    page = request("GET", "/api/v1/products?page=0&size=2")
    assert page["size"] == 2 and len(page["items"]) <= 2
    assert request("GET", "/api/v1/products?size=101", expected=400)["code"] == "INVALID_REQUEST"
    metric = request("GET", "/actuator/metrics/inventory.reservation.requests")
    assert metric["name"] == "inventory.reservation.requests"
    print("PASS: health, create, retry, cancel replay, conflict, restored stock, transactional history, pagination, request IDs, metrics")


if __name__ == "__main__":
    main()
