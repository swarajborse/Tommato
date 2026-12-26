#!/usr/bin/env python3
"""Tomato Live HTTP load simulator (Python 3 stdlib only).

Exercises real backend HTTP APIs end-to-end without touching PostgreSQL or Redis directly:
  1. Bootstraps persisted actors & real JWTs via POST /api/eval/actors
  2. Runs periodic rider GPS heartbeats & movement updates (default every 5 seconds)
  3. Runs concurrent order lifecycles: create -> initiate payment -> signed webhook ->
     ACCEPTED -> READY -> async dispatch -> rider offer polling (accept/reject/timeout) ->
     movement pings -> PICKED_UP -> DELIVERED
  4. Spot-checks live SSE streams on GET /api/orders/{id}/track
  5. Writes measured JSON and Markdown performance reports under reports/

Never hardcode secrets: set PAYMENT_WEBHOOK_SECRET in the environment.
"""

from __future__ import annotations

import argparse
import concurrent.futures
import datetime as dt
import hashlib
import hmac
import json
import math
import os
import random
import threading
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any


def utc_now_iso() -> str:
    return dt.datetime.now(dt.timezone.utc).isoformat().replace("+00:00", "Z")


def percentile(values: list[float], pct: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    rank = (len(ordered) - 1) * (pct / 100.0)
    low = int(math.floor(rank))
    high = int(math.ceil(rank))
    if low == high:
        return round(ordered[low], 2)
    weight = rank - low
    return round(ordered[low] * (1.0 - weight) + ordered[high] * weight, 2)


def sign_webhook(secret: str, raw_body: bytes) -> str:
    ts = int(time.time())
    digest = hmac.new(secret.encode("utf-8"), f"{ts}.".encode("utf-8") + raw_body, hashlib.sha256).hexdigest()
    return f"t={ts},v1={digest}"


class MetricsCollector:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self.total_requests = 0
        self.failed_requests = 0
        self.all_latencies_ms: list[float] = []
        self.endpoint_latencies_ms: dict[str, list[float]] = {}
        self.orders_created = 0
        self.orders_delivered = 0
        self.orders_failed = 0
        self.orders_pending = 0
        self.dispatch_ready_to_first_offer_ms: list[float] = []
        self.dispatch_ready_to_assign_ms: list[float] = []
        self.dispatch_post_ready_ms: list[float] = []
        self.offers_seen = 0
        self.offers_accepted = 0
        self.offers_rejected = 0
        self.offers_expired = 0
        self.location_updates_sent = 0
        self.location_updates_failed = 0
        self.sse_streams_checked = 0
        self.sse_events_received = 0
        self.error_samples: list[dict[str, Any]] = []

    def record_http(self, label: str, latency_ms: float, ok: bool, status: int | None = None, detail: str = "") -> None:
        with self._lock:
            self.total_requests += 1
            self.all_latencies_ms.append(latency_ms)
            self.endpoint_latencies_ms.setdefault(label, []).append(latency_ms)
            if not ok:
                self.failed_requests += 1
                if len(self.error_samples) < 25:
                    self.error_samples.append(
                        {
                            "endpoint": label,
                            "status": status,
                            "detail": detail[:180],
                            "timestamp": utc_now_iso(),
                        }
                    )

    def inc(self, attr: str, delta: int = 1) -> None:
        with self._lock:
            setattr(self, attr, getattr(self, attr) + delta)

    def append_metric(self, attr: str, value_ms: float) -> None:
        with self._lock:
            getattr(self, attr).append(value_ms)

    def snapshot(self, start_time: float, end_time: float) -> dict[str, Any]:
        duration_s = max(0.001, end_time - start_time)
        with self._lock:
            total_decisions = self.offers_accepted + self.offers_rejected + self.offers_expired
            acceptance_rate = (self.offers_accepted / total_decisions) if total_decisions > 0 else 0.0
            error_rate = (self.failed_requests / self.total_requests) if self.total_requests > 0 else 0.0
            endpoint_summary = {
                name: {
                    "count": len(vals),
                    "p50_ms": percentile(vals, 50),
                    "p95_ms": percentile(vals, 95),
                    "p99_ms": percentile(vals, 99),
                }
                for name, vals in sorted(self.endpoint_latencies_ms.items())
            }
            return {
                "duration_seconds": round(duration_s, 2),
                "orders_created": self.orders_created,
                "orders_delivered": self.orders_delivered,
                "orders_failed": self.orders_failed,
                "orders_pending": self.orders_pending,
                "orders_failed_or_incomplete": self.orders_failed + self.orders_pending,
                "orders_created_per_sec": round(self.orders_created / duration_s, 3),
                "dispatch_latency_ready_http_ms": {
                    "p50": percentile(self.dispatch_post_ready_ms, 50),
                    "p95": percentile(self.dispatch_post_ready_ms, 95),
                    "p99": percentile(self.dispatch_post_ready_ms, 99),
                },
                "time_ready_to_first_offer_ms": {
                    "count": len(self.dispatch_ready_to_first_offer_ms),
                    "p50": percentile(self.dispatch_ready_to_first_offer_ms, 50),
                    "p95": percentile(self.dispatch_ready_to_first_offer_ms, 95),
                    "p99": percentile(self.dispatch_ready_to_first_offer_ms, 99),
                },
                "time_ready_to_assignment_ms": {
                    "count": len(self.dispatch_ready_to_assign_ms),
                    "p50": percentile(self.dispatch_ready_to_assign_ms, 50),
                    "p95": percentile(self.dispatch_ready_to_assign_ms, 95),
                    "p99": percentile(self.dispatch_ready_to_assign_ms, 99),
                },
                "offers_seen": self.offers_seen,
                "offers_accepted": self.offers_accepted,
                "offers_rejected": self.offers_rejected,
                "offers_expired": self.offers_expired,
                "offer_acceptance_rate": round(acceptance_rate, 4),
                "location_updates_sent": self.location_updates_sent,
                "location_updates_failed": self.location_updates_failed,
                "location_updates_per_sec": round(self.location_updates_sent / duration_s, 3),
                "sse_streams_checked": self.sse_streams_checked,
                "sse_events_received": self.sse_events_received,
                "total_requests": self.total_requests,
                "failed_requests": self.failed_requests,
                "api_error_rate": round(error_rate, 4),
                "latency_ms": {
                    "p50": percentile(self.all_latencies_ms, 50),
                    "p95": percentile(self.all_latencies_ms, 95),
                    "p99": percentile(self.all_latencies_ms, 99),
                },
                "per_endpoint_latency": endpoint_summary,
                "error_samples": list(self.error_samples),
            }


@dataclass
class OrderTrackState:
    order_id: str
    customer_token: str
    restaurant_id: str
    restaurant_token: str
    restaurant_lat: float
    restaurant_lng: float
    delivery_lat: float
    delivery_lng: float
    ready_at: float
    first_offer_recorded: bool = False
    assigned_rider_id: str | None = None
    assigned_at: float | None = None
    stage: str = "READY"
    done_event: threading.Event = field(default_factory=threading.Event)
    failed: bool = False


@dataclass
class RiderState:
    rider_id: str
    token: str
    capacity: int
    lat: float
    lng: float
    lock: threading.Lock = field(default_factory=threading.Lock)
    active_targets: list[tuple[float, float]] = field(default_factory=list)


class TomatoSimulator:
    def __init__(self, args: argparse.Namespace, webhook_secret: str) -> None:
        self.args = args
        self.webhook_secret = webhook_secret
        self.base_url = args.base_url.rstrip("/")
        self.rng = random.Random(args.seed)
        self.metrics = MetricsCollector()
        self.stop_event = threading.Event()
        self.orders_lock = threading.Lock()
        self.orders_by_id: dict[str, OrderTrackState] = {}
        self.seen_offer_decisions: dict[str, str] = {}
        self.known_pending_offers: dict[str, tuple[str, str, float]] = {}  # offer_id -> (order_id, rider_id, expires_epoch)
        self.riders: list[RiderState] = []
        self.restaurants: list[dict[str, Any]] = []
        self.customers: list[dict[str, Any]] = []
        self.sse_threads: list[threading.Thread] = []

    def http_json(
        self,
        label: str,
        method: str,
        path: str,
        body_bytes: bytes | None = None,
        headers: dict[str, str] | None = None,
        timeout: float = 20.0,
        expected_statuses: tuple[int, ...] = (200, 201),
    ) -> tuple[int, dict[str, Any]]:
        url = f"{self.base_url}{path}"
        hdrs = dict(headers or {})
        if body_bytes is not None and "Content-Type" not in hdrs:
            hdrs["Content-Type"] = "application/json"
        req = urllib.request.Request(url, data=body_bytes, method=method, headers=hdrs)
        t0 = time.perf_counter()
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read()
                latency_ms = (time.perf_counter() - t0) * 1000.0
                status = resp.status
                parsed = json.loads(raw.decode("utf-8")) if raw else {}
                ok = status in expected_statuses
                self.metrics.record_http(label, latency_ms, ok, status, "" if ok else raw.decode("utf-8", errors="replace"))
                return status, parsed
        except urllib.error.HTTPError as exc:
            raw = exc.read()
            latency_ms = (time.perf_counter() - t0) * 1000.0
            ok = exc.code in expected_statuses
            detail = raw.decode("utf-8", errors="replace")
            self.metrics.record_http(label, latency_ms, ok, exc.code, "" if ok else detail)
            try:
                parsed = json.loads(detail) if detail else {}
            except ValueError:
                parsed = {}
            return exc.code, parsed
        except Exception as exc:  # noqa: BLE001
            latency_ms = (time.perf_counter() - t0) * 1000.0
            self.metrics.record_http(label, latency_ms, False, None, type(exc).__name__)
            return 0, {}

    def bootstrap_actors(self) -> None:
        payload = {
            "riders": self.args.riders,
            "restaurants": self.args.restaurants,
            "customers": self.args.customers,
            "near": {"lat": self.args.center_lat, "lng": self.args.center_lng},
            "rider_capacity": self.args.rider_capacity,
            "namespace": self.args.namespace,
        }
        status, body = self.http_json(
            "POST /api/eval/actors",
            "POST",
            "/api/eval/actors",
            json.dumps(payload).encode("utf-8"),
            timeout=60.0,
            expected_statuses=(200,),
        )
        if status != 200 or not body.get("data"):
            raise RuntimeError(f"Failed to bootstrap evaluation actors (HTTP {status}). Ensure EVAL_ENABLED=true.")
        data = body["data"]
        self.riders = [
            RiderState(
                rider_id=r["id"],
                token=r["token"],
                capacity=int(r["capacity"]),
                lat=float(r["lat"]),
                lng=float(r["lng"]),
            )
            for r in data["riders"]
        ]
        self.restaurants = data["restaurants"]
        self.customers = data["customers"]

    def _move_towards(self, rider: RiderState, step_fraction: float = 0.35) -> tuple[float, float]:
        with rider.lock:
            if rider.active_targets:
                tlat, tlng = rider.active_targets[0]
                rider.lat = rider.lat + (tlat - rider.lat) * step_fraction
                rider.lng = rider.lng + (tlng - rider.lng) * step_fraction
                if abs(rider.lat - tlat) < 0.0002 and abs(rider.lng - tlng) < 0.0002:
                    rider.active_targets.pop(0)
            else:
                rider.lat += self.rng.uniform(-0.00015, 0.00015)
                rider.lng += self.rng.uniform(-0.00015, 0.00015)
            return round(rider.lat, 6), round(rider.lng, 6)

    def _send_rider_ping(self, rider: RiderState) -> None:
        lat, lng = self._move_towards(rider)
        payload = {"lat": lat, "lng": lng, "accuracy": 6.5}
        status, _ = self.http_json(
            "POST /api/riders/{id}/location",
            "POST",
            f"/api/riders/{rider.rider_id}/location",
            json.dumps(payload).encode("utf-8"),
            headers={"Authorization": f"Bearer {rider.token}"},
            expected_statuses=(200,),
        )
        if status == 200:
            self.metrics.inc("location_updates_sent")
        else:
            self.metrics.inc("location_updates_failed")

    def location_loop(self) -> None:
        interval = max(0.5, float(self.args.location_interval))
        with concurrent.futures.ThreadPoolExecutor(max_workers=min(24, max(4, len(self.riders)))) as pool:
            while not self.stop_event.is_set():
                cycle_start = time.monotonic()
                futures = [pool.submit(self._send_rider_ping, rider) for rider in self.riders]
                concurrent.futures.wait(futures, timeout=max(5.0, interval))
                elapsed = time.monotonic() - cycle_start
                remaining = interval - elapsed
                if remaining > 0:
                    self.stop_event.wait(remaining)

    def _spawn_sse_spot_check(self, order_id: str, customer_token: str) -> None:
        def _run() -> None:
            req = urllib.request.Request(
                f"{self.base_url}/api/orders/{order_id}/track",
                method="GET",
                headers={
                    "Authorization": f"Bearer {customer_token}",
                    "Accept": "text/event-stream",
                },
            )
            t0 = time.perf_counter()
            events_seen = 0
            try:
                with urllib.request.urlopen(req, timeout=max(10.0, float(self.args.duration))) as resp:
                    self.metrics.inc("sse_streams_checked")
                    self.metrics.record_http("GET /api/orders/{id}/track (open)", (time.perf_counter() - t0) * 1000.0, resp.status == 200, resp.status)
                    for raw_line in resp:
                        if self.stop_event.is_set():
                            break
                        line = raw_line.decode("utf-8", errors="replace").strip()
                        if line.startswith("event:"):
                            events_seen += 1
                            self.metrics.inc("sse_events_received")
                        if events_seen >= 20:
                            break
            except Exception as exc:  # noqa: BLE001
                self.metrics.record_http("GET /api/orders/{id}/track (open)", (time.perf_counter() - t0) * 1000.0, False, None, type(exc).__name__)

        thread = threading.Thread(target=_run, daemon=True)
        thread.start()
        self.sse_threads.append(thread)

    def _submit_and_ready_order(self, idx: int) -> None:
        customer = self.customers[idx % len(self.customers)]
        restaurant = self.restaurants[idx % len(self.restaurants)]
        delivery_lat = round(self.args.center_lat + self.rng.uniform(-0.015, 0.015), 6)
        delivery_lng = round(self.args.center_lng + self.rng.uniform(-0.015, 0.015), 6)
        qty = self.rng.randint(1, 3)
        unit_price = self.rng.choice([120.0, 180.0, 250.0, 320.0])
        expected_total = round(qty * unit_price, 2)

        order_req = {
            "restaurant_id": restaurant["id"],
            "items": [{"item_name": f"Sim Dish #{idx + 1}", "quantity": qty, "unit_price": unit_price}],
            "delivery_address": f"Simulation Block {idx + 1}, Tomato City",
            "delivery_latitude": delivery_lat,
            "delivery_longitude": delivery_lng,
            "currency": "INR",
        }
        idem_key = f"sim-{self.args.namespace}-{self.args.seed}-{idx + 1}"
        status, body = self.http_json(
            "POST /api/orders",
            "POST",
            "/api/orders",
            json.dumps(order_req).encode("utf-8"),
            headers={"Authorization": f"Bearer {customer['token']}", "Idempotency-Key": idem_key},
            expected_statuses=(201,),
        )
        if status != 201 or not body.get("data"):
            self.metrics.inc("orders_failed")
            return
        order_id = body["data"]["id"]
        self.metrics.inc("orders_created")

        if idx < self.args.sse_samples:
            self._spawn_sse_spot_check(order_id, customer["token"])

        # Initiate mock payment (Phase 3 contract: payment must exist before webhook succeeds)
        status, _ = self.http_json(
            "POST /api/payments/initiate",
            "POST",
            "/api/payments/initiate",
            json.dumps({"order_id": order_id}).encode("utf-8"),
            headers={"Authorization": f"Bearer {customer['token']}"},
            expected_statuses=(200, 201),
        )
        if status not in (200, 201):
            self.metrics.inc("orders_failed")
            return

        # Signed payment.succeeded webhook
        event_id = f"sim-evt-{self.args.namespace}-{self.args.seed}-{idx + 1}"
        webhook_raw = json.dumps(
            {
                "id": event_id,
                "type": "payment.succeeded",
                "data": {"order_id": order_id, "amount": expected_total, "currency": "INR"},
            },
            separators=(",", ":"),
        ).encode("utf-8")
        sig = sign_webhook(self.webhook_secret, webhook_raw)
        status, _ = self.http_json(
            "POST /api/payments/webhook",
            "POST",
            "/api/payments/webhook",
            webhook_raw,
            headers={"X-Signature": sig},
            expected_statuses=(200,),
        )
        if status != 200:
            self.metrics.inc("orders_failed")
            return

        # Restaurant ACCEPTED
        status, _ = self.http_json(
            "POST /api/orders/{id}/status (ACCEPTED)",
            "POST",
            f"/api/orders/{order_id}/status",
            json.dumps({"status": "ACCEPTED", "reason": "Simulator accepted"}).encode("utf-8"),
            headers={"Authorization": f"Bearer {restaurant['token']}"},
            expected_statuses=(200,),
        )
        if status != 200:
            self.metrics.inc("orders_failed")
            return

        # Restaurant READY (starts async dispatch)
        t_ready_start = time.perf_counter()
        status, _ = self.http_json(
            "POST /api/orders/{id}/status (READY)",
            "POST",
            f"/api/orders/{order_id}/status",
            json.dumps({"status": "READY", "reason": "Simulator marked ready"}).encode("utf-8"),
            headers={"Authorization": f"Bearer {restaurant['token']}"},
            expected_statuses=(200,),
        )
        ready_http_ms = (time.perf_counter() - t_ready_start) * 1000.0
        self.metrics.append_metric("dispatch_post_ready_ms", ready_http_ms)
        if status != 200:
            self.metrics.inc("orders_failed")
            return

        state = OrderTrackState(
            order_id=order_id,
            customer_token=customer["token"],
            restaurant_id=restaurant["id"],
            restaurant_token=restaurant["token"],
            restaurant_lat=float(restaurant["lat"]),
            restaurant_lng=float(restaurant["lng"]),
            delivery_lat=delivery_lat,
            delivery_lng=delivery_lng,
            ready_at=time.monotonic(),
        )
        with self.orders_lock:
            self.orders_by_id[order_id] = state

    def _complete_assigned_order(self, order_state: OrderTrackState, rider: RiderState) -> None:
        with rider.lock:
            rider.active_targets.append((order_state.restaurant_lat, order_state.restaurant_lng))
            rider.active_targets.append((order_state.delivery_lat, order_state.delivery_lng))

        # Send a movement ping before pickup
        self._send_rider_ping(rider)
        status, _ = self.http_json(
            "POST /api/orders/{id}/status (PICKED_UP)",
            "POST",
            f"/api/orders/{order_state.order_id}/status",
            json.dumps({"status": "PICKED_UP", "reason": "Simulator rider picked up"}).encode("utf-8"),
            headers={"Authorization": f"Bearer {rider.token}"},
            expected_statuses=(200,),
        )
        if status != 200:
            order_state.failed = True
            order_state.done_event.set()
            self.metrics.inc("orders_failed")
            return

        self._send_rider_ping(rider)
        status, _ = self.http_json(
            "POST /api/orders/{id}/status (DELIVERED)",
            "POST",
            f"/api/orders/{order_state.order_id}/status",
            json.dumps({"status": "DELIVERED", "reason": "Simulator rider delivered"}).encode("utf-8"),
            headers={"Authorization": f"Bearer {rider.token}"},
            expected_statuses=(200,),
        )
        if status == 200:
            order_state.stage = "DELIVERED"
            self.metrics.inc("orders_delivered")
        else:
            order_state.failed = True
            self.metrics.inc("orders_failed")
        order_state.done_event.set()

    def _poll_rider_offers(self, rider: RiderState, delivery_pool: concurrent.futures.ThreadPoolExecutor) -> None:
        status, body = self.http_json(
            "GET /api/riders/{id}/offers",
            "GET",
            f"/api/riders/{rider.rider_id}/offers",
            headers={"Authorization": f"Bearer {rider.token}"},
            expected_statuses=(200,),
        )
        if status != 200:
            return
        offers = (body.get("data") or {}).get("offers") or []
        current_ids = set()

        for offer in offers:
            offer_id = offer["offer_id"]
            order_id = offer["order_id"]
            attempt_number = int(offer.get("attempt_number", 1))
            current_ids.add(offer_id)

            with self.orders_lock:
                order_state = self.orders_by_id.get(order_id)
                if order_state is None:
                    # READY HTTP response thread has not yet registered tracking state; retry next poll tick.
                    continue
                if not order_state.first_offer_recorded:
                    order_state.first_offer_recorded = True
                    self.metrics.append_metric(
                        "dispatch_ready_to_first_offer_ms",
                        (time.monotonic() - order_state.ready_at) * 1000.0,
                    )
                if offer_id in self.seen_offer_decisions:
                    continue
                self.metrics.inc("offers_seen")
                # Deterministic seeded decision; cap reject/timeout to attempt #1 so orders still converge cleanly
                roll = self.rng.random()
                if attempt_number == 1 and roll < self.args.timeout_rate:
                    self.seen_offer_decisions[offer_id] = "TIMEOUT"
                    self.known_pending_offers[offer_id] = (order_id, rider.rider_id, time.monotonic() + 30.0)
                    continue
                if attempt_number == 1 and roll < (self.args.timeout_rate + self.args.reject_rate):
                    decision = "REJECT"
                else:
                    decision = "ACCEPT"
                self.seen_offer_decisions[offer_id] = decision

            if decision == "REJECT":
                r_status, _ = self.http_json(
                    "POST /api/riders/{id}/offers/{offerId}/reject",
                    "POST",
                    f"/api/riders/{rider.rider_id}/offers/{offer_id}/reject",
                    headers={"Authorization": f"Bearer {rider.token}"},
                    expected_statuses=(200, 409),
                )
                if r_status == 200:
                    self.metrics.inc("offers_rejected")
                elif r_status == 409:
                    self.metrics.inc("offers_expired")
            else:
                a_status, a_body = self.http_json(
                    "POST /api/riders/{id}/offers/{offerId}/accept",
                    "POST",
                    f"/api/riders/{rider.rider_id}/offers/{offer_id}/accept",
                    headers={"Authorization": f"Bearer {rider.token}"},
                    expected_statuses=(200, 409),
                )
                if a_status == 200:
                    self.metrics.inc("offers_accepted")
                    with self.orders_lock:
                        order_state = self.orders_by_id.get(order_id)
                        if order_state:
                            order_state.assigned_rider_id = rider.rider_id
                            order_state.assigned_at = time.monotonic()
                            self.metrics.append_metric(
                                "dispatch_ready_to_assign_ms",
                                (order_state.assigned_at - order_state.ready_at) * 1000.0,
                            )
                    if order_state:
                        delivery_pool.submit(self._complete_assigned_order, order_state, rider)
                else:
                    err_code = ((a_body.get("error") or {}).get("code")) or ""
                    if err_code == "OFFER_EXPIRED":
                        self.metrics.inc("offers_expired")

        # Count intentionally ignored offers once they disappear from the rider's pending list.
        with self.orders_lock:
            to_expire = [
                oid
                for oid, (_, rid, _) in self.known_pending_offers.items()
                if rid == rider.rider_id and oid not in current_ids
            ]
            for oid in to_expire:
                del self.known_pending_offers[oid]
                self.metrics.inc("offers_expired")

    def offer_poll_loop(self, delivery_pool: concurrent.futures.ThreadPoolExecutor) -> None:
        poll_interval = max(0.3, float(self.args.offer_poll_interval))
        with concurrent.futures.ThreadPoolExecutor(max_workers=min(24, max(4, len(self.riders)))) as poll_pool:
            while not self.stop_event.is_set():
                cycle_start = time.monotonic()
                futures = [poll_pool.submit(self._poll_rider_offers, r, delivery_pool) for r in self.riders]
                concurrent.futures.wait(futures, timeout=10.0)
                with self.orders_lock:
                    if len(self.orders_by_id) > 0 and (
                        self.metrics.orders_delivered + self.metrics.orders_failed >= self.args.orders
                    ):
                        break
                remaining = poll_interval - (time.monotonic() - cycle_start)
                if remaining > 0:
                    self.stop_event.wait(remaining)

    def run(self) -> dict[str, Any]:
        start_wall = utc_now_iso()
        start_mono = time.monotonic()
        print(f"[sim] Bootstrapping actors at {self.base_url} (riders={self.args.riders}, restaurants={self.args.restaurants}, customers={self.args.customers}, capacity={self.args.rider_capacity})")
        self.bootstrap_actors()

        delivery_pool = concurrent.futures.ThreadPoolExecutor(max_workers=max(4, self.args.concurrency))
        loc_thread = threading.Thread(target=self.location_loop, daemon=True)
        offer_thread = threading.Thread(target=self.offer_poll_loop, args=(delivery_pool,), daemon=True)
        loc_thread.start()
        offer_thread.start()

        print(f"[sim] Submitting {self.args.orders} orders (concurrency={self.args.concurrency}, seed={self.args.seed}, loc_interval={self.args.location_interval}s)")
        with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, self.args.concurrency)) as order_pool:
            futs = [order_pool.submit(self._submit_and_ready_order, i) for i in range(self.args.orders)]
            concurrent.futures.wait(futs)

        deadline = start_mono + float(self.args.duration)
        while time.monotonic() < deadline:
            with self.orders_lock:
                done_count = self.metrics.orders_delivered + self.metrics.orders_failed
            if done_count >= self.args.orders:
                break
            time.sleep(0.5)

        self.stop_event.set()
        loc_thread.join(timeout=5.0)
        offer_thread.join(timeout=5.0)
        delivery_pool.shutdown(wait=True, cancel_futures=False)
        for t in self.sse_threads:
            t.join(timeout=2.0)

        with self.orders_lock:
            pending = max(0, self.args.orders - (self.metrics.orders_delivered + self.metrics.orders_failed))
            self.metrics.orders_pending = pending

        end_mono = time.monotonic()
        summary = self.metrics.snapshot(start_mono, end_mono)
        report = {
            "generated_at": utc_now_iso(),
            "started_at": start_wall,
            "base_url": self.base_url,
            "config": {
                "riders": self.args.riders,
                "restaurants": self.args.restaurants,
                "customers": self.args.customers,
                "orders": self.args.orders,
                "rider_capacity": self.args.rider_capacity,
                "concurrency": self.args.concurrency,
                "location_interval_seconds": self.args.location_interval,
                "offer_poll_interval_seconds": self.args.offer_poll_interval,
                "duration_limit_seconds": self.args.duration,
                "reject_rate": self.args.reject_rate,
                "timeout_rate": self.args.timeout_rate,
                "sse_samples": self.args.sse_samples,
                "seed": self.args.seed,
                "namespace": self.args.namespace,
            },
            "metrics": summary,
            "disclaimer": (
                "Measured against a single-instance local run using the configured order count. "
                "Do not extrapolate these results as proof of sustained 50,000 orders/day peak production readiness."
            ),
        }
        return report


