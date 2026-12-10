# Application-layer protocols

Both protocols run over WebSocket (`ws://<laptop IP>:8080`). One WebSocket text frame is one message,
so messages are never merged or split. They carry the same fields and follow the same rules;
they differ in how the fields are written.

## Fields

| Field | Meaning |
|---|---|
| type | `hello`, `register`, `login`, `history`, `msg`, `ack` or `error` |
| id | unique id (UUID) created by the sender, used to detect duplicates |
| from, to | sender; recipient user or group name |
| ts | time in milliseconds |
| body | the text, or base64 ciphertext when `enc` is true; the password in register and login |
| enc | true when body is encrypted |
| ackId | in an ack: the id of the message being acknowledged; in a reply to register, login or history: the id of the request |

## Message types in both protocols

| Message | Direction | Protocol 1 (JSON) | Protocol 2 (PIPE) |
|---|---|---|---|
| hello | phone to server, first frame after every connect | `{"type":"hello","from":"sara"}` | `H\|\|sara\|\|\|\|\|` |
| msg | phone to server to recipient | `{"type":"msg","id":"x","from":"judy","to":"sara","ts":1733600000000,"body":"hi"}` | `M\|x\|judy\|sara\|1733600000000\|\|\|hi` |
| server ack | server to sender | `{"type":"ack","ackId":"x","ts":1733600000100}` | `A\|\|\|\|1733600000100\|\|x\|` |
| receiver ack | receiving phone to server | `{"type":"ack","id":"y","from":"sara","to":"judy","ts":1733600000200,"ackId":"x"}` | `A\|y\|sara\|judy\|1733600000200\|\|x\|` |
| error | server to phone | `{"type":"error","body":"bad JSON"}` | `E\|\|\|\|\|\|\|bad frame` |
| register | phone to server | `{"type":"register","id":"r","from":"sara","ts":1733600000000,"body":"pass"}` | `R\|r\|sara\|\|1733600000000\|\|\|pass` |
| login | phone to server | `{"type":"login","id":"l","from":"sara","ts":1733600000000,"body":"pass"}` | `L\|l\|sara\|\|1733600000000\|\|\|pass` |
| register / login worked | server to phone | `{"type":"login","ts":1733600000100,"ackId":"l"}` | `L\|\|\|\|1733600000100\|\|l\|` |
| register / login refused | server to phone | `{"type":"error","body":"Wrong username or password.","ackId":"l"}` | `E\|\|\|\|\|\|l\|Wrong username or password.` |
| history request | phone to server | `{"type":"history","id":"h","from":"sara","ts":1733600000000}` | `Y\|h\|sara\|\|1733600000000\|\|\|` |
| history reply | server to phone | `{"type":"history","ts":1733600000100,"ackId":"h","messages":[msg, ...]}` | `Y\|\|\|\|1733600000100\|\|h\|<frames>` |

(In the raw file the table writes each pipe as `\|`; on the wire it is a plain pipe.)

## Protocol 2 format

```
TYPE|ID|FROM|TO|TS|ENC|ACKID|BODY
```

- Always 8 fields (7 pipes). An unused field is empty. ENC is `1` or empty.
- TYPE is one letter: `H` hello, `M` msg, `A` ack, `E` error, `R` register, `L` login, `Y` history.
- History reply in PIPE: BODY holds the stored messages as pipe frames, one per line (joined with a new line, then escaped like any body).
- Escaping inside ID, FROM, TO, ACKID and BODY:

| Character | Written as |
|---|---|
| `\` | `\\` |
| pipe | `\p` |
| new line | `\n` |
| carriage return | `\r` |

- To encode: replace `\` first, then the others.
- To decode: split on the pipe, then unescape each field reading left to right.

Test for the JavaScript version. The body `a|b\n` (typed: a, pipe, b, backslash, n) must become:

```
M|x|judy|sara|1733600000000|||a\pb\\n
```

## Rules

- **Choosing the protocol:** the first frame (hello) decides. If it starts with `{` the connection uses JSON,
  otherwise PIPE. Each phone is answered in its own protocol, so JSON and PIPE phones can chat together.
- **Hello or login first:** before hello (or a successful register/login), a msg, ack or history gets an error. `from` must match that name.
- **Accounts:** register or login that works counts as hello. A name that has an account can't be taken with a plain hello: the server answers `log in first`.
- **Ack:** the server acks every msg after saving it, even a duplicate. The sender resends until it is acked.
- **Receiver acks reach the sender:** the server passes a receiver ack on to the original sender (`to`) if that user is online, so the sender knows the message arrived. A receiver ack with `"body":"read"` means the receiver has seen the message (the chat was open on their screen).
- **Dedup:** a msg with an id already received is acked but not delivered again.
- **No echo:** a msg is not sent back to its sender, unless from = to (latency test).
- **Errors:** a bad frame gets an error and the connection stays open.
