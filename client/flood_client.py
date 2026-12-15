import argparse
import asyncio
from datetime import datetime, timezone
import sys
from pathlib import Path

import grpc
from google.protobuf.timestamp_pb2 import Timestamp

sys.path.insert(0, str(Path(__file__).resolve().parent))
import flood_monitor_pb2 as pb
import flood_monitor_pb2_grpc as pb_grpc

WARNING_LEVELS = {
    "NORMAL": pb.WARNING_LEVEL_NORMAL,
    "WARNING": pb.WARNING_LEVEL_WARNING,
    "CRITICAL": pb.WARNING_LEVEL_CRITICAL,
    "UNKNOWN": pb.WARNING_LEVEL_UNKNOWN,
}

WARNING_NAMES = {v: k for k, v in WARNING_LEVELS.items()}
WARNING_NAMES[pb.WARNING_LEVEL_UNSPECIFIED] = "UNSPECIFIED"

STATUS_NAMES = {
    pb.STATION_STATUS_UNSPECIFIED: "UNSPECIFIED",
    pb.STATION_STATUS_ONLINE: "ONLINE",
    pb.STATION_STATUS_MAINTENANCE: "MAINTENANCE",
    pb.STATION_STATUS_OFFLINE: "OFFLINE",
}


def parse_timestamp(iso_str: str) -> Timestamp:
    dt = datetime.fromisoformat(iso_str.replace("Z", "+00:00"))
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    ts = Timestamp()
    ts.FromDatetime(dt)
    return ts


