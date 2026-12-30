package ai.muse.passport;

import java.util.ArrayDeque;
import java.util.Arrays;
import static ai.muse.passport.BridgeProtocol.*;

public class XiaoUploadTest {
    static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }
    static Message msg(int type,int id,int end) {
        return new Message(type,id,23,new byte[]{(byte)end});
    }
    public static void main(String[] args) {
        XiaoUpload x=new XiaoUpload();
        check(!x.priority(msg(OPEN,3,0),false));
        check(!x.priority(msg(DATA,3,0),false));
        check(x.priority(msg(OPEN,4,0),true));
        check(!x.priority(msg(OPEN,5,0),false)); // concurrent history fetch
        check(!x.priority(msg(DATA,3,1),false));
        check(x.priority(msg(DATA,4,0),false));
        check(x.priority(msg(DATA,4,1),false));
        check(!x.priority(msg(DATA,4,1),false));
        check(x.priority(msg(OPEN,4,0),true));
        check(x.priority(msg(CANCEL,4,0),false));
        check(!x.priority(msg(DATA,4,0),false));
        check(x.priority(msg(OPEN,4,0),true));
        x.reset();
        check(!x.priority(msg(DATA,4,0),false));

        for (int n:new int[]{0,1,65,256,300}) for (boolean busy:new boolean[]{true,false}) {
            if (n==0 && busy) continue;
            ArrayDeque<Integer> q=new ArrayDeque<>();
            for (int i=0;i<n;i++) q.addLast(i);
            XiaoUpload.insertAck(q,busy,-1);
            check(new java.util.ArrayList<>(q).indexOf(-1)==(busy?1:0));
            q.remove(Integer.valueOf(-1));
            for (int i=0;i<n;i++) check(q.removeFirst()==i);
            check(q.isEmpty());
        }
        byte[] image=new byte[MAX_MESSAGE];
        new java.util.Random(42).nextBytes(image);
        var parts=new ArrayDeque<>(packets(RESPONSE,5,1,image,140));
        var ack=packets(ACK,23,2,new byte[0],140).get(0);
        XiaoUpload.insertAck(parts,true,ack);
        BridgeProtocol receiver=new BridgeProtocol();
        Message result=null;
        for (byte[] p:parts) {
            if (p[0]==ACK) { check(u16(p,2)==23); continue; }
            result=receiver.feed(p);
        }
        check(result!=null && Arrays.equals(result.body(),image));
        System.out.println("PASS XiaoZhi ACK routing, write order and image reassembly");
    }
}
