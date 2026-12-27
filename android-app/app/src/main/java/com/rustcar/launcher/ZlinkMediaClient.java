package com.rustcar.launcher;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Reads the Android Auto track from ZLink. ZLink offers the phone's media messages on a local port:
 * an 8-byte header (type, length; little endian) followed by an Android Auto protobuf message.
 * The port is undocumented (seen in ZLink 6.1.07), so anything unexpected just ends the connection.
 *
 * ZLink writes to this socket while holding a lock, so the reader must never stop reading.
 */
final class ZlinkMediaClient {
    interface Listener {
        /** Position is in seconds. Called on the main thread, about once a second while playing. */
        void onPlayback(boolean playing, int positionSec);

        void onTrack(String title, String artist, String album, int durationSec, Bitmap art);

        void onClosed();
    }

    private static final String TAG = "ZlinkMedia";
    private static final int PORT = 1555;
    private static final int TYPE_PLAYBACK = 4;
    private static final int TYPE_TRACK = 5;
    private static final int STATE_PLAYING = 2;
    private static final int MAX_MESSAGE = 8 * 1024 * 1024;
    private static final long RETRY_MS = 3000L;

    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean closed;
    private volatile Socket socket;

    ZlinkMediaClient(Listener listener) {
        this.listener = listener;
        Thread t = new Thread(this::run, "zlink-media");
        t.setDaemon(true);
        t.start();
    }

    void close() {
        closed = true;
        Socket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {}
        }
    }

    private void run() {
        while (!closed) {
            boolean connected = false;
            try (Socket s = new Socket()) {
                socket = s;
                s.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), PORT), 2000);
                connected = true;
                Log.i(TAG, "connected");
                read(new DataInputStream(s.getInputStream()));
            } catch (IOException | RuntimeException e) {
                if (connected && !closed) Log.i(TAG, "closed: " + e);
            }
            if (connected) post(listener::onClosed);
            try {
                Thread.sleep(RETRY_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void post(Runnable r) {
        main.post(() -> {
            if (!closed) r.run();
        });
    }

    private void read(DataInputStream in) throws IOException {
        byte[] head = new byte[8];
        while (!closed) {
            in.readFully(head);
            ByteBuffer h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
            int type = h.getInt();
            int len = h.getInt();
            if (len < 0 || len > MAX_MESSAGE) throw new IOException("bad length " + len);
            byte[] body = new byte[len];
            in.readFully(body);
            if (type != TYPE_PLAYBACK) Log.i(TAG, "message " + type + ", " + len + " bytes");
            try {
                if (type == TYPE_PLAYBACK) parsePlayback(body);
                else if (type == TYPE_TRACK) parseTrack(body);
            } catch (RuntimeException e) {
                Log.w(TAG, "unreadable message " + type, e);
            }
        }
    }

    private void parsePlayback(byte[] body) {
        Proto p = new Proto(body);
        int state = 0;
        int position = 0;
        while (p.next()) {
            if (p.field == 1) state = (int) p.number;
            else if (p.field == 3) position = (int) p.number;
        }
        final boolean playing = state == STATE_PLAYING;
        final int pos = Math.max(0, position);
        post(() -> listener.onPlayback(playing, pos));
    }

    private void parseTrack(byte[] body) {
        Proto p = new Proto(body);
        String title = "";
        String artist = "";
        String album = "";
        int duration = 0;
        Bitmap art = null;
        while (p.next()) {
            if (p.field == 1) title = p.text();
            else if (p.field == 2) artist = p.text();
            else if (p.field == 3) album = p.text();
            else if (p.field == 4 && p.length > 0) art = decode(body, p.start, p.length);
            else if (p.field == 6) duration = (int) p.number;
        }
        final String t = title, ar = artist, al = album;
        final int d = Math.max(0, duration);
        final Bitmap b = art;
        post(() -> listener.onTrack(t, ar, al, d, b));
    }

    private static Bitmap decode(byte[] data, int start, int length) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, start, length, o);
        o.inSampleSize = 1;
        while (Math.min(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= 320) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(data, start, length, o);
    }

    /** Minimal protobuf field reader; malformed input throws a RuntimeException. */
    private static final class Proto {
        private final byte[] b;
        private int i;
        int field;
        long number;
        int start;
        int length;

        Proto(byte[] b) {
            this.b = b;
        }

        boolean next() {
            if (i >= b.length) return false;
            long key = varint();
            field = (int) (key >>> 3);
            number = 0;
            length = 0;
            switch ((int) (key & 7)) {
                case 0: number = varint(); break;
                case 1: i += 8; break;
                case 2:
                    long n = varint();
                    if (n < 0 || n > b.length - i) throw new IllegalArgumentException("bad field length");
                    start = i;
                    length = (int) n;
                    i += length;
                    break;
                case 5: i += 4; break;
                default: throw new IllegalArgumentException("bad wire type");
            }
            return true;
        }

        String text() {
            return new String(b, start, length, StandardCharsets.UTF_8).trim();
        }

        private long varint() {
            long r = 0;
            for (int s = 0; s < 64; s += 7) {
                byte c = b[i++];
                r |= (long) (c & 0x7F) << s;
                if (c >= 0) return r;
            }
            throw new IllegalArgumentException("bad varint");
        }
    }
}
