# Application-layer protocols

Both protocols run over WebSocket (`ws://<laptop IP>:8080`). One WebSocket text frame is one message,
so messages are never merged or split. They carry the same fields and follow the same rules;
they differ in how the fields are written.

## Fields

| Field | Meaning |
|---|---|
| type | `hello`, `msg`, `ack` or `error` |
| id | unique id (UUID) created by the sender, used to detect duplicates |
| from, to | sender; recipient user or group name |
| ts | time in milliseconds |
| body | the text, or base64 ciphertext when `enc` is true |
| enc | true when body is encrypted |
| ackId | in an ack: the id of the message being acknowledged |

## Message types in both protocols

| Message | Direction | Protocol 1 (JSON) | Protocol 2 (PIPE) |
|---|---|---|---|
| hello | phone to server, first frame after every connect | `{"type":"hello","from":"sara"}` | `H\|\|sara\|\|\|\|\|` |
| msg | phone to server to recipient | `{"type":"msg","id":"x","from":"judy","to":"sara","ts":1733600000000,"body":"hi"}` | `M\|x\|judy\|sara\|1733600000000\|\|\|hi` |
| server ack | server to sender | `{"type":"ack","ackId":"x","ts":1733600000100}` | `A\|\|\|\|1733600000100\|\|x\|` |
| receiver ack | receiving phone to server | `{"type":"ack","id":"y","from":"sara","to":"judy","ts":1733600000200,"ackId":"x"}` | `A\|y\|sara\|judy\|1733600000200\|\|x\|` |
| error | server to phone | `{"type":"error","body":"bad JSON"}` | `E\|\|\|\|\|\|\|bad frame` |

(In the raw file the table writes each pipe as `\|`; on the wire it is a plain pipe.)

## Protocol 2 format

```
TYPE|ID|FROM|TO|TS|ENC|ACKID|BODY
```

- Always 8 fields (7 pipes). An unused field is empty. ENC is `1` or empty.
- TYPE is one letter: `H` hello, `M` msg, `A` ack, `E` error.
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
- **Hello first:** before hello, a msg or ack gets an error. `from` must match the hello name.
- **Ack:** the server acks every msg after saving it, even a duplicate. The sender resends until it is acked.
- **Dedup:** a msg with an id already received is acked but not delivered again.
- **No echo:** a msg is not sent back to its sender, unless from = to (latency test).
- **Errors:** a bad frame gets an error and the connection stays open.
