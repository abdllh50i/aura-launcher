import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import java.io.RandomAccessFile;

/**
 * A stand-in for the unit's Bluetooth daemon (gocsdk_8800 plays A2DP through an AudioTrack as root): plays a 16 kHz
 * mono 16-bit WAV through an AudioTrack from a process with no package (uid 0 under app_process), so the audio server
 * marks its track NO_MEDIA_PROJECTION as it does the daemon's. Emulator only:
 *   javac --release 8 -cp android.jar RootPlay.java; d8 --output . RootPlay.class; adb push classes.dex /data/local/tmp/rootplay.dex
 *   adb root; adb shell "CLASSPATH=/data/local/tmp/rootplay.dex app_process /system/bin RootPlay /sdcard/x.wav [legacy]"
 */
public class RootPlay {
    public static void main(String[] args) throws Exception {
        RandomAccessFile f = new RandomAccessFile(args[0], "r");
        byte[] b = new byte[(int) f.length()];
        f.readFully(b);
        f.close();
        int i = 12, data = -1, size = 0, rate = 16000;
        while (i + 8 <= b.length) {
            String id = new String(b, i, 4, "US-ASCII");
            int n = (b[i + 4] & 255) | ((b[i + 5] & 255) << 8) | ((b[i + 6] & 255) << 16) | ((b[i + 7] & 255) << 24);
            if (id.equals("fmt ")) rate = (b[i + 12] & 255) | ((b[i + 13] & 255) << 8) | ((b[i + 14] & 255) << 16);
            if (id.equals("data")) { data = i + 8; size = Math.min(n, b.length - data); break; }
            i += 8 + n;
        }
        if (data < 0) throw new IllegalArgumentException("no data chunk");
        int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack t;
        if (args.length > 1 && args[1].equals("legacy")) {
            t = new AudioTrack(AudioManager.STREAM_MUSIC, rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(min, rate), AudioTrack.MODE_STREAM);
        } else {
            t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(min, rate)).setTransferMode(AudioTrack.MODE_STREAM).build();
        }
        System.out.println("RootPlay: uid " + android.os.Process.myUid() + ", " + rate + " Hz, " + (size / 2) + " samples");
        t.play();
        int off = data, end = data + size;
        while (off < end) {
            int k = Math.min(3200, end - off);
            int w = t.write(b, off, k);
            if (w < 0) { System.out.println("RootPlay: write " + w); break; }
            off += w;
        }
        t.stop();
        t.release();
        System.out.println("RootPlay: done");
    }
}
