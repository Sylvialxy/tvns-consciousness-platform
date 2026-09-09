package com.example.platform.tvns;


public class TvnsParam{
    // Tonic 和 Burst 模式
    private static final String paramType = "tVNS";

    public String getParamType() {
        return paramType;
    }

    private int pulseWidth = 500;
    private int frequency,pulseFreq;
    private int onTime = 15,offTime = 15;
    private int duration;

    public TvnsParam(int frequency,int pulseFreq,int duration) {
        this.frequency = frequency;
        this.pulseFreq = pulseFreq;
        this.duration = duration;
    }

    private int current;

    public int getDuration() {
        return duration;
    }

    public void setDuration(int duration) {
        this.duration = duration;
    }

    public void setCurrent(int current) {
        this.current = current;
    }

    private int[] getValues(){
        int[] p = new int[7];
        p[0] = this.pulseWidth;
        p[1] = this.frequency;
        p[2] = this.pulseFreq;
        p[3] = this.onTime;  // 其实指的是 block onTime
        p[4] = this.offTime; // 其实指的是 block offTime
        p[5] = this.duration;
        p[6] = this.current;
        return p;
    }

    // 将参数封装成命令
    public byte[] getCommandPara(byte channel){
        DataPackage vnsPackage = DataPackage.getInstance();
        vnsPackage.setAll(channel,getValues(),true);
        return vnsPackage.getWritePackage();
    }

    public byte[] getCommandCtrl(byte channel,boolean outputFlag){
        DataPackage vnsPackage = DataPackage.getInstance();
        //vnsPackage.setOutput(channel,outputFlag);
        return vnsPackage.getWritePackage();
    }

}

