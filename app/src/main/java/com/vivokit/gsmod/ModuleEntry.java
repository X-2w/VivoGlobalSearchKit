package com.vivokit.gsmod;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** LSPosed 入口（assets/xposed_init 指向本类）。 */
public class ModuleEntry implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (lp == null || !Hooks.PKG.equals(lp.packageName)) return;
        try {
            Hooks.install(lp);
        } catch (Throwable t) {
            XposedBridge.log("[VivoSearchKit] install failed: " + t);
        }
    }
}
