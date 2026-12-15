# Flood Monitor – gRPC-Erweiterung (`DEZSYS_GK72_FLOODMONITOR_GRPC`)

Erweiterung des Hochwasser-Frühwarnsystems um eine **gRPC-Schnittstelle** (Protobuf über HTTP/2) sowie einen **Python-CLI-Client** für Unary-Abfragen und Live-Streaming. Die bestehende REST-Schnittstelle (`README.md`) bleibt parallel aktiv, wird vom gRPC-Client aber nicht genutzt.

## Inhalt der gRPC-Erweiterung

| Bereich | Wo |
|---|---|
| Protobuf-Vertrag | [`src/main/proto/flood_monitor.proto`](src/main/proto/flood_monitor.proto) |
| Build & Codegenerierung | [`build.gradle`](build.gradle) (`com.google.protobuf`) |
| gRPC-Server & Service | [`grpc/config/GrpcServerLifecycle.java`](src/main/java/com/example/floodmonitor/grpc/config/GrpcServerLifecycle.java), [`grpc/service/FloodMonitorGrpcService.java`](src/main/java/com/example/floodmonitor/grpc/service/FloodMonitorGrpcService.java) |
| Mapper (Domain ↔ Proto) | [`grpc/mapper/ProtoMapper.java`](src/main/java/com/example/floodmonitor/grpc/mapper/ProtoMapper.java) |
| Streaming & Slow-Client-Schutz | [`grpc/stream/MeasurementSubscriptionManager.java`](src/main/java/com/example/floodmonitor/grpc/stream/MeasurementSubscriptionManager.java) |
| Fehlerbehandlung | [`grpc/error/GrpcExceptionMapper.java`](src/main/java/com/example/floodmonitor/grpc/error/GrpcExceptionMapper.java), [`grpc/error/GrpcExceptionInterceptor.java`](src/main/java/com/example/floodmonitor/grpc/error/GrpcExceptionInterceptor.java) |
| Automatisierte gRPC-Tests | [`src/test/java/com/example/floodmonitor/FloodMonitorGrpcTest.java`](src/test/java/com/example/floodmonitor/FloodMonitorGrpcTest.java) |
| Python-Client | [`client/flood_client.py`](client/flood_client.py), [`client/generate_proto.py`](client/generate_proto.py), [`client/requirements.txt`](client/requirements.txt) |
| Konfiguration (ohne Secrets) | [`application.properties`](src/main/resources/application.properties), [`application.example.properties`](application.example.properties) |

## Start & Python-Client

### 1. Server und Tests (Java / Gradle)
Ein sauberer Checkout baut und testet automatisch inklusive Proto-Codegenerierung:

```powershell
.\gradlew.bat clean test     # Alle Tests (inkl. 15 gRPC-Tests)
.\gradlew.bat bootRun        # Startet REST (8080) und gRPC (9090)
```

Konfiguration in `application.properties`:
- `grpc.server.enabled=true` (in Tests `false`)
- `grpc.server.address=0.0.0.0`
- `grpc.server.port=9090`

### 2. Python-Client einrichten und ausführen

```powershell
pip install -r client/requirements.txt
python client/generate_proto.py
```

Beispiele für **Unary-Calls** (Blocking-Stub mit Deadline) und **Server-Streaming** (Async-Stub):

```powershell
# Stationen abrufen (mit optionalen Filtern)
python client/flood_client.py stations
python client/flood_client.py stations --river Donau --active true

# Einzelne Station & aktuellster Messwert
python client/flood_client.py station ST-001
python client/flood_client.py latest ST-001

# Historische Messwerte & aktuelle Warnungen
python client/flood_client.py history ST-001 --limit 5 --warning-level NORMAL
python client/flood_client.py alerts

# Fehlerfall (NOT_FOUND)
python client/flood_client.py station ST-999

# Live-Stream abonnieren (Abbruch mit Strg+C oder nach N Events)
python client/flood_client.py subscribe ST-001 --max-events 3
```

## Architektur, Mapping & Fehlerbehandlung

```text
Python-Client (Blocking / Async Stub)
       │ HTTP/2 + Protobuf (Port 9090)
       ▼
GrpcServerLifecycle + GrpcExceptionInterceptor
       │
       ▼
FloodMonitorGrpcService ──▶ ProtoMapper ──▶ StationService / MeasurementService / AlertService
                                                   │
Simulator ──▶ MeasurementService.addMeasurement() ─┴─▶ MeasurementSubscriptionManager ──▶ offene Streams
```

