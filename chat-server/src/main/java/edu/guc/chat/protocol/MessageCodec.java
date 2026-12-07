package edu.guc.chat.protocol;

/** Translates between a Message and the text inside one WebSocket frame. One class per protocol. */
public interface MessageCodec {
    String name();

    String encode(Message message);

    Message decode(String frame) throws CodecException;
}