def format_timestamp(ts: Timestamp) -> str:
    return ts.ToDatetime(tzinfo=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def print_station(s: pb.Station) -> None:
    print(
        f"{s.id} | {s.name} ({s.river}) | "
        f"active={s.is_active} | status={STATUS_NAMES.get(s.status, '?')} | "
        f"warning={WARNING_NAMES.get(s.current_warning_level, '?')} | "
        f"levels={s.normal_water_level}/{s.warning_water_level}/{s.critical_water_level} cm"
    )


def print_measurement(m: pb.Measurement) -> None:
    print(
        f"[{format_timestamp(m.timestamp)}] {m.station_id} | "
        f"water={m.water_level:.1f} cm | flow={m.flow_rate:.1f} m3/s | "
        f"rain={m.rainfall:.1f} mm/h | temp={m.temperature:.1f} C | "
        f"battery={m.battery_level}% | status={STATUS_NAMES.get(m.status, '?')} | "
        f"warning={WARNING_NAMES.get(m.warning_level, '?')}"
    )


def print_alert(a: pb.Alert) -> None:
    print(
        f"[{format_timestamp(a.timestamp)}] {WARNING_NAMES.get(a.warning_level, '?')} | "
        f"{a.station_id} ({a.station_name}, {a.river}) | "
        f"water={a.water_level:.1f} cm (warn={a.warning_water_level:.0f}, crit={a.critical_water_level:.0f}) | "
        f"{a.message}"
    )


def print_rpc_error(err: grpc.RpcError) -> None:
    code = err.code().name if err.code() else "UNKNOWN"
    details = err.details() or "Keine weiteren Details"
    print(f"gRPC-Fehler [{code}]: {details}", file=sys.stderr)


def run_unary(args: argparse.Namespace) -> int:
    with grpc.insecure_channel(args.target) as channel:
        stub = pb_grpc.FloodMonitorServiceStub(channel)
        timeout = args.deadline
        try:
            if args.command == "stations":
                req = pb.ListStationsRequest()
                if args.river:
                    req.river = args.river
                if args.active is not None:
                    req.is_active = args.active == "true"
                if args.warning_level:
                    req.warning_level = WARNING_LEVELS[args.warning_level]
                res = stub.ListStations(req, timeout=timeout)
                for s in res.stations:
                    print_station(s)
                if not res.stations:
                    print("Keine Stationen gefunden.")

            elif args.command == "station":
                s = stub.GetStation(pb.GetStationRequest(station_id=args.station_id), timeout=timeout)
                print_station(s)

            elif args.command == "latest":
                m = stub.GetLatestMeasurement(
                    pb.GetLatestMeasurementRequest(station_id=args.station_id), timeout=timeout
                )
                print_measurement(m)

            elif args.command == "history":
                req = pb.ListMeasurementsRequest(station_id=args.station_id)
                if args.from_ts:
                    req.from_time.CopyFrom(parse_timestamp(args.from_ts)) if hasattr(req, "from_time") else getattr(req, "from").CopyFrom(parse_timestamp(args.from_ts))
                if args.to_ts:
                    getattr(req, "to").CopyFrom(parse_timestamp(args.to_ts))
                if args.limit is not None:
                    req.limit = args.limit
                if args.warning_level:
                    req.warning_level = WARNING_LEVELS[args.warning_level]
                res = stub.ListMeasurements(req, timeout=timeout)
                for m in res.measurements:
                    print_measurement(m)
                if not res.measurements:
                    print("Keine Messungen gefunden.")

            elif args.command == "alerts":
                req = pb.ListAlertsRequest()
                if args.river:
                    req.river = args.river
                if args.warning_level:
                    req.warning_level = WARNING_LEVELS[args.warning_level]
                res = stub.ListAlerts(req, timeout=timeout)
                for a in res.alerts:
                    print_alert(a)
                if not res.alerts:
                    print("Keine aktiven Warnungen.")
            return 0
        except grpc.RpcError as err:
            print_rpc_error(err)
            return 1


async def run_subscribe(args: argparse.Namespace) -> int:
    async with grpc.aio.insecure_channel(args.target) as channel:
        stub = pb_grpc.FloodMonitorServiceStub(channel)
        req = pb.SubscribeMeasurementsRequest(station_id=args.station_id)
        if args.warning_level:
            req.warning_level = WARNING_LEVELS[args.warning_level]

        call = stub.SubscribeMeasurements(req, timeout=args.timeout)
        count = 0
        print(f"Live-Stream für {args.station_id} gestartet (Abbruch mit Ctrl+C)...")
        try:
            async for measurement in call:
                print_measurement(measurement)
                count += 1
                if args.max_events and count >= args.max_events:
                    call.cancel()
                    print("Subscription nach Erreichen von max-events sauber beendet.")
                    break
        except asyncio.CancelledError:
            call.cancel()
            print("Subscription abgebrochen.")
        except grpc.aio.AioRpcError as err:
            if err.code() == grpc.StatusCode.CANCELLED:
                print("Subscription beendet.")
            elif err.code() == grpc.StatusCode.DEADLINE_EXCEEDED:
                print("Subscription-Zeitlimit erreicht.")
            else:
                print_rpc_error(err)
                return 1
        return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Flood Monitor gRPC CLI-Client")
    parser.add_argument("--target", default="localhost:9090", help="gRPC-Serveradresse (Standard: localhost:9090)")
    parser.add_argument("--deadline", type=float, default=5.0, help="Deadline in Sekunden für Unary-Aufrufe")

    sub = parser.add_subparsers(dest="command", required=True)

    p_stations = sub.add_parser("stations", help="Alle Stationen auflisten")
    p_stations.add_argument("--river")
    p_stations.add_argument("--active", choices=["true", "false"])
    p_stations.add_argument("--warning-level", choices=list(WARNING_LEVELS))

    p_station = sub.add_parser("station", help="Einzelne Station abrufen")
    p_station.add_argument("station_id")

    p_latest = sub.add_parser("latest", help="Aktuellsten Messwert abrufen")
    p_latest.add_argument("station_id")

    p_history = sub.add_parser("history", help="Historische Messwerte abrufen")
    p_history.add_argument("station_id")
    p_history.add_argument("--from", dest="from_ts")
    p_history.add_argument("--to", dest="to_ts")
    p_history.add_argument("--limit", type=int)
    p_history.add_argument("--warning-level", choices=list(WARNING_LEVELS))

    p_alerts = sub.add_parser("alerts", help="Aktuelle Warnungen abrufen")
    p_alerts.add_argument("--river")
    p_alerts.add_argument("--warning-level", choices=list(WARNING_LEVELS))

    p_sub = sub.add_parser("subscribe", help="Live-Messwerte per Server-Streaming abonnieren")
    p_sub.add_argument("station_id")
    p_sub.add_argument("--warning-level", choices=list(WARNING_LEVELS))
    p_sub.add_argument("--timeout", type=float, default=None, help="Optionales Stream-Timeout in Sekunden")
    p_sub.add_argument("--max-events", type=int, default=0, help="Nach N Messwerten sauber abbrechen")

    return parser


def main() -> int:
    args = build_parser().parse_args()
    if args.command == "subscribe":
        try:
            return asyncio.run(run_subscribe(args))
        except KeyboardInterrupt:
            print("\nSubscription durch Benutzer abgebrochen.")
            return 0
    return run_unary(args)


if __name__ == "__main__":
    sys.exit(main())
