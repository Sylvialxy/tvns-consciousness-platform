package com.example.platform;

import android.app.Application;

import com.example.platform.utils.BreathePreferences;

public class MyApplication extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        BreathePreferences.init(getApplicationContext());
    }

}
