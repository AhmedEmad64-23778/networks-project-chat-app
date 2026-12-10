# networks-project-chat-app
CSEN 503 networks project: local Wi-Fi chat app

## Folders

| Folder | What it is | Role |
|---|---|---|
| `chat-server/src/main/java/edu/guc/chat/server` | The servers: TCP chat (Parts 1 to 5), WebSocket chat, live metrics, HTTPS page server | 1 (server) |
| `chat-server/src/main/java/edu/guc/chat/protocol` | Message format (JSON and PIPE), acks, duplicates, errors | 2 (protocols) |
| `client/` | The web page people open on their phones | 3 (client) |
| `chat-server/src/main/java/edu/guc/chat/storage` | Accounts and messages in SQLite | 4 (storage) |
| `chat-server/src/main/java/edu/guc/chat/client` | Test and load-test clients | 1 and 4 |

## How to run (demo on phones)

1. Open `chat-server` in Eclipse as a Maven project (Java 25). Maven downloads the libraries.
2. Run `edu.guc.chat.server.WebChatServer` with the program arguments `chat.db https`.
   - The first time, it creates a self-signed certificate `chat-keystore.p12` (ignored by Git).
   - If Windows Firewall asks, allow Java on private networks.
3. The console prints the address to open, for example `https://192.168.1.7:8443`.
4. On a phone on the same Wi-Fi, open that address. The browser warns about the certificate once: choose Advanced, then Proceed. If the page stays offline, also open `https://<same IP>:8080` once and accept the warning there.
5. Register, then chat. A second user can use another phone, or `https://localhost:8443` on the laptop.

Without the word `https`, the server runs in plain mode (`http` page and `ws` chat). Phones can still chat, but browsers turn off encryption on plain `http` pages. The load test and the test clients use plain mode.

## Server (Role 1)

**What it does**
- `WebChatServer` accepts phones over WebSocket on port 8080. Every frame goes to Role 2's `ProtocolHandler`; the server answers its callbacks: who is online, register and login, save and route messages, acks, history.
- Routing: a message goes to one user, to a group (everyone except the sender), or back to the sender (latency test, not saved).
- Reliability: a message is saved in the database before the sender gets its ack. A user who was offline gets every message they have not acked yet at the next login.
- Dead connections: the WebSocket library pings every phone every 3 seconds and drops one that stops answering (a phone in airplane mode leaves the online count within about 5-8 seconds).
- Live metrics (Part 7): every 5 seconds the console shows users online, messages received (and per second), delivered, waiting, and the average delivery time.
- HTTPS (Part 9): `WebPageServer` sends Role 3's page on port 8443, and `Certificates` creates and loads the certificate, so in `https` mode the page uses HTTPS and the chat uses `wss://`. Browsers only allow the encryption code (Web Crypto) on HTTPS pages.
- The first server, `ChatServer` (plain TCP on port 5000, Parts 1 to 5), is kept as the starting point: threads, broadcast, heartbeat and clean disconnects.

**Test clients**
- `TestClient`: console client for `ChatServer` (TCP).
- `WebTestClient`: console client for `WebChatServer` (log in, then `name: message`, `/dup`, `/bad`, `/history`).
- `LoadTest <users> <messages each> <gap ms> [host]`: starts many users at once and prints acks, deliveries, throughput and ack/delivery times. Example: `50 20 100`. Run the server in plain mode with its own database, for example `loadtest.db`.

## Storage and registration (extra feature 1)

**What it does**
- Users register with a username and password and log in again from any phone.
- Every message is saved in one SQLite file (`chat.db`). After login a user can ask for the full history and gets all messages they sent or received, on any device.
- Messages for a user who is offline are kept until that user acknowledges them, then sent in arrival order at the next login.
- Accounts and messages survive a server restart.

