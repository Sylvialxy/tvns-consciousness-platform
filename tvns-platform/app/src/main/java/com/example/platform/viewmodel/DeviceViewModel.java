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

    // 提供 LiveData 给观察者（UI）
    public LiveData<String> getDevice1Name() { return device1Name; }
    public void setDevice1Name(String name) { device1Name.setValue(name); }

    public LiveData<Boolean> isDevice1Connected() { return device1Connected; }
    public void setDevice1Connected(boolean connected) { device1Connected.setValue(connected); }
    public void setDevice2Connected(boolean connected) { device2Connected.setValue(connected); }

    public void setDevice1Online(boolean isOnline) {
        device1Online.setValue(isOnline);
    }

    public void setDevice2Online(boolean isOnline) {
        device2Online.setValue(isOnline);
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
