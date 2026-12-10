package edu.guc.chat.protocol;

import java.nio.charset.StandardCharsets;

/** Protocol comparison for the PDF: size and encode/decode time. Run main() on the demo laptop. */
public class CodecBenchmark {
    private static final int WARM_UP = 200_000; // lets Java optimise the code before we measure
    private static final int RUNS = 200_000;
    private static long sink = 0;               // stops Java from skipping work whose result is unused

    public static void main(String[] args) throws CodecException {
        System.out.println("codec | body chars | msg bytes | ack bytes | encode us | decode us");
        for (int size : new int[]{10, 100, 1000}) {
            measure(new JsonCodec(), size);
            measure(new PipeCodec(), size);
        }
        System.out.println("(" + RUNS + " runs each, ignore this number: " + sink + ")");
    }

    private static void measure(MessageCodec c, int size) throws CodecException {
        String id = "123e4567-e89b-12d3-a456-426614174000";
        Message m = Message.msg(id, "judy", "sara", 1733600000000L, "a".repeat(size));
        String frame = c.encode(m);
        run(c, m, frame, WARM_UP);
        long[] t = run(c, m, frame, RUNS);
        System.out.printf("%s | %d | %d | %d | %.2f | %.2f%n", c.name(), size, bytes(frame),
                bytes(c.encode(Message.serverAck(id, 1733600000100L))), t[0] / 1000.0 / RUNS, t[1] / 1000.0 / RUNS);
    }

    private static long[] run(MessageCodec c, Message m, String frame, int times) throws CodecException {
        long start = System.nanoTime();
        for (int i = 0; i < times; i++) sink += c.encode(m).length();
        long middle = System.nanoTime();
        for (int i = 0; i < times; i++) sink += c.decode(frame).body().length();
        return new long[]{middle - start, System.nanoTime() - middle};
    }

    private static int bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }
}
