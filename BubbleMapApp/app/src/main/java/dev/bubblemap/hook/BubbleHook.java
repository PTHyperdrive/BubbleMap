package dev.bubblemap.hook;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.PixelFormat;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.util.Log;
import android.view.Surface;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Injected into com.oplus.ebadge by BubbleMap's patcher (in-app, or patch/patch.ps1 on a PC). Replaces the single
 * MediaProjection.createVirtualDisplay() call in BadgeScreenCastService so the Bubble preview
 * shows what BubbleMap draws. If BubbleMap is absent, not armed or anything fails, the stock
 * screen capture runs unchanged.
 */
public final class BubbleHook {
    private static final String TAG = "BubbleHook";
    private static final String DESCRIPTOR = "dev.bubblemap.link";
    private static final int ATTACH = IBinder.FIRST_CALL_TRANSACTION;
    private static final int DETACH = IBinder.FIRST_CALL_TRANSACTION + 1;
    private static final int MODE_STOCK = 0;
    private static final int MODE_DRAWN = 1;
    private static final int MODE_MIRROR = 2;

    private static final Executor EXECUTOR = Executors.newSingleThreadExecutor();
    /** True while BubbleMap draws the preview itself: the screen capture is then only a dummy. */
    private static volatile boolean drawing;
    private static volatile Context appContext;
    private static volatile IBinder link;
    private static ServiceConnection connection;
    private static ImageReader throwaway;

    private BubbleHook() {
    }

    /** Called right before the patched call with BadgeScreenCastService as the context. */
    public static void setContext(Context c) {
        if (appContext == null && c != null) {
            Context app = c.getApplicationContext();
            appContext = app != null ? app : c;
        }
    }

    /**
     * Replaces BadgeScreenCastService's MediaProjection.registerCallback(). Android stops screen capture when the
     * phone locks (STOP_REASON_KEYGUARD); in map mode that capture is a 2x2 dummy, so the stop (and "content
     * hidden" signals) are not passed on and the preview keeps running with the screen off. In stock and mirror
     * mode everything is forwarded unchanged.
     */
    public static void registerCallback(MediaProjection projection, final MediaProjection.Callback cb,
            Handler handler) {
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                if (drawing) {
                    Log.i(TAG, "screen capture stopped (lock/screen off) - map preview keeps running");
                    return;
                }
                cb.onStop();
            }

            @Override
            public void onCapturedContentResize(int width, int height) {
                if (!drawing) cb.onCapturedContentResize(width, height);
            }

            @Override
            public void onCapturedContentVisibilityChanged(boolean isVisible) {
                if (!drawing) cb.onCapturedContentVisibilityChanged(isVisible);
            }
        }, handler);
    }

    /**
     * Called first thing in CameraPreviewViewModel's SCREEN_OFF receiver (com.oplus.ebadge.camera.f0$i),
     * which otherwise stops the Bubble preview when the phone screen turns off. True = ignore the broadcast.
     */
    public static boolean ignoreScreenOff() {
        if (drawing) Log.i(TAG, "screen off - keeping the map preview running");
        return drawing;
    }

    /**
     * Filters the renderer's "a camera is open" switch (zo.w.F). With a camera open OPPO shifts the visible
     * circle up by 0.15 x (1 - 1/scale) to follow a camera viewfinder; for the map that only makes the layout
     * jump whenever any camera opens or closes, so while BubbleMap draws the crop stays centred.
     */
    public static boolean viewfinder(boolean cameraOpen) {
        if (drawing && cameraOpen) {
            Log.i(TAG, "camera opened - keeping the map crop centred");
            return false;
        }
        return cameraOpen;
    }

    public static VirtualDisplay createVirtualDisplay(MediaProjection projection, String name, int width,
            int height, int dpi, int flags, Surface surface, VirtualDisplay.Callback callback, Handler handler) {
        drawing = false;
        try {
            IBinder b = connect();
            if (b != null) {
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken(DESCRIPTOR);
                    data.writeInt(width);
                    data.writeInt(height);
                    data.writeInt(dpi);
                    surface.writeToParcel(data, 0);
                    b.transact(ATTACH, data, reply, 0);
                    reply.readException();
                    int mode = reply.readInt();
                    Log.i(TAG, "attach " + width + "x" + height + " dpi=" + dpi + " -> mode " + mode);
                    if (mode == MODE_DRAWN) {
                        // No detach on projection stop here: BubbleMap notices when OPPO drops the surface.
                        drawing = true;
                        return projection.createVirtualDisplay(name, 2, 2, dpi, flags, throwawaySurface(handler),
                                callback, handler);
                    }
                    if (mode == MODE_MIRROR) {
                        int cw = reply.readInt();
                        int ch = reply.readInt();
                        int cdpi = reply.readInt();
                        Surface input = Surface.CREATOR.createFromParcel(reply);
                        watchStop(projection, b, handler);
                        return projection.createVirtualDisplay(name, cw, ch, cdpi, flags, input, callback, handler);
                    }
                } finally {
                    data.recycle();
                    reply.recycle();
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "BubbleMap link failed, using stock capture", t);
        }
        return projection.createVirtualDisplay(name, width, height, dpi, flags, surface, callback, handler);
    }

    /** The in-app patcher doesn't insert setContext(): fall back to the process' Application. */
    private static Context context() {
        Context c = appContext;
        if (c != null) return c;
        try {
            Object app = Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
            if (app instanceof Context) appContext = (Context) app;
        } catch (Throwable t) {
            Log.w(TAG, "no application context", t);
        }
        return appContext;
    }

    private static IBinder connect() throws InterruptedException {
        IBinder b = link;
        if (b != null && b.isBinderAlive()) return b;
        Context c = context();
        if (c == null) return null;
        final CountDownLatch latch = new CountDownLatch(1);
        ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName n, IBinder service) {
                link = service;
                latch.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName n) {
                link = null;
            }

            @Override
            public void onNullBinding(ComponentName n) {
                latch.countDown();
            }
        };
        Intent intent = new Intent().setComponent(
                new ComponentName("dev.bubblemap", "dev.bubblemap.link.BubbleLinkService"));
        boolean bound;
        try {
            bound = c.bindService(intent, Context.BIND_AUTO_CREATE, EXECUTOR, conn);
        } catch (SecurityException e) {
            Log.w(TAG, "no permission to bind BubbleMap", e);
            return null;
        }
        if (!bound) {
            try {
                c.unbindService(conn);
            } catch (Throwable ignored) {
            }
            return null;
        }
        ServiceConnection old = connection;
        connection = conn;
        if (old != null) {
            try {
                c.unbindService(old);
            } catch (Throwable ignored) {
            }
        }
        latch.await(3, TimeUnit.SECONDS);
        return link;
    }

    private static void watchStop(MediaProjection projection, final IBinder b, Handler handler) {
        Handler h = handler != null ? handler : new Handler(Looper.getMainLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                Parcel data = Parcel.obtain();
                try {
                    data.writeInterfaceToken(DESCRIPTOR);
                    b.transact(DETACH, data, null, IBinder.FLAG_ONEWAY);
                } catch (Throwable ignored) {
                } finally {
                    data.recycle();
                }
            }
        }, h);
    }

    private static synchronized Surface throwawaySurface(Handler handler) {
        if (throwaway == null) {
            throwaway = ImageReader.newInstance(2, 2, PixelFormat.RGBA_8888, 2);
            throwaway.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader r) {
                    Image i = r.acquireLatestImage();
                    if (i != null) i.close();
                }
            }, handler != null ? handler : new Handler(Looper.getMainLooper()));
        }
        return throwaway.getSurface();
    }
}
