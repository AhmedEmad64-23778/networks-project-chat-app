package edu.guc.chat.protocol;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;

/** Protocol 1: every frame is one JSON object. Fields are named, unused fields are left out. */
public class JsonCodec implements MessageCodec {
    private final Gson gson = new GsonBuilder().disableHtmlEscaping().create();

    @Override
    public String name() {
        return "JSON";
    }

    @Override
    public String encode(Message m) {
        JsonObject o = new JsonObject();
        o.addProperty("type", m.type());
        putIfUsed(o, "id", m.id());
        putIfUsed(o, "from", m.from());
        putIfUsed(o, "to", m.to());
        if (m.ts() != 0) o.addProperty("ts", m.ts());
        if (m.type().equals(Message.MSG)) o.addProperty("body", m.body()); // always there, even if empty
        else putIfUsed(o, "body", m.body());
        if (m.enc()) o.addProperty("enc", true);
        putIfUsed(o, "ackId", m.ackId());
        return gson.toJson(o);
    }

    @Override
    public Message decode(String frame) throws CodecException {
        Message m;
        try {
            JsonObject o = gson.getAdapter(JsonElement.class).fromJson(frame).getAsJsonObject();
            m = new Message(text(o, "type"), text(o, "id"), text(o, "from"), text(o, "to"),
                    has(o, "ts") ? o.get("ts").getAsLong() : 0,
                    text(o, "body"),
                    has(o, "enc") && o.get("enc").getAsBoolean(),
                    text(o, "ackId"));
        } catch (IOException | RuntimeException e) {
            throw new CodecException("bad JSON");
        }
        m.validate();
        return m;
    }

    private static void putIfUsed(JsonObject o, String key, String value) {
        if (!value.isEmpty()) o.addProperty(key, value);
    }

    private static boolean has(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull();
    }

    private static String text(JsonObject o, String key) {
        return has(o, key) ? o.get(key).getAsString() : "";
    }
}
