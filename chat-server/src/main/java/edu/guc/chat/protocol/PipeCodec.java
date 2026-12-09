package edu.guc.chat.protocol;

import java.util.ArrayList;
import java.util.List;

/**
 * Protocol 2: TYPE|ID|FROM|TO|TS|ENC|ACKID|BODY
 *
 * Always 8 fields, recognised by position. A "|" inside a field is written as \p, so a real "|"
 * on the wire is always a separator and decoding is a plain split.
 */
public class PipeCodec implements MessageCodec {
    private static final int FIELDS = 8;

    @Override
    public String name() {
        return "PIPE";
    }

    @Override
    public String encode(Message m) {
        return String.join("|",
                shortType(m.type()),
                escape(m.id()), escape(m.from()), escape(m.to()),
                m.ts() == 0 ? "" : Long.toString(m.ts()),
                m.enc() ? "1" : "",
                escape(m.ackId()), escape(m.body()));
    }

    @Override
    public Message decode(String frame) throws CodecException {
        String[] f = frame.split("\\|", -1); // -1 keeps empty fields at the end
        if (f.length != FIELDS) throw new CodecException("bad frame: expected 8 fields, got " + f.length);
        long ts;
        try {
            ts = f[4].isEmpty() ? 0 : Long.parseLong(f[4]);
        } catch (NumberFormatException e) {
            throw new CodecException("bad frame: ts is not a number");
        }
        Message m = new Message(longType(f[0]), unescape(f[1]), unescape(f[2]), unescape(f[3]),
                ts, unescape(f[7]), f[5].equals("1"), unescape(f[6]));
        m.validate();
        return m;
    }

    /**
     * History reply: Y||||TS||ACKID|BODY, where BODY is the stored messages as pipe frames,
     * one per line. The escaping turns those new lines and pipes into \n and \p, so the whole
     * list still fits in one field.
     */
    @Override
    public String encodeHistory(String ackId, long ts, List<Message> messages) {
        List<String> frames = new ArrayList<>();
        for (Message m : messages) frames.add(encode(m));
        return encode(new Message(Message.HISTORY, "", "", "", ts, String.join("\n", frames), false, ackId));
    }

    /** Backslash must be replaced first, otherwise it would escape the escapes added after it. */
    static String escape(String s) {
        return s.replace("\\", "\\\\").replace("|", "\\p").replace("\n", "\\n").replace("\r", "\\r");
    }

    /** Reads left to right. Chained replace() would be wrong here: it confuses a typed \n with a new line. */
    static String unescape(String s) throws CodecException {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (++i == s.length()) throw new CodecException("bad frame: unfinished escape");
            switch (s.charAt(i)) {
                case '\\' -> out.append('\\');
                case 'p' -> out.append('|');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                default -> throw new CodecException("bad frame: unknown escape");
            }
        }
        return out.toString();
    }

    private static String shortType(String type) {
        return switch (type) {
            case Message.MSG -> "M";
            case Message.ACK -> "A";
            case Message.HELLO -> "H";
            case Message.ERROR -> "E";
            case Message.REGISTER -> "R";
            case Message.LOGIN -> "L";
            case Message.HISTORY -> "Y";
            default -> escape(type); // types added later are written in full
        };
    }

    private static String longType(String code) throws CodecException {
        return switch (code) {
            case "M" -> Message.MSG;
            case "A" -> Message.ACK;
            case "H" -> Message.HELLO;
            case "E" -> Message.ERROR;
            case "R" -> Message.REGISTER;
            case "L" -> Message.LOGIN;
            case "Y" -> Message.HISTORY;
            default -> unescape(code);
        };
    }
}
