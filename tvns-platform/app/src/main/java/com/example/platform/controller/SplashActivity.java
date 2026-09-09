package com.example.platform.controller;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.example.platform.R;

@SuppressLint("CustomSplashScreen")
public class SplashActivity extends AppCompatActivity {
    private static final String TAG = SplashActivity.class.getSimpleName();
    private final Context context = SplashActivity.this;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_splash);
        Handler.createAsync(getMainLooper()).postDelayed(() -> toNextActivity(), 3000);
    }

    /*
    * 先跳过登录部分 等待后端配合
    * */
    private void toNextActivity(){
        Intent intent = new Intent(SplashActivity.this, PatientActivity.class);
        startActivity(intent);
    }

}
