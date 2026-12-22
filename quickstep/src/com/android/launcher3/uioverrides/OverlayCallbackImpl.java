/*
 * Copyright (C) 2016 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3.uioverrides;

import android.app.Activity;
import android.app.Application;
import android.content.SharedPreferences;
import android.content.SharedPreferences.OnSharedPreferenceChangeListener;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.Nullable;

import com.android.launcher3.DeviceProfile;
import com.android.launcher3.DeviceProfile.OnDeviceProfileChangeListener;
import com.android.launcher3.Launcher;
import com.android.systemui.plugins.shared.LauncherOverlayManager;
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlayTouchProxy;

import com.google.android.libraries.gsa.launcherclient.LauncherClient;
import com.google.android.libraries.gsa.launcherclient.LauncherClientCallbacks;

import java.io.PrintWriter;

/**
 * Implements {@link LauncherOverlayTouchProxy} and passes all the corresponding events to {@link
 * LauncherClient}. {@see setClient}
 *
 * <p>Implements {@link LauncherClientCallbacks} and sends all the corresponding callbacks to {@link
 * Launcher}.
 */
public class OverlayCallbackImpl
        implements LauncherClientCallbacks, LauncherOverlayManager, LauncherOverlayTouchProxy,
        OnSharedPreferenceChangeListener, OnDeviceProfileChangeListener,
        Application.ActivityLifecycleCallbacks, View.OnAttachStateChangeListener {

    private static final String KEY_ENABLE_MINUS_ONE = "pref_enable_minus_one";

    private final Launcher mLauncher;
    // Only while the feed is enabled, creating it already connects to the Google app
    @Nullable private LauncherClient mClient;

    private LauncherOverlayCallbacks mLauncherOverlayCallbacks;
    private boolean mWasOverlayAttached = false;

    public OverlayCallbackImpl(Launcher launcher) {
        mLauncher = launcher;
        SharedPreferences prefs = mLauncher.getSharedPrefs();
        if (prefs.getBoolean(KEY_ENABLE_MINUS_ONE, false)) {
            // The overlay is set by onServiceStateChanged(), once the Google app is connected
            mClient = new LauncherClient(mLauncher, this, getClientOptions());
        }

        prefs.registerOnSharedPreferenceChangeListener(this);
        mLauncher.addOnDeviceProfileChangeListener(this);
        mLauncher.registerActivityLifecycleCallbacks(this);
        mLauncher.getWindow().getDecorView().addOnAttachStateChangeListener(this);
    }

    @Override
    public void onDeviceProfileChanged(DeviceProfile dp) {
        if (mClient != null) mClient.reattachOverlay();
    }

    @Override
    public void onViewAttachedToWindow(View view) {
        if (mClient != null) mClient.onAttachedToWindow();
    }

    @Override
    public void onViewDetachedFromWindow(View view) {
        if (mClient != null) mClient.onDetachedFromWindow();
    }

    @Override
    public void dump(String prefix, PrintWriter w) {
        if (mClient != null) mClient.dump(prefix, w);
    }

    @Override
    public void openOverlay() {
        if (mClient != null) mClient.showOverlay(true);
    }

    @Override
    public void hideOverlay(boolean animate) {
        if (mClient != null) mClient.hideOverlay(animate);
    }

    @Override
    public void hideOverlay(int duration) {
        if (mClient != null) mClient.hideOverlay(duration);
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle bundle) { }

    @Override
    public void onActivityDestroyed(Activity activity) { }

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle bundle) { }

    @Override
    public void onActivityPaused(Activity activity) {
        if (mClient != null) mClient.onPause();
    }

    @Override
    public void onActivityResumed(Activity activity) {
        if (mClient != null) mClient.onResume();
    }

    @Override
    public void onActivityStarted(Activity activity) {
        if (mClient != null) mClient.onStart();
    }

    @Override
    public void onActivityStopped(Activity activity) {
        if (mClient != null) mClient.onStop();
    }

    @Override
    public void onFlingVelocity(float velocity) { }

    @Override
    public void onOverlayMotionEvent(MotionEvent ev, float scrollProgress) {
        if (mClient == null) return;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> mClient.startMove();
            case MotionEvent.ACTION_MOVE -> mClient.updateMove(scrollProgress);
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mClient.endMove();
        }
    }

    @Override
    public void onActivityDestroyed() {
        if (mClient != null) {
            mClient.onDestroy();
            mClient = null;
        }
        mLauncher.setLauncherOverlay(null);
        mLauncher.getSharedPrefs().unregisterOnSharedPreferenceChangeListener(this);
        mLauncher.removeOnDeviceProfileChangeListener(this);
        mLauncher.unregisterActivityLifecycleCallbacks(this);
        mLauncher.getWindow().getDecorView().removeOnAttachStateChangeListener(this);
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        if (KEY_ENABLE_MINUS_ONE.equals(key)) {
            setFeedEnabled(prefs.getBoolean(KEY_ENABLE_MINUS_ONE, false));
        }
    }

    private void setFeedEnabled(boolean enabled) {
        if (enabled == (mClient != null)) {
            return;
        }
        if (!enabled) {
            mClient.hideOverlay(false);
            mClient.disconnect();
            mClient = null;
            onServiceStateChanged(false, false);
            return;
        }
        mClient = new LauncherClient(mLauncher, this, getClientOptions());
        // Catch up with the state of the launcher
        if (mLauncher.getWindow().getDecorView().isAttachedToWindow()) {
            mClient.onAttachedToWindow();
        }
        if (mLauncher.isStarted()) {
            mClient.onStart();
        }
        if (mLauncher.hasBeenResumed()) {
            mClient.onResume();
        }
    }

    @Override
    public void onServiceStateChanged(boolean overlayAttached, boolean hotwordActive) {
        if (overlayAttached != mWasOverlayAttached) {
            mWasOverlayAttached = overlayAttached;
            mLauncher.setLauncherOverlay(overlayAttached ? this : null);
        }
    }

    @Override
    public void onOverlayScrollChanged(float progress) {
        if (mLauncherOverlayCallbacks != null) {
            mLauncherOverlayCallbacks.onOverlayScrollChanged(progress);
        }
    }

    @Override
    public void setOverlayCallbacks(LauncherOverlayCallbacks callbacks) {
        mLauncherOverlayCallbacks = callbacks;
    }

    private static LauncherClient.ClientOptions getClientOptions() {
        return new LauncherClient.ClientOptions(
                true, /* enableOverlay */
                true, /* enableHotword */
                true /* enablePrewarming */
        );
    }
}
