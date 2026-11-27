package com.vivokit.gsmod;

import android.content.Context;
import android.widget.FrameLayout;

/**
 * 自定义源 tab 的占位页面。
 * 仅作为 ViewPager 的页面存在（用户点击该 tab 时会被拦截并直接打开浏览器），
 * 因此所有方法均为空实现，不参与任何业务逻辑。
 */
public class VskTabView extends FrameLayout implements vo.g {

    public VskTabView(Context context) {
        super(context);
    }

    @Override
    public boolean A() {
        return false;
    }

    @Override
    public void B(int var1) {
    }

    @Override
    public void O(int var1) {
    }

    @Override
    public boolean T() {
        return false;
    }

    @Override
    public void f() {
    }

    @Override
    public boolean g() {
        return false;
    }

    @Override
    public void k(int var1, boolean var2) {
    }

    @Override
    public void m() {
    }

    @Override
    public void setEffectHadReported(boolean var1) {
    }

    @Override
    public void setHadReported(boolean var1) {
    }

    @Override
    public void setResultViewScrollEnable(boolean var1) {
    }

    @Override
    public void setWebViewTimerState(boolean var1) {
    }

    @Override
    public void setWebViewTimerStateForTab(boolean var1) {
    }
}
