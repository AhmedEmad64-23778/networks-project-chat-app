package edu.guc.chat.protocol;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class CodecTest {
    // Everything the rubric's encapsulation test types: Arabic, quotes, braces, pipe, backslash, literal \n \t, lines
    private static final String NASTY = "مرحبا 😀 \"q\" 'q' {a:[1]} a|b||c \\ \\\\ \\n \\t \\p line1\nline2\r\nend\t<&>|\\";
    private static final List<MessageCodec> CODECS = List.of(new JsonCodec(), new PipeCodec());

    private static void roundTrip(Message m) throws CodecException {
        for (MessageCodec c : CODECS) assertEquals(c.name(), m, c.decode(c.encode(m)));
    }

    @Test
    public void everyTypeRoundTrips() throws Exception {
        roundTrip(Message.msg("1", "judy", "Team CSEN503", 1733600000000L, "hello"));
        roundTrip(Message.msg("1", "judy", "sara", 1733600000000L, ""));
        roundTrip(new Message("msg", "1", "judy", "sara", 5, "c2VjcmV0==", true, ""));
        roundTrip(Message.serverAck("1", 1733600000100L));
        roundTrip(Message.receiverAck("2", "sara", "judy", 1733600000200L, "1"));
        roundTrip(Message.hello("sara"));
        roundTrip(Message.error("bad JSON"));
    }

    @Test
    public void specialCharactersArriveUnchanged() throws Exception {
        roundTrip(Message.msg("1", NASTY, NASTY, 1, NASTY));
    }

    @Test
    public void readsTheAgreedJsonFormat() throws Exception {
        Message m = new JsonCodec().decode(
                "{\"type\":\"msg\", \"id\":\"x\", \"from\":\"judy\", \"to\":\"sara\", \"ts\":1733600000000, \"body\":\"hello\"}");
        assertEquals(Message.msg("x", "judy", "sara", 1733600000000L, "hello"), m);
    }

    @Test
    public void pipeFrameLooksLikeTheSpec() {
        PipeCodec c = new PipeCodec();
        assertEquals("M|x|judy|sara|1733600000000|||a\\pb", c.encode(Message.msg("x", "judy", "sara", 1733600000000L, "a|b")));
        assertEquals("A||||1733600000100||x|", c.encode(Message.serverAck("x", 1733600000100L)));
        assertEquals("H||sara|||||", c.encode(Message.hello("sara")));
        assertEquals("E|||||||bad frame", c.encode(Message.error("bad frame")));
    }

    @Test
    public void badInputIsRejected() {
        for (String s : List.of("", "hi", "[]", "null", "{", "{}", "{\"type\":\"msg\"}", "{\"type\":{}}"))
            assertThrows(s, CodecException.class, () -> new JsonCodec().decode(s));
        for (String s : List.of("", "hi", "M|1|a|b", "M|1|a|b|x|||hi", "M||a|b|1|||hi", "M|1|a|b|1|||\\", "M|1|a|b|1|||\\z"))
            assertThrows(s, CodecException.class, () -> new PipeCodec().decode(s));
    }
}