- **Kein doppelter Simulator:** Neue Messwerte aus `MeasurementService.addMeasurement(...)` werden direkt an `MeasurementSubscriptionManager.publish(...)` weitergereicht.
- **Enum- & Mapping-Konventionen:** Protobuf-Enums nutzen ein Präfix und einen expliziten Nullwert (`WARNING_LEVEL_UNSPECIFIED = 0`, `STATION_STATUS_UNSPECIFIED = 0`), um „nicht gesetzt“ von `WARNING_LEVEL_UNKNOWN` zu trennen. Zeitstempel werden über `google.protobuf.Timestamp` ↔ `java.time.Instant` gemappt.
- **Presence-Felder:** Durch `optional` (z. B. `optional bool is_active`) unterscheidet der Server zwischen weggelassenem Filter (`hasIsActive() == false`) und `is_active = false`.
- **Streaming & Slow-Client-Schutz:** Jeder Abonnent erhält erst Messungen nach Registrierung (kein Replay), eine begrenzte `ArrayBlockingQueue` (64 Plätze) und serialisierte `onNext`-Auslieferung. Läuft die Queue voll, wird der Stream mit `RESOURCE_EXHAUSTED` beendet; bei Client-Abbruch oder Deadline-Ablauf werden Ressourcen sofort freigegeben.
- **Zentrale Fehlerbehandlung:** `GrpcExceptionInterceptor` + `GrpcExceptionMapper` übersetzen Exceptions zentral in gRPC-Statuscodes (`INVALID_ARGUMENT`, `NOT_FOUND`, `ALREADY_EXISTS`, `UNAUTHENTICATED`, `PERMISSION_DENIED`, `INTERNAL` ohne Stacktrace).

### Abwärtskompatible Vertragsänderung (Beispiel)
Soll `Measurement` später um ein Feld ergänzt werden (z. B. `optional double humidity = 10;`), vergibt man eine **neue Feldnummer** (`10`) und lässt bestehende Nummern (`1`–`9`) unverändert. Alte Clients ignorieren unbekannte Felder, neue Clients lesen bei fehlendem Feld den Defaultwert (`hasHumidity() == false`).

## Vergleich: REST (GK7.1) vs. gRPC (GK7.2)

| Kriterium | REST (JSON/XML) | gRPC (Protobuf) |
|---|---|---|
| Vertrag | Optional (OpenAPI) | Zwingend (`.proto`) |
| Format | Text (JSON/XML) | Binär (Protobuf) |
| Transport | HTTP/1.1 | HTTP/2 (Multiplexing) |
| Streaming | Polling | Natives Server-/Client-/Bidi-Streaming |
| Browser | Direkt nutzbar | Nur über gRPC-Web / Proxy |
| Fehler | HTTP-Statuscodes + Body | gRPC-Statuscodes (`NOT_FOUND`, `INVALID_ARGUMENT`, …) |

## Automatisierte gRPC-Tests

[`FloodMonitorGrpcTest.java`](src/test/java/com/example/floodmonitor/FloodMonitorGrpcTest.java) prüft alle 15 Anforderungen über `InProcessServerBuilder` und generierte Stubs:

| Bereich | Abgedeckte Testfälle |
|---|---|
| Stationen & Filter | Alle Stationen, einzelne Station, `NOT_FOUND`, `is_active` weggelassen vs. `false`, leere Trefferliste |
| Messwerte & Warnstufen | Aktuellster Messwert, Zeitraum-Filter (`from`/`to`), `from > to` (`INVALID_ARGUMENT`), Default-Limit `100` & ungültige Limits, Schwellwerte (`NORMAL`/`WARNING`/`CRITICAL`), `Timestamp`-/Enum-Mapping |
| Streaming & Deadlines | Mehrfache Live-Events, Filterung nach Station/Warnstufe, Bereinigung nach Client-Cancel, `DEADLINE_EXCEEDED` |

## Fragestellungen zu gRPC (mit Quellen)

