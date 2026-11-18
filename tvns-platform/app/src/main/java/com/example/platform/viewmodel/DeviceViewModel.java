package com.example.platform.viewmodel;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

public class DeviceViewModel extends ViewModel {

    private final MutableLiveData<String> device1Name = new MutableLiveData<>();
    private final MutableLiveData<String> device2Name = new MutableLiveData<>();

    private final MutableLiveData<Boolean> device1Online = new MutableLiveData<>(false);
    private final MutableLiveData<Boolean> device2Online = new MutableLiveData<>(false);

    public MutableLiveData<String> getDevice2Name() {
        return device2Name;
    }

    public MutableLiveData<Boolean> getDevice1Online() {
        return device1Online;
    }

    public MutableLiveData<Boolean> getDevice2Online() {
        return device2Online;
    }

    public MutableLiveData<Boolean> getDevice1Connected() {
        return device1Connected;
    }

    public MutableLiveData<Boolean> getDevice2Connected() {
        return device2Connected;
    }

    private final MutableLiveData<Boolean> device1Connected = new MutableLiveData<>(false);
    private final MutableLiveData<Boolean> device2Connected = new MutableLiveData<>(false);
    private final MutableLiveData<String> wristbandStatus = new MutableLiveData<>("未连接");
    private final MutableLiveData<String> wristbandStatistics = new MutableLiveData<>("接收 0 包 / 0 字节");
    private final MutableLiveData<String> wristbandLatestHex = new MutableLiveData<>("暂无数据");
    private final MutableLiveData<String> wristbandEcgStatistics = new MutableLiveData<>("ECG 等待数据帧");
    private final MutableLiveData<String> wristbandRecordingStatus = new MutableLiveData<>("尚未创建采集文件");

    // 提供 LiveData 给观察者（UI）
    public LiveData<String> getDevice1Name() { return device1Name; }
    public void setDevice1Name(String name) { device1Name.postValue(name); }

    public LiveData<Boolean> isDevice1Connected() { return device1Connected; }
    public void setDevice1Connected(boolean connected) { device1Connected.postValue(connected); }
    public void setDevice2Connected(boolean connected) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            device2Connected.setValue(connected);
        } else {
            device2Connected.postValue(connected);
        }
    }

    public LiveData<String> getWristbandStatus() { return wristbandStatus; }
    public void setWristbandStatus(String status) { wristbandStatus.postValue(status); }

    public LiveData<String> getWristbandStatistics() { return wristbandStatistics; }
    public void setWristbandStatistics(long packets, long bytes) {
        wristbandStatistics.postValue("接收 " + packets + " 包 / " + bytes + " 字节");
    }

    public LiveData<String> getWristbandLatestHex() { return wristbandLatestHex; }
    public void setWristbandLatestHex(String hex) { wristbandLatestHex.postValue(hex); }

    public LiveData<String> getWristbandEcgStatistics() { return wristbandEcgStatistics; }
    public void setWristbandEcgStatistics(long valid, long errors, long lost, double latestMv) {
        wristbandEcgStatistics.postValue(String.format(
                java.util.Locale.US,
                "ECG %d帧｜校验错%d｜估计丢帧%d｜最新 %.4f mV",
                valid, errors, lost, latestMv));
    }

    public LiveData<String> getWristbandRecordingStatus() { return wristbandRecordingStatus; }
    public void setWristbandRecordingStatus(String status) { wristbandRecordingStatus.postValue(status); }

    /** Reset values that belong to one acquisition session while keeping connection state. */
    public void resetWristbandCollectionStatistics() {
        wristbandStatistics.setValue("接收 0 包 / 0 字节");
        wristbandLatestHex.setValue("暂无数据");
        wristbandEcgStatistics.setValue("ECG 等待数据帧");
    }

    public void setDevice1Online(boolean isOnline) {
        device1Online.postValue(isOnline);
    }

    public void setDevice2Online(boolean isOnline) {
        device2Online.postValue(isOnline);
    }

    // ... 其他字段类似处理

    // 新增一个组合状态：是否就绪
    public LiveData<Boolean> isBothDevicesReady() {
        MediatorLiveData<Boolean> ready = new MediatorLiveData<>();
        ready.addSource(device1Connected, v -> updateReadyState(ready));
        ready.addSource(device2Connected, v -> updateReadyState(ready));
        return ready;
    }

    private void updateReadyState(MediatorLiveData<Boolean> liveData) {
        Boolean d1 = device1Connected.getValue();
        Boolean d2 = device2Connected.getValue();
        liveData.setValue(d1 != null && d2 != null && d1 && d2);
    }

}
