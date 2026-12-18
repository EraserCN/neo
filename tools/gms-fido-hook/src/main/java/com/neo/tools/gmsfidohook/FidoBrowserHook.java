package com.neo.tools.gmsfidohook;

import android.content.Context;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed module for com.google.android.gms.
 *
 * GMS gates its FIDO2 browser API behind a signing-certificate allowlist
 * (log: "Rejecting browser request from <pkg> because the hash of the
 * certificate (...) is not recognised."). The check lives in obfuscated
 * class cknw#android/content/Context, String, ByteBuffer)Z, called from the
 * Fido browser API service for every browser request.
 *
 * This hook forces that check to return true, but only when the calling
 * package is com.neo.browser, so the allowlist is relaxed for our own app
 * on our own rooted test device without affecting other callers.
 *
 * NOTE: class/method names are R8-obfuscated and may change with GMS
 * updates; re-locate them if a GMS update breaks the hook.
 */
public class FidoBrowserHook implements IXposedHookLoadPackage {

    private static final String TAG = "gms-fido-hook";
    private static final String GMS_PACKAGE = "com.google.android.gms";
    private static final String ALLOWED_CALLER = "com.neo.browser";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!GMS_PACKAGE.equals(lpparam.packageName)) {
            return;
        }
        try {
            Class<?> checkClass = XposedHelpers.findClass("cknw", lpparam.classLoader);
            Method checkMethod = XposedHelpers.findMethodExact(
                    checkClass, "a", Context.class, String.class, ByteBuffer.class);
            XposedBridge.hookMethod(checkMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object callingPackage = param.args.length > 1 ? param.args[1] : null;
                    if (ALLOWED_CALLER.equals(callingPackage)) {
                        XposedBridge.log(TAG + ": cknw.a called for " + callingPackage + " -> forcing true");
                        param.setResult(Boolean.TRUE);
                    }
                }
            });
            XposedBridge.log(TAG + ": hooked cknw.a(cert allowlist check)");
            patchBrowserAllowlistSet(lpparam.classLoader);
            patchCredmanAllowlist(lpparam.classLoader);
        } catch (Throwable t) {
            // GMS may rename obfuscated classes on update; the framework-level
            // PackageManager spoof below keeps working without any GMS names.
            XposedBridge.log(TAG + ": obfuscated gates unavailable (" + t + "), relying on pm spoof");
        }
        patchPackageInfoSigningSpoof();
    }

    /**
     * Name-stable primary gate: GMS resolves the caller's signing certificate
     * through the framework IPackageManager (AOSP code, never R8-renamed by
     * GMS). Redirect signing-cert lookups for com.neo.browser to
     * org.mozilla.firefox so GMS' allowlist check sees a recognised
     * certificate regardless of how its own classes are named.
     */
    private static void patchPackageInfoSigningSpoof() {
        // GET_SIGNATURES | GET_SIGNING_CERTIFICATES
        final int SIGNING_FLAGS = 0x00000020 | 0x08000000;
        try {
            Class<?> proxy = Class.forName("android.content.pm.IPackageManager$Stub$Proxy");
            int hooked = 0;
            for (Method m : proxy.getDeclaredMethods()) {
                if (!"getPackageInfo".equals(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 0 || pt[0] != String.class) continue;
                int flagIdx = -1;
                for (int i = 1; i < pt.length; i++) {
                    if (pt[i] == int.class) { flagIdx = i; break; }
                }
                if (flagIdx == -1) continue;
                final int idx = flagIdx;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!ALLOWED_CALLER.equals(param.args[0])) return;
                        int flags = (Integer) param.args[idx];
                        if ((flags & SIGNING_FLAGS) == 0) return;
                        param.args[0] = "org.mozilla.firefox";
                        XposedBridge.log(TAG + ": spoofed signing-cert lookup " + ALLOWED_CALLER + " -> firefox");
                    }
                });
                hooked++;
            }
            XposedBridge.log(TAG + ": hooked " + hooked + " getPackageInfo overloads (signing spoof)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": pm spoof failed: " + t);
        }
    }

    /**
     * Gate 2b: the Credential Manager integration checks callers against a
     * remote-config allowlist (bjff.f filters packages through kjhv.a()).
     * Append our package to the returned collection so the credential UI
     * is allowed to run for com.neo.browser.
     */
    private static void patchCredmanAllowlist(ClassLoader classLoader) {
        try {
            Class<?> kjhv = XposedHelpers.findClass("kjhv", classLoader);
            Method a = XposedHelpers.findMethodExact(kjhv, "a");
            XposedBridge.hookMethod(a, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object r = param.getResult();
                    if (r instanceof java.util.Collection) {
                        try {
                            @SuppressWarnings("unchecked")
                            java.util.Collection<Object> col = (java.util.Collection<Object>) r;
                            boolean added = col.add(ALLOWED_CALLER);
                            XposedBridge.log(TAG + ": credman allowlist add=" + added + " type=" + r.getClass().getName());
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + ": credman allowlist add failed: " + t);
                        }
                    } else {
                        XposedBridge.log(TAG + ": credman allowlist type=" + (r == null ? "null" : r.getClass().getName()));
                        addToWrappedCollections(r);
                    }
                }
            });
            XposedBridge.log(TAG + ": hooked kjhv.a (credman allowlist)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": credman hook failed: " + t);
        }
    }

    /**
     * Gate 2: cknw.&lt;clinit&gt; builds a static Set of allowlisted browser
     * package names (firefox, vivaldi, ...); the Fido operation service
     * rejects callers absent from it without showing any UI. Append our
     * package to the set once after class init.
     */
    private static void patchBrowserAllowlistSet(ClassLoader classLoader) {
        try {
            Class<?> cknw = XposedHelpers.findClass("cknw", classLoader);
            for (java.lang.reflect.Field f : cknw.getDeclaredFields()) {
                try {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object value = f.get(null);
                    if (value instanceof java.util.Set) {
                        @SuppressWarnings("unchecked")
                        java.util.Set<Object> set = (java.util.Set<Object>) value;
                        boolean added = set.add(ALLOWED_CALLER);
                        XposedBridge.log(TAG + ": allowlist set " + f.getName() + " added=" + added);
                    }
                } catch (Throwable ignored) {
                    // per-field: skip inaccessible statics (e.g. final ByteBuffer fields)
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": allowlist set patch failed: " + t);
        }
    }

    /**
     * The allowlist wrapper (jxob) does not implement Collection directly;
     * mutate any Collection it exposes via fields or no-arg getters so the
     * package filter accepts com.neo.browser.
     */
    @SuppressWarnings("unchecked")
    private static void addToWrappedCollections(Object root) {
        if (root == null) return;
        try {
            for (java.lang.reflect.Field f : root.getClass().getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(root);
                    if (v instanceof java.util.Collection) {
                        boolean added = ((java.util.Collection<Object>) v).add(ALLOWED_CALLER);
                        XposedBridge.log(TAG + ": credman allowlist field " + f.getName() + " added=" + added);
                    }
                } catch (Throwable ignored) {
                }
            }
            for (java.lang.reflect.Method m : root.getClass().getDeclaredMethods()) {
                try {
                    if (m.getParameterCount() != 0 || java.util.Collection.class.isAssignableFrom(m.getReturnType())) {
                        continue;
                    }
                    m.setAccessible(true);
                    Object v = m.invoke(root);
                    if (v instanceof java.util.Collection) {
                        boolean added = ((java.util.Collection<Object>) v).add(ALLOWED_CALLER);
                        XposedBridge.log(TAG + ": credman allowlist method " + m.getName() + " added=" + added);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": addToWrappedCollections failed: " + t);
        }
    }
}
