package edu.guc.chat.protocol;

import java.util.List;

/** Translates between a Message and the text inside one WebSocket frame. One class per protocol. */
public interface MessageCodec {
    String name();

    String encode(Message message);

    Message decode(String frame) throws CodecException;

    /** Server -> phone: the answer to a history request, with the stored messages in it. */
    String encodeHistory(String ackId, long ts, List<Message> messages);
}
