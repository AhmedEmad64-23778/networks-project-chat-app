package edu.guc.chat.protocol;

/** The received text is not a valid message. The connection stays open; the phone gets an error. */
public class CodecException extends Exception {
    public CodecException(String reason) {
        super(reason);
    }
}