1. **Was ist gRPC und wie unterscheidet sich sein Kommunikationsmodell vom REST-Interface?**
   gRPC ist ein RPC-Framework (Remote Procedure Call), bei dem der Client Methoden auf dem Server wie lokale Funktionen aufruft, statt Ressourcen über URLs und HTTP-Verben zu bearbeiten. ([gRPC Introduction](https://grpc.io/docs/what-is-grpc/introduction/))
2. **Welche Rolle spielt HTTP/2 in gRPC?**
   HTTP/2 liefert binäres Framing, Header-Kompression (HPACK), Multiplexing vieler paralleler Aufrufe über eine TCP-Verbindung und natives Streaming. ([gRPC over HTTP2](https://github.com/grpc/grpc/blob/master/doc/PROTOCOL-HTTP2.md))
3. **Was sind Protocol Buffers und wozu dient eine `.proto`-Datei?**
   Protobuf ist ein kompaktes, sprachunabhängiges Binärformat. Die `.proto`-Datei definiert Nachrichten, Feldnummern und `service`-Methoden als verbindlichen Vertrag. ([Protobuf Overview](https://protobuf.dev/overview/))
4. **Welche Teile des Java-Codes werden generiert und welche selbst geschrieben?**
   Generiert werden Messages, Builder, Enums, `FloodMonitorServiceImplBase` und Stubs. Selbst geschrieben werden Service-Implementierung, Mapper, Exception-Handling, Streaming-Verwaltung und Server-Start. ([gRPC Java Basics](https://grpc.io/docs/languages/java/basics/))
5. **Unterschied zwischen Unary, Server-Streaming, Client-Streaming und Bidirectional-Streaming?**
   Unary: 1 Request → 1 Response; Server-Streaming: 1 Request → Stream; Client-Streaming: Stream → 1 Response; Bidirectional: beide Seiten streamen gleichzeitig. ([gRPC Core Concepts](https://grpc.io/docs/what-is-grpc/core-concepts/))
6. **Warum müssen Feldnummern stabil bleiben?**
   Protobuf kodiert Felder binär über ihre Tag-Nummer, nicht über Namen. Eine geänderte Nummer führt zu Fehlinterpretationen zwischen alten und neuen Versionen. ([Protobuf Field Numbers](https://protobuf.dev/programming-guides/proto3/#assigning))
7. **Weggelassenes skalares Feld vs. Default-Wert und Presence?**
   In `proto3` haben normale skalare Felder keine Presence (`0`/`false` wird nicht unterschieden). Mit `optional` (oder Message-Typen wie `Timestamp`) generiert Protobuf `has...()`-Methoden. ([Protobuf Field Presence](https://protobuf.dev/programming-guides/field_presence/))
8. **Unterschied zwischen gRPC-Statuscodes und HTTP-Statuscodes?**
   HTTP-Codes beziehen sich auf Ressourcenanfragen (`200`, `404`), gRPC nutzt eigene Statuscodes (`OK`, `INVALID_ARGUMENT`, `NOT_FOUND`, `DEADLINE_EXCEEDED`, `CANCELLED`, `RESOURCE_EXHAUSTED`) über HTTP/2. ([gRPC Status Codes](https://grpc.io/docs/guides/status-codes/))
9. **Was sind Deadlines und Cancellation und warum sind sie bei Streams wichtig?**
   Deadlines begrenzen die maximale Laufzeit, Cancellation bricht Calls aktiv ab – so bleiben bei abgestürzten oder getrennten Clients keine verwaisten Streams am Server offen. ([gRPC Deadlines](https://grpc.io/docs/guides/deadlines/), [Cancellation](https://grpc.io/docs/guides/cancellation/))
10. **Aufgaben von Channel, Stub und Server-Interceptor?**
    Channel = HTTP/2-Verbindung; Stub = generierter Client-Proxy; Server-Interceptor = zentrale Vor-/Nachverarbeitung am Server (z. B. `GrpcExceptionInterceptor`). ([gRPC Core Concepts](https://grpc.io/docs/what-is-grpc/core-concepts/))
11. **Warum kann Browser-JavaScript nativen gRPC nicht direkt nutzen?**
    Browser-APIs (`fetch`, `XHR`) geben keinen Zugriff auf HTTP/2-Frames und Trailer-Header; dafür wäre ein Proxy + gRPC-Web nötig. ([gRPC-Web Basics](https://grpc.io/docs/platforms/web/basics/))
12. **Wie wurde Slow-Client-Schutz umgesetzt?**
    Über eine begrenzte `ArrayBlockingQueue` (64 Einträge) pro Abonnent in `MeasurementSubscriptionManager`; bei Überlauf wird nur dieser Client mit `RESOURCE_EXHAUSTED` beendet.
13. **Ist gRPC immer schneller oder besser als REST?**
    Nein – gRPC glänzt bei internen Services, Streaming und hohem Durchsatz; für öffentliche Web-APIs, Browser-Clients und einfaches HTTP-Caching ist REST oft besser geeignet. ([gRPC FAQ](https://grpc.io/docs/what-is-grpc/faq/))

## Reflexion & AI-Prompts

- **Python & `from`-Schlüsselwort:** Da `from` in Python reserviert ist, setzt der Client das Feld über `getattr(req, "from")`.
- **Thread-Sicherheit beim Streaming:** `MeasurementService.addMeasurement(...)` läuft im Simulator-Thread; die entkoppelte Queue plus `synchronized (observer)` verhindert parallele `onNext()`-Aufrufe.
- **Umgesetzte Prompts:** Anlage des `GRPC`-Branches, Umsetzung von `.proto`, gRPC-Server, Streaming-Manager, 15 automatisierten Tests, Python-Client (Unary + Async-Streaming) sowie diese `README_GRPC.md`.
