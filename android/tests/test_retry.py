"""Run the real download retry helper."""
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_empty_speech import JAVAC, ROOT

HARNESS = r'''
package ai.muse.passport;
import java.io.IOException;
class RetryHarness {
    static class Fatal extends IOException implements Retry.Permanent {}
    static int calls;
    static void require(boolean value){if(!value)throw new AssertionError("calls="+calls);}
    static boolean fails(long budget,long[] delays,Retry.Check check,Retry.Attempt attempt) {
        calls=0;
        try{Retry.run(budget,delays,check,attempt);return false;}catch(Exception e){return true;}
    }
    public static void main(String[] args) {
        long[] delays={10,10,10};
        require(!fails(5000,delays,()->{},left->{if(++calls<3)throw new IOException("HTTP 404");}) && calls==3);
        require(fails(5000,delays,()->{},left->{calls++;throw new IOException("HTTP 404");}) && calls==4);
        require(fails(5000,delays,()->{},left->{calls++;throw new Fatal();}) && calls==1);
        require(fails(200,new long[]{1000},()->{},left->{calls++;require(left<=200);throw new IOException();}) && calls==1);
        boolean[] stopped={false};long start=System.nanoTime();
        require(fails(60000,new long[]{30000},()->{if(stopped[0])throw new InterruptedException();},left->{
            calls++;new Thread(()->{try{Thread.sleep(100);}catch(InterruptedException e){}stopped[0]=true;}).start();throw new IOException();}) && calls==1);
        require(System.nanoTime()-start<5_000_000_000L);
    }
}
'''


@unittest.skipUnless(JAVAC, 'Java toolchain unavailable')
class RetryTest(unittest.TestCase):
    def test_retries_passing_failures_only_and_stops_on_cancel(self):
        with tempfile.TemporaryDirectory() as directory:
            java = Path(directory) / 'RetryHarness.java'
            java.write_text(HARNESS)
            subprocess.run([JAVAC, '-d', directory, str(java), str(ROOT / 'android/app/src/main/java/ai/muse/passport/Retry.java')], check=True)
            subprocess.run([str(Path(JAVAC).with_name('java')), '-cp', directory, 'ai.muse.passport.RetryHarness'], check=True)
