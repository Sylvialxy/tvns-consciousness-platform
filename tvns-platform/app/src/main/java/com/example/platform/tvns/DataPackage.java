package com.example.platform.tvns;

public class DataPackage {
    /**
     * @author Tian
     */
    /**
     * 发送的数据包
     */
    private byte[] writePackage;

    /**
     * 包头
     */
    final public byte HEAD_WRITE = (byte) 0xA5;
    final public byte HEAD_READ_COMMAND = (byte) 0xA6;

    /**
     * tVNS的特殊参数
     */
    private final byte ADDRESS_Control = 0x50;
    private final byte ADDRESS_Current = 0x51;
    private final byte ADDRESS_Plus_Width = 0x52;
    private final byte ADDRESS_Plus_Freq = 0x53;
    private final byte ADDRESS_On_Time = 0x54;
    private final byte ADDRESS_Off_Time = 0x55;
    private final byte ADDRESS_Duration = 0x58;
    private final byte ADDRESS_All = 0x62;

    private static DataPackage vnsPackage;

    /**
     * 单例模式
     */
    public static DataPackage getInstance() {
        if (vnsPackage == null) {
            return new DataPackage();
        } else {
            return vnsPackage;
        }
    }

    public byte[] getWritePackage() {
        return writePackage;
    }

    /**
     * 设置是否输出信号
     */
    public byte[] getOutputPackage(byte channel, boolean flag) {
        writePackage = new byte[6];
        writePackage[0] = HEAD_WRITE;
        writePackage[1] = ADDRESS_Control;
        writePackage[2] = (byte) 2;
        writePackage[3] = 0;
        writePackage[4] = channel;
        if (flag) {
            writePackage[5] = 1;
        } else {
            writePackage[5] = 0;
        }
        return writePackage;
    }

    public boolean setAll(byte channel, int[] params, boolean onOutput, int version, boolean masked) {
        return false;
    }


    /**
     * 批量设置参数，params长度为7，onOutput是设置先BlockOnTime还是先BlockOff
     * 20231121更新 by TQQ
     */
    public void setAll(byte channel, int[] params, boolean onOutput) {
        if (params == null) {
            return;
        }
        writePackage = new byte[28];
        writePackage[0] = HEAD_WRITE;
        writePackage[1] = ADDRESS_All;
        writePackage[2] = (byte) 24;
        writePackage[3] = 0;
        writePackage[4] = channel;

        int data;
        // 电流
        data = params[6];
        writePackage[5] = Integer.valueOf(data % 256).byteValue();
        writePackage[6] = Integer.valueOf(data / 256).byteValue();

        // 脉宽
        data = params[0];
        writePackage[7] = Integer.valueOf(data % 256).byteValue();
        writePackage[8] = Integer.valueOf(data / 256).byteValue();

        // 脉冲频率，单位 0.1 Hz
        data = params[1] * 10;
        writePackage[9] = Integer.valueOf(data % 256).byteValue();
        writePackage[10] = Integer.valueOf(data / 256).byteValue();

        // OnTime，最小是1ms
        if (params[2] == 0) {
            // Tonic（调制频率为0时，为tonic模式；不为0时，为burst模式）
            // tonic模式下，ontime 等于 blockontime
            data = params[3] * 1000;
            writePackage[11] = Integer.valueOf(data % 256).byteValue();
            writePackage[12] = Integer.valueOf(data / 256).byteValue();
            // offtime 也等于 blockofftime
            data = params[4] * 1000;
            writePackage[13] = Integer.valueOf(data % 256).byteValue();
            writePackage[14] = Integer.valueOf(data / 256).byteValue();
        } else {
            // Burst 根据脉冲频率，5个脉冲周期的时间是 ontime
            // 有时候设定为 10 个脉冲一组 几个一组就在后面乘上这个数 不过这样容易出问题
            double d = Math.ceil((1000.0 / params[1]) * 5.0);
            data = (int) d;
            writePackage[11] = Integer.valueOf(data % 256).byteValue();
            writePackage[12] = Integer.valueOf(data / 256).byteValue();
            // OffTime = 频率 freq 参数对应的时间周期 - ontime
            data = 1000 / params[2] - data;
            writePackage[13] = Integer.valueOf(data % 256).byteValue();
            writePackage[14] = Integer.valueOf(data / 256).byteValue();
        }

        // rise Time
        writePackage[15] = Integer.valueOf(5).byteValue();
        writePackage[16] = Integer.valueOf(0).byteValue();

        // BlockOnTime
        data = params[3];
        writePackage[17] = Integer.valueOf(data % 256).byteValue();
        if (onOutput) {
            // 最高位为0
            writePackage[18] = Integer.valueOf(data / 256 & 0x7f).byteValue();
        } else {
            // 最高位为1
            writePackage[18] = Integer.valueOf(data / 256 | 0x80).byteValue();
        }

        // BlockOffTime
        data = params[4];
        writePackage[19] = Integer.valueOf(data % 256).byteValue();
        writePackage[20] = Integer.valueOf(data / 256).byteValue();

        // 负脉冲
        // data = params[7];
        writePackage[21] = (byte) 0x00;
        // 假刺激
        writePackage[22] = Integer.valueOf(0).byteValue();

        // 下降时间 unit(s)
        writePackage[23] = Integer.valueOf(5).byteValue();
        writePackage[24] = Integer.valueOf(0).byteValue();

        // 持续时间 unit(s)
        data = params[5] * 60;
        writePackage[25] = Integer.valueOf(data % 256).byteValue();
        writePackage[26] = Integer.valueOf(data / 256).byteValue();
        writePackage[27] = Integer.valueOf(data / (256 * 256)).byteValue();

    }


