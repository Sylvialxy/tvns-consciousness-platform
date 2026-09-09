package com.example.platform.utils;

public class Constants {

    /**
     * Texts to show inside the breathing circle
     */
    public static final String INHALE = "吸气";
    public static final String EXHALE = "呼气";
    public static final String HOLD = "屏气";

    /**
     * FAB button visibility delay
     */
    public static int CONTENT_SHOW_DELAY_MS = 2000;

    /**
     * Defaults for @{@link SettingUtil}
     */
    public static final int DEFAULT_PRESET_INDEX = 0;
    public static final int DEFAULT_DURATION = 4000;

    /**
     * Value used to convert between animation duration and
     * seekbar unit
     */
    public static final int MILLISECOND = 1000;


    public static final int REQUEST_CODE_PERMISSIONS = 777;


    // 通道最好也用枚举来表示
    public static final byte CHANNEL_1 = 0x01;
    public static final byte CHANNEL_2 = 0x02;
    public static final byte CHANNEL_3 = 0x04;

    public static byte[] CHANNEL = new byte[]{CHANNEL_1,CHANNEL_2,CHANNEL_3};

    public static final byte ADDRESS_TACS_CTRL = 0x40;
    public static final byte ADDRESS_TDCS_CTRL = 0x30;
    public static final byte ADDRESS_TVNS_CTRL = 0x50;
    public static final byte ADDRESS_TRNS_CTRL = 0x5A;


    public static final int REQUEST_ENABLE_BT = 1;
    public static final int REQUEST_FINE_LOCATION = 100;

    /*位置权限*/
    public static final int REQUEST_PERMISSION_LOCATION = 0;
    public static final int REQUEST_PERMISSION_FINE_LOCATION = 2;
    public static final int REQUEST_PERMISSION_COARSE_LOCATION = 3;

    /*蓝牙权限*/
    public static final int REQUEST_PERMISSION_BLUETOOTH = 4;
    public static final int REQUEST_PERMISSION_BLUETOOTH_SCAN = 5;
    public static final int REQUEST_PERMISSION_BLUETOOTH_CONNECT = 6;

    /**
     * 申请存储权限码
     */
    public static final int REQUEST_PERMISSION_STORAGE = 101;

}