def write_reports(report: dict[str, Any], report_dir: Path) -> tuple[Path, Path]:
    report_dir.mkdir(parents=True, exist_ok=True)
    stamp = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%d_%H%M%S")
    json_path = report_dir / f"sim_report_{stamp}.json"
    md_path = report_dir / f"sim_report_{stamp}.md"
    json_path.write_text(json.dumps(report, indent=2), encoding="utf-8")

    m = report["metrics"]
    c = report["config"]
    lines = [
        "# Tomato Live Simulator Report",
        "",
        f"- **Generated:** `{report['generated_at']}`",
        f"- **Target URL:** `{report['base_url']}`",
        f"- **Config:** `{c['orders']}` orders, `{c['riders']}` riders (`capacity={c['rider_capacity']}`), `{c['restaurants']}` restaurants, `{c['customers']}` customers, `concurrency={c['concurrency']}`, `location_interval={c['location_interval_seconds']}s`, `seed={c['seed']}`",
        "",
        "## Headline Metrics (Actual Measurements)",
        "",
        "| Metric | Value |",
        "|---|---|",
        f"| Simulation duration | `{m['duration_seconds']} s` |",
        f"| Orders created | `{m['orders_created']}` |",
        f"| Orders delivered | `{m['orders_delivered']}` |",
        f"| Orders failed | `{m['orders_failed']}` |",
        f"| Orders pending (at window end) | `{m['orders_pending']}` |",
        f"| Orders created / sec | `{m['orders_created_per_sec']}` |",
        f"| READY HTTP latency (p50 / p95 / p99) | `{m['dispatch_latency_ready_http_ms']['p50']} / {m['dispatch_latency_ready_http_ms']['p95']} / {m['dispatch_latency_ready_http_ms']['p99']} ms` |",
        f"| READY -> first offer (p50 / p95 / p99) | `{m['time_ready_to_first_offer_ms']['p50']} / {m['time_ready_to_first_offer_ms']['p95']} / {m['time_ready_to_first_offer_ms']['p99']} ms` (`n={m['time_ready_to_first_offer_ms']['count']}`) |",
        f"| READY -> assignment (p50 / p95 / p99) | `{m['time_ready_to_assignment_ms']['p50']} / {m['time_ready_to_assignment_ms']['p95']} / {m['time_ready_to_assignment_ms']['p99']} ms` (`n={m['time_ready_to_assignment_ms']['count']}`) |",
        f"| Offers seen / accepted / rejected / expired | `{m['offers_seen']} / {m['offers_accepted']} / {m['offers_rejected']} / {m['offers_expired']}` |",
        f"| Offer acceptance rate | `{m['offer_acceptance_rate'] * 100:.2f}%` |",
        f"| Location updates sent / failed | `{m['location_updates_sent']} / {m['location_updates_failed']}` (`{m['location_updates_per_sec']} /s`) |",
        f"| SSE streams checked / events received | `{m['sse_streams_checked']} / {m['sse_events_received']}` |",
        f"| Total HTTP requests / failed | `{m['total_requests']} / {m['failed_requests']}` (error rate `{m['api_error_rate'] * 100:.2f}%`) |",
        f"| Overall HTTP latency (p50 / p95 / p99) | `{m['latency_ms']['p50']} / {m['latency_ms']['p95']} / {m['latency_ms']['p99']} ms` |",
        "",
        "## Per-Endpoint Latency (ms)",
        "",
        "| Endpoint | Count | p50 | p95 | p99 |",
        "|---|---:|---:|---:|---:|",
    ]
    for endpoint, stats in m["per_endpoint_latency"].items():
        lines.append(f"| `{endpoint}` | {stats['count']} | {stats['p50_ms']} | {stats['p95_ms']} | {stats['p99_ms']} |")
    lines.extend(["", f"> **Scope Note:** {report['disclaimer']}", ""])
    if m["error_samples"]:
        lines.extend(["## Sample Errors (Max 25, Sanitized)", ""])
        for err in m["error_samples"]:
            lines.append(f"- `{err['endpoint']}` HTTP `{err['status']}`: `{err['detail']}`")
        lines.append("")
    md_path.write_text("\n".join(lines), encoding="utf-8")
    return json_path, md_path


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Tomato Live standalone HTTP load simulator")
    parser.add_argument("--base-url", default=os.environ.get("TOMATO_BASE_URL", "http://localhost:8080"))
    parser.add_argument("--riders", type=int, default=100)
    parser.add_argument("--restaurants", type=int, default=10)
    parser.add_argument("--customers", type=int, default=300)
    parser.add_argument("--orders", type=int, default=300)
    parser.add_argument("--rider-capacity", type=int, default=2)
    parser.add_argument("--location-interval", type=float, default=5.0)
    parser.add_argument("--offer-poll-interval", type=float, default=1.0)
    parser.add_argument("--duration", type=int, default=120)
    parser.add_argument("--concurrency", type=int, default=16)
    parser.add_argument("--reject-rate", type=float, default=0.10)
    parser.add_argument("--timeout-rate", type=float, default=0.05)
    parser.add_argument("--sse-samples", type=int, default=5)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--namespace", default="sim")
    parser.add_argument("--center-lat", type=float, default=19.8762)
    parser.add_argument("--center-lng", type=float, default=75.3433)
    parser.add_argument("--webhook-secret-env", default="PAYMENT_WEBHOOK_SECRET")
    parser.add_argument("--report-dir", default="reports")
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    webhook_secret = os.environ.get(args.webhook_secret_env, "")
    if not webhook_secret:
        print(f"ERROR: Environment variable {args.webhook_secret_env} must be set", file=sys.stderr)
        return 1
    sim = TomatoSimulator(args, webhook_secret)
    report = sim.run()
    json_path, md_path = write_reports(report, Path(args.report_dir))
    print(
        f"[sim] Done: created={report['metrics']['orders_created']}, "
        f"delivered={report['metrics']['orders_delivered']}/{args.orders}, "
        f"failed={report['metrics']['orders_failed']}, "
        f"pending={report['metrics']['orders_pending']}, "
        f"error_rate={report['metrics']['api_error_rate'] * 100:.2f}%"
    )
    print(f"[sim] Reports written: {json_path} and {md_path}")
    return 0


if __name__ == "__main__":
    import sys

    raise SystemExit(main())
