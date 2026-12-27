package com.rustcar.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * Music of a phone connected by plain Bluetooth, through the NWD head unit's own Bluetooth service.
 * The unit's Bluetooth module is not Android's, so there is no media session and media keys only
 * reach it indirectly. The service has no public interface: the numbers below are its call codes
 * (com.bt.bc03 2.5.7). Does nothing on units without that service.
 */
final class PhoneMusicClient {

    interface Listener {
        /** Main thread. The phone's Bluetooth audio was connected or lost, or it started or stopped playing. */
        void onPhoneMusicState(boolean connected, boolean playing);

        /** Main thread, about once a second while the phone reports it. */
        void onPhoneMusicProgress(int positionSec, int durationSec);
    }

    static final int PLAY = 0;
    static final int PAUSE = 1;
    static final int NEXT = 2;
    static final int PREVIOUS = 3;

    private static final String SERVICE_PACKAGE = "com.bt.bc03";
    private static final String SERVICE_CLASS = "com.bt.bc03.BTService";
    private static final String SERVICE_ACTION = "com.bt.ACTION_START_SERVICE";
    private static final String SERVICE_INTERFACE = "com.bt.BTFeature";
    private static final int CALL_CONTROL = 23;
    private static final int CALL_IS_PLAYING = 24;
    private static final int CALL_REGISTER_CALLBACK = 33;
    private static final int CALL_UNREGISTER_CALLBACK = 34;
    private static final int CALL_IS_AUDIO_CONNECTED = 36;
    private static final int CALL_SET_MUTE = 39;
    private static final int CALL_IS_MUTED = 59;
    private static final int CALL_ANNOUNCE_TRACK = 60;

    private static final String CALLBACK_INTERFACE = "com.bt.BTPIMCallback";
    private static final int CALLBACK_PROGRESS = 4;
    private static final int CALLBACK_LAST = 5;

    private static final long POLL_MS = 3000L;
    private static final long REBIND_MS = 5000L;

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("phone-music");
    private final Handler worker;

    private boolean bound;      // main thread
    private boolean closed;     // main thread
    private boolean connected;  // main thread
    private boolean playing;    // main thread
    private volatile boolean polling;
    private volatile IBinder service;
    private boolean announced;  // worker thread: track asked for since the phone connected

    private final Binder callback = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                if (reply != null) reply.writeString(CALLBACK_INTERFACE);
                return true;
            }
            if (code < FIRST_CALL_TRANSACTION || code > CALLBACK_LAST) {
                return super.onTransact(code, data, reply, flags);
            }
            // The same callback also carries contacts, calls and messages: those are never read
            if (code == CALLBACK_PROGRESS) {
                data.enforceInterface(CALLBACK_INTERFACE);
                int a = data.readInt();
                int b = data.readInt();
                // A position never exceeds its duration, so the order of the two does not matter
                final int position = Math.max(0, Math.min(a, b));
                final int duration = Math.max(0, Math.max(a, b));
                main.post(() -> {
                    if (!closed) listener.onPhoneMusicProgress(position, duration);
                });
            }
            if (reply != null) reply.writeNoException();
            return true;
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = binder;
            worker.post(() -> {
                announced = false;
                sendCallback(CALL_REGISTER_CALLBACK);
            });
            refresh();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
            report(false, false); // Android reconnects on its own when the service restarts
        }

        @Override
        public void onBindingDied(ComponentName name) {
            service = null;
            unbind();
            report(false, false);
            main.postDelayed(PhoneMusicClient.this::bind, REBIND_MS);
        }
    };

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            worker.removeCallbacks(this);
            if (service == null) return;
            final boolean isConnected = ask(CALL_IS_AUDIO_CONNECTED);
            final boolean isPlaying = isConnected && ask(CALL_IS_PLAYING);
            if (!isConnected) {
                announced = false;
            } else if (!announced) {
                announced = true;
                call(CALL_ANNOUNCE_TRACK, null); // answered with the usual track broadcast
            }
            main.post(() -> report(isConnected, isPlaying));
            if (polling && isConnected) worker.postDelayed(this, POLL_MS);
        }
    };

    PhoneMusicClient(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
        thread.start();
        worker = new Handler(thread.getLooper());
        bind();
    }

    /** Whether to keep checking the phone; off while hidden or while Android Auto plays the music. */
    void setPolling(boolean on) {
        polling = on;
        if (on) refresh();
    }

    void refresh() {
        worker.post(poll);
    }

    boolean isConnected() {
        return connected;
    }

    boolean isPlaying() {
        return playing;
    }

    void control(int command) {
        worker.post(() -> {
            if (command != PAUSE && ask(CALL_IS_MUTED)) call(CALL_SET_MUTE, 0);
            call(CALL_CONTROL, command);
        });
        worker.postDelayed(poll, 500L);
        worker.postDelayed(poll, 1500L);
    }

    void close() {
        closed = true;
        main.removeCallbacksAndMessages(null);
        worker.removeCallbacksAndMessages(null);
        worker.post(() -> sendCallback(CALL_UNREGISTER_CALLBACK));
        worker.post(() -> main.post(this::unbind));
        thread.quitSafely();
    }

    private void bind() {
        if (closed || bound) return;
        Intent intent = new Intent(SERVICE_ACTION).setClassName(SERVICE_PACKAGE, SERVICE_CLASS);
        try {
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE);
        } catch (SecurityException e) {
            bound = false;
        }
    }

    private void unbind() {
        if (!bound) return;
        bound = false;
        context.unbindService(connection);
    }

    private void report(boolean nowConnected, boolean nowPlaying) {
        if (closed || (nowConnected == connected && nowPlaying == playing)) return;
        connected = nowConnected;
        playing = nowPlaying;
        listener.onPhoneMusicState(nowConnected, nowPlaying);
    }

    private boolean ask(int code) {
        return call(code, null) != 0;
    }

    private void sendCallback(int code) {
        IBinder target = service;
        if (target == null) return;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_INTERFACE);
            data.writeStrongBinder(callback);
            target.transact(code, data, reply, 0);
            reply.readException();
        } catch (RemoteException | RuntimeException ignored) {
            // Service went away or refused: the plain track broadcasts still work
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** The service's integer or boolean answer, 0 when it gives none. */
    private int call(int code, Integer argument) {
        IBinder target = service;
        if (target == null) return 0;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_INTERFACE);
            if (argument != null) data.writeInt(argument);
            if (!target.transact(code, data, reply, 0)) return 0;
            reply.readException();
            return reply.dataAvail() >= 4 ? reply.readInt() : 0;
        } catch (RemoteException | RuntimeException e) {
            return 0;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