**How it works (main design decisions)**
- Passwords are never stored. Only a BCrypt hash is saved, and BCrypt puts a random salt inside every hash, so two users with the same password have different hashes. Unknown users and wrong passwords get the same error, and an unknown user still costs one BCrypt check, so timing does not reveal which names exist.
- Save first, then ack. The server stores the message, and only then does the protocol handler ack the sender. An acked message is therefore already on disk.
- Duplicates are stopped by the database: `messages.id` (the sender's UUID) is `UNIQUE` and the insert is `INSERT OR IGNORE`. This still works after a restart, unlike the in-memory dedup set, which is empty after a restart.
- Two tables: `messages` (one row per message, `seq` = server arrival order) and `deliveries` (one row per recipient and message). The second table lets a group message be acknowledged member by member. A message and its recipients are saved in one transaction.
- Speed: both stores run SQLite in WAL mode with `synchronous=NORMAL`. A commit no longer forces a disk sync, which raised the measured throughput from about 140 to over 500 messages/s (see Performance).
- Order uses `seq`, not the phone's timestamp, because phone clocks differ.
- `markDelivered` matches on the recipient, so nobody can mark another user's message as delivered.
- Tests: 10 message-store tests and 8 user-store tests (duplicate id, delivery tracking, order, reopening the file, wrong password, duplicate username, salt).

**Known limits**
- No rate limiting on login attempts.
- Passwords are only protected on the Wi-Fi when the server runs in HTTPS mode (`chat.db https`): the page then comes over HTTPS and the chat uses `wss://` (TLS). Without that argument the server uses plain `ws://`, and someone on the same network could read passwords.
- Durability tradeoff of WAL with `synchronous=NORMAL`: if the server process crashes or is killed, no acked message is lost (tested by the restart check below). If the whole laptop loses power or the operating system crashes, the last few acked messages could be lost.
- SQLite has a single writer and all writes go through one synchronized connection. The ceiling is above 500 messages/s on our laptop, but it exists.
- The database is now three files (`chat.db`, `-wal`, `-shm`). Copying only `chat.db` while the server runs can miss recent messages.
- Sender, recipient and time are stored in plain text. With end-to-end encryption on, the body is ciphertext, so a second device needs the same passphrase to read the history.
- History is sent in one piece (no paging) and there is no password reset.

## Performance evaluation (load test)

**Method (all three metrics)**
- `LoadRunner` starts N simulated phones in one program, so all of them share one clock. Phone i sends numbered messages to phone i+1 (a ring), so every phone sends and receives, and each phone acks what it receives like a real phone.
- Latency is measured at the sender: send to the server's ack (round trip). Delivery time (send to arrival at the receiver) is also valid here, because of the shared clock. It was within 1 ms of the ack time below saturation and within about 2% above it, so the tables show the ack time.
- Lost = sent but never delivered. Duplicates = delivered twice. **All runs: 0 lost, 0 duplicated, 0 errors.**
- Setup for every run: laptop running server and load test together (`host=localhost`), SQLite database, 100 ms between messages of one phone unless stated. Every run has 100 to 1000 samples. Values are milliseconds.

**Metric 1: scalability, and the effect of the WAL change (JSON, 100-byte messages, 20 messages per phone)**

| Phones | Offered (msg/s) | Before: delivered, ack avg / p95 | After WAL: delivered, ack avg / p95 | Samples |
|---|---|---|---|---|
| 5 | 50 | 51, 13.2 / 25 | not measured | 100 |
| 10 | 100 | 102, 24.6 / 42 | not measured | 200 |
| 20 | 200 | 136, 483.6 / 1106 | 206, 1.6 / 7 | 400 |
| 50 | 500 | 141, 2460.6 / 4489 | 509, 2.8 / 12 | 1000 |

- Before: up to 10 phones the server kept up and a message took about 25 ms. From 20 phones the delivered rate stopped at about 140 messages/s and latency grew because messages queued. The ceiling was the same for both protocols, so it was not the message format.
- Cause and fix: every message was committed to SQLite with a disk sync, through one synchronized connection. Switching both stores to WAL mode with `synchronous=NORMAL` removed that wait.
- After: the delivered rate equals the offered load (206 of 200 and 509 of 500 messages/s), latency is a few milliseconds, and 0 messages were lost or repeated. We did not find the new ceiling, because 50 phones is the largest run.
- The tradeoff (a power cut can lose the last few commits) is in the storage limits above.
- Noise: repeating the first three "before" rows gave 14.3, 23.1 and 475.5 ms. The first run after starting the server is slower (9.2 ms against 1.6 ms for the next one, JVM warm-up), so a warm-up run comes first.
- The load test and the server share one laptop, so the 50-phone numbers also include CPU contention.

**Metric 2: protocol 1 (JSON) vs protocol 2 (PIPE)**

| Setup | Frame JSON | Frame PIPE | JSON ack avg / p95 | PIPE ack avg / p95 | Samples |
|---|---|---|---|---|---|
| 5 phones, 100 B | 217 B | 169 B | 14.3 / 24 | 13.4 / 22 | 100 |
| 10 phones, 100 B | 217 B | 169 B | 23.1 / 41 | 23.5 / 40 | 200 |
| 20 phones, 100 B, before WAL (saturated) | 217 B | 169 B | 475.5 / 1110 | 639.6 / 1380 | 400 |
| 10 phones, 50 msgs, gap 50 ms, before WAL (saturated) | 217 B | 169 B | 559.7 / 1050 | 533.2 / 1016 | 500 |
| 20 phones, 100 B, after WAL | 217 B | 169 B | 1.6 / 7 | 1.5 / 9 | 400 |

- PIPE frames are 48 bytes (22%) smaller than JSON for a 100-byte message, because JSON repeats the field names.
- Latency is the same within noise when the server is not saturated (differences of 1 ms or less).
- Before the WAL change, the saturated runs flipped between runs (PIPE slower at 20 phones, faster at 10 phones with a 50 ms gap), so they showed queueing and not a protocol difference. After the change the server is no longer saturated at 20 phones and the two protocols are equal (1.6 and 1.5 ms).
- Conclusion: the protocol choice changes the bytes on the wire (22% fewer for PIPE), not the speed on a local network.

**Metric 3: message size (10 phones, gap 100 ms, 20 messages each, 200 samples per run)**

| Body size | Frame JSON | Frame PIPE | JSON overhead | JSON ack avg / p95 | PIPE ack avg / p95 |
|---|---|---|---|---|---|
| 50 B | 167 B | 119 B | +40% | 23.2 / 39 | 23.7 / 41 |
| 500 B | 617 B | 569 B | +8% | 23.1 / 41 | 22.8 / 43 |
| 2000 B | 2117 B | 2069 B | +2% | 22.8 / 39 | 23.4 / 41 |

- The JSON extra cost is a fixed 48 bytes, so it matters for short chat messages and almost disappears for long ones.
- Latency does not depend on size up to 2 KB, because the server is on the same machine and 2 KB is tiny for the CPU. Over real Wi-Fi the extra 48 bytes per message would cost slightly more, which these runs cannot show.

**Limits of these measurements**
- Server and clients run on one laptop (`localhost`), so there is no Wi-Fi delay and no near/far distance. The CSV has a `host` and `label` column so runs over the real hotspot can be added.
- Most configurations were run once. Only the 5, 10 and 20 phone JSON runs (before) were repeated.
- The "before" runs used the default `chat.db` and the "after" runs used a fresh `test.db`, so database size may also have contributed to the difference.
- Raw results: `chat-server/load-results.csv` (the rows labeled `laptop-localhost` are the ones used here).
