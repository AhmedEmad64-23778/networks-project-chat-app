Chat client (Role 3)

The web page the phones open to chat. Plain HTML, CSS and JavaScript, with no build step and no libraries.
Files
`index.html`: the screens (log in / create account, chat list, conversation, measurements)
`style.css`: the look, made for phone screens
`app.js`: all the logic (connection, sending and receiving, reliability, encryption, measurements)

How to use it
The server sends this page to the phone. Open the address the server prints, e.g. `http://<laptop IP>:<port>`, on a phone connected to the same Wi-Fi.
The page connects to the chat server with a WebSocket on port 8080 of the same machine (`ws://<laptop IP>:8080`).
Create an account (username + password) the first time, then log in.
Tap + to start a chat with any username.

Features
Chat list: search, filter tabs (All / Unread / Groups / Favorites), unread badges, last-message preview
One conversation per user, with message times and ticks: ✓ sent, ✓✓ received by the server
Accounts: register, log in and log out. While the tab stays open, the page logs in again by itself after a reconnect. The password is kept only for the tab and never saved to disk.
History: after logging in, the page asks the server for stored messages, so messages sent while offline appear.
Saved on the phone: chats and unsent messages are kept in the browser (localStorage), separately for each user.
Reliability (no lost, no duplicated messages)
Outbox: every message waits in an outbox until the server acks it. The outbox survives a reload or a closed tab.
Resend: a message with no ack after 5 seconds is sent again.
Auto-reconnect: after a disconnect, the page retries after 1 s, 2 s, 4 s … up to 30 s, then resends everything still unacked.
Dedup: every message has a unique `id`. A message whose `id` was already seen is never shown twice.
Acks both ways: the page acks every message it receives, even a duplicate, in case the first ack was lost.
End-to-end encryption
Lock button in a chat → both people type the same passphrase.
The key is made with PBKDF2 (100,000 rounds, SHA-256). Messages are encrypted with AES-GCM using a new random IV for each message.
The server only ever sees base64 ciphertext in `body`, with `"enc": true`.
Limit: browsers only allow encryption on `localhost` or HTTPS. On a phone using plain `http://192.168…`, encryption is unavailable, and the page says so.
Measurements (Measurements screen, chart button)
Sends test messages to yourself. The server returns them, so the time until each one comes back is the round trip, phone → server → phone.
Shows average, median, min, max and lost (a message not back within 3 s counts as lost).
Near vs far from the router: run the test at two spots and label each run.
Encrypted vs unencrypted: tick "Encrypt the test messages" (with a test passphrase) for one run and not for another. Encrypted runs include the time to encrypt and decrypt.
Download CSV exports all saved runs for the report.
Messages used (protocol 1, JSON over WebSocket)
`msg`: `{"type":"msg","id","from","to","ts","body"}` (+ `"enc":true` when encrypted)
`ack` from the server: `{"type":"ack","ackId","ts"}`
`ack` from the receiving phone: `{"type":"ack","id","from","to","ts","ackId"}`
`register` / `login`: `{"type":"register"|"login","id","from","ts","body":<password>}`
success: same `type` with `ackId`; failure: `{"type":"error","ackId","body":<reason>}`
`history`: request `{"type":"history","id","from","ts"}`; reply `{"type":"history","ackId","ts","messages":[...]}`
`error`: `{"type":"error","body"}`
The `register`, `login` and `history` messages are part of the team protocol (see `chat-server/docs/PROTOCOL.md`).
Still to do
JS client for protocol 2, once Role 2 defines it
HTTPS so encryption works on phones (needs the server to serve the page over HTTPS)
Real online/offline status and group membership, once they're in the schema
The "done when" tests with the real server: survive a server restart with no lost and no duplicated messages, and run on real phones over Wi-Fi
