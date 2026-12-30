package ai.muse.passport;

import java.util.ArrayDeque;

/** Access only on PassportBLE. The recording keeps its initial route until the last DATA. */
final class XiaoUpload {
    private int recording=-1;

    void reset() { recording=-1; }

    boolean priority(BridgeProtocol.Message m, boolean xiaoStream) {
        if (m.type()==BridgeProtocol.OPEN) {
            if (xiaoStream) recording=m.id();
            else if (m.id()==recording) reset();
            return xiaoStream;
        }
        if (m.id()!=recording) return false;
        if (m.type()==BridgeProtocol.CANCEL) {
            reset();
            return true;
        }
        if (m.type()!=BridgeProtocol.DATA) return false;
        if (m.body().length==0 || m.body()[0]!=0) reset();
        return true;
    }

    // ESP32 parses standalone ACKs before its message reassembler. Never move
    // the in-flight write: Android's callback removes exactly the queue head.
    static <T> void insertAck(ArrayDeque<T> queue, boolean busy, T ack) {
        T inFlight=busy ? queue.removeFirst() : null;
        queue.addFirst(ack);
        if (busy) queue.addFirst(inFlight);
    }
}
