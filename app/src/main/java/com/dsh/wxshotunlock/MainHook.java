package com.dsh.wxshotunlock;

import android.app.Activity;
import android.view.SurfaceView;
import android.view.Window;
import android.view.WindowManager;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

import java.util.concurrent.Executor;

public class MainHook implements IXposedHookLoadPackage {

    static final int FLAG_SECURE = 0x00002000;
    static final String TARGET_PKG = "com.tencent.mm";

    @Override
    public void handleLoadPackage(final LoadPackageParam lpp) {
        if (!TARGET_PKG.equals(lpp.packageName)) return;

        // 1) Window.setFlags / addFlags / clearFlags：入口参数里剥掉 FLAG_SECURE
        //    覆盖所有 "getWindow().setFlags(FLAG_SECURE, FLAG_SECURE)" 的调用路径
        XposedBridge.hookAllMethods(Window.class, "setFlags", stripArg0());
        XposedBridge.hookAllMethods(Window.class, "addFlags", stripArg0());
        XposedBridge.hookAllMethods(Window.class, "clearFlags", stripArg0());

        // 2) setAttributes：有人先 new LayoutParams(FLAG_SECURE) 再 setAttributes，同样剥掉
        XposedHelpers.findAndHookMethod(Window.class, "setAttributes",
                WindowManager.LayoutParams.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        WindowManager.LayoutParams lp =
                                (WindowManager.LayoutParams) param.args[0];
                        if (lp != null && (lp.flags & FLAG_SECURE) != 0) {
                            lp.flags &= ~FLAG_SECURE;
                        }
                    }
                });

        // 3) PhoneWindow.generateLayout：兜底。标志位最终在这里算完送到 WMS，
        //    出口处再清一次，防止内部私有路径漏网
        try {
            Class<?> phoneWindow = Class.forName("com.android.internal.policy.PhoneWindow");
            XposedBridge.hookAllMethods(phoneWindow, "generateLayout", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object win = param.thisObject;
                    Object attrs = XposedHelpers.callMethod(win, "getAttributes");
                    if (attrs instanceof WindowManager.LayoutParams) {
                        WindowManager.LayoutParams lp = (WindowManager.LayoutParams) attrs;
                        if ((lp.flags & FLAG_SECURE) != 0) {
                            lp.flags &= ~FLAG_SECURE;
                            XposedHelpers.callMethod(win, "setAttributes", lp);
                        }
                    }
                }
            });
        } catch (Throwable ignored) { }

        // 4) API 33+：Activity.setRecentsScreenshotEnabled(false) 禁最近任务截图 → 变 no-op
        try {
            XposedHelpers.findAndHookMethod(Activity.class, "setRecentsScreenshotEnabled",
                    boolean.class, XC_MethodReplacement.returnConstant(null));
        } catch (Throwable ignored) { }

        // 5) API 34+：registerScreenCaptureCallback 截屏检测回调 → 注册被吞掉，微信收不到通知
        try {
            XposedHelpers.findAndHookMethod(Activity.class, "registerScreenCaptureCallback",
                    Executor.class, Activity.ScreenCaptureCallback.class,
                    XC_MethodReplacement.returnConstant(null));
        } catch (Throwable ignored) { }

        // 6) SurfaceView.setSecure(true)（个别悬浮窗/播放器用）→ no-op
        try {
            XposedHelpers.findAndHookMethod(SurfaceView.class, "setSecure",
                    boolean.class, XC_MethodReplacement.returnConstant(null));
        } catch (Throwable ignored) { }
    }

    static XC_MethodHook stripArg0() {
        return new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args.length > 0 && param.args[0] instanceof Integer) {
                    int flags = (Integer) param.args[0];
                    if ((flags & FLAG_SECURE) != 0) {
                        param.args[0] = flags & ~FLAG_SECURE;
                    }
                }
            }
        };
    }
}
