#!/usr/bin/env python3
"""Run against a local, idle demo server. Uses only the Python standard library."""
import concurrent.futures
import json
import sys
import threading
import urllib.error
import urllib.request
import uuid
from collections import Counter

BASE = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080").rstrip("/")
PREFIX = "race-" + uuid.uuid4().hex


def http(method, path, body=None, key=None):
    headers = {"Content-Type": "application/json"}
    if key:
        headers["Idempotency-Key"] = key
    request = urllib.request.Request(BASE + path,
                                     data=json.dumps(body).encode() if body is not None else None,
                                     headers=headers, method=method)
    try:
        response = urllib.request.urlopen(request, timeout=10)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.status, json.load(response)


def request(guest="fake-race-guest"):
    return {"resourceId": "demo-room", "units": 1, "guestReference": guest}


def race(jobs):
    barrier = threading.Barrier(len(jobs), timeout=10)

    def run(job):
        barrier.wait()
        return http("POST", "/api/reservations", job[1], job[0])

    with concurrent.futures.ThreadPoolExecutor(max_workers=len(jobs)) as pool:
        return list(pool.map(run, jobs))


def inventory(expected):
    status, body = http("GET", "/api/inventory/demo-room")
    assert status == 200 and body == {
        "resourceId": "demo-room", "capacity": 2,
        "reserved": expected, "available": 2 - expected
    }, f"Unexpected inventory: {status} {body}. Use an idle server with the default capacity of 2."


def cleanup(results):
    ids = {body["id"] for status, body in results if status in (200, 201)}
    for reservation_id in ids:
        status, body = http("DELETE", "/api/reservations/" + reservation_id)
        assert status == 200 and body["status"] == "CANCELLED"
    inventory(0)


def main():
    inventory(0)
    duplicates = race([(PREFIX + "-duplicate", request()) for _ in range(16)])
    try:
        assert Counter(status for status, _ in duplicates) == {201: 1, 200: 15}, duplicates
        assert len({body["id"] for _, body in duplicates}) == 1
        inventory(1)
        print("duplicate: 1 created, 15 replays, 1 reservation, reserved=1")
    finally:
        cleanup(duplicates)

    sold_out = race([(PREFIX + "-unique-" + str(i), request()) for i in range(16)])
    try:
        assert Counter(status for status, _ in sold_out) == {201: 2, 409: 14}, sold_out
        assert all(body["code"] == "SOLD_OUT" for status, body in sold_out if status == 409)
        inventory(2)
        print("sold-out: 2 created, 14 SOLD_OUT conflicts, reserved=2, available=0")
    finally:
        cleanup(sold_out)

    mismatched = race([(PREFIX + "-mismatch", request("fake-a")),
                       (PREFIX + "-mismatch", request("fake-b"))])
    try:
        assert Counter(status for status, _ in mismatched) == {201: 1, 409: 1}, mismatched
        assert next(body for status, body in mismatched if status == 409)["code"] == "IDEMPOTENCY_MISMATCH"
        inventory(1)
        print("mismatch: 1 created, 1 IDEMPOTENCY_MISMATCH conflict, reserved=1")
    finally:
        cleanup(mismatched)
    print("cleanup: reserved=0, available=2 (key history remains until restart)")


if __name__ == "__main__":
    main()