    /**
     * @param width：单位uS
     */
    public void setPlusWidth(byte channel, int width) {
        writePackage = new byte[7];
        writePackage[0] = HEAD_WRITE;
        writePackage[1] = ADDRESS_Plus_Width;
        writePackage[2] = (byte) 3;
        writePackage[3] = 0;
        writePackage[4] = channel;
        writePackage[5] = Integer.valueOf(width % 256).byteValue();
        writePackage[6] = Integer.valueOf(width / 256).byteValue();
    }

    /**
     * 设置频率
     */
    public void setFreq(byte channel, int freq, int pFreq) {
        int on = 1000 / pFreq * 5;
        int off = 1000 / freq - on;
        setPulseOnTime(channel, on);
        setPulseOffTime(channel, off);
    }


    /**
     * @param pFreq:单位 Hz
     */
    public void setPulseFreq(byte channel, int pFreq) {
        writePackage = new byte[7];
        writePackage[0] = HEAD_WRITE;
        writePackage[1] = ADDRESS_Plus_Freq;
        writePackage[2] = (byte) 3;
        writePackage[3] = 0;
        writePackage[4] = channel;
        writePackage[5] = Integer.valueOf(pFreq % 256).byteValue();
        writePackage[6] = Integer.valueOf(pFreq / 256).byteValue();
    }

    /**
     * @param on：单位ms,
     */
    public void setPulseOnTime(byte channel, int on) {
        writePackage = new byte[7];
        writePackage[0] = HEAD_WRITE;
        writePackage[1] = ADDRESS_On_Time;
        writePackage[2] = (byte) 3;
        writePackage[3] = 0;
        writePackage[4] = channel;
        writePackage[5] = Integer.valueOf(on % 256).byteValue();
        writePackage[6] = Integer.valueOf(on / 256).byteValue();
    }

    public void setPulseOffTime(byte channel, int off) {
        writePackage = new byte[7];
        writePackage[0] = HEAD_WRITE;
        writePackage[1] = ADDRESS_Off_Time;
        writePackage[2] = (byte) 3;
        writePackage[3] = 0;
        writePackage[4] = channel;
        writePackage[5] = Integer.valueOf(off % 256).byteValue();
        writePackage[6] = Integer.valueOf(off / 256).byteValue();
    }

    /**
     * duration：单位为min
     */
    public void setDuration(byte channel, int duration) {
        writePackage = new byte[7];
        writePackage[0] = HEAD_WRITE;
        writePackage[1] = ADDRESS_Duration;
        writePackage[2] = (byte) 3;
        writePackage[3] = 0;
        writePackage[4] = channel;
        writePackage[5] = Integer.valueOf(duration % 256).byteValue();
        writePackage[6] = Integer.valueOf(duration / 256).byteValue();
    }

}
