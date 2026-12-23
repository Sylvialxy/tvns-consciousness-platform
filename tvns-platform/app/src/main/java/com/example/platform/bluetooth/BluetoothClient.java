package com.example.platform.bluetooth;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;

import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.bluetooth.le.BluetoothLeScanner;

import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import androidx.core.content.ContextCompat;


import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.example.platform.R;
import com.google.android.material.bottomsheet.BottomSheetDialog;



import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@SuppressLint("MissingPermission")
public class BluetoothClient {
    private static final String TAG = "BluetoothClient";

    private volatile static BluetoothClient instance;
    private final Context context; // 持有 ApplicationContext
    private final BluetoothAdapter bluetoothAdapter;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic business;
    private boolean ready;
    private volatile long connectionGeneration;
    private long connectedAtMs;
    private String lastConnectionIssue = "尚未连接";
    public long getConnectionGeneration() { return connectionGeneration; }
    public String getLastConnectionIssue() { return lastConnectionIssue; }
    private boolean writing;
    // Notifications can arrive before Android completes the CCCD write.
    private boolean notificationsSubscribed;
    private int mtu = 23;
    private int pendingCommand = -1;
    private int pendingResponseCommand = -1;
    private int pendingLength = -1;
    private java.util.concurrent.CompletableFuture<byte[]> pending;
    private final Runnable responseTimeout = () -> failConnection(String.format(java.util.Locale.ROOT, "SJ01 响应超时：命令 0x%02X，等待 0x%02X / %d 字节，MTU=%d，请重连", pendingCommand, pendingResponseCommand, pendingLength, mtu));
    private final kotlinx.coroutines.flow.MutableStateFlow<com.example.platform.sj01.Sj01Status> statusFlow =
            kotlinx.coroutines.flow.StateFlowKt.MutableStateFlow(null);
    public kotlinx.coroutines.flow.StateFlow<com.example.platform.sj01.Sj01Status> getStatusFlow() { return statusFlow; }
    public boolean isReady() { return ready; }
    public int getMtu() { return mtu; }

    public java.util.concurrent.CompletableFuture<byte[]> request(int command, byte[] data, int expectedLength) {
        return requestResponse(command, data, command, expectedLength);
    }
    public java.util.concurrent.CompletableFuture<byte[]> requestResponse(int command, byte[] data, int responseCommand, int expectedLength) {
        java.util.concurrent.CompletableFuture<byte[]> result = new java.util.concurrent.CompletableFuture<>();
        final long requestedGeneration = connectionGeneration;
        mainHandler.post(() -> {
            if (requestedGeneration != connectionGeneration) {
                result.completeExceptionally(new IllegalStateException("蓝牙连接已变化，旧请求已取消"));
                return;
            }
            if (!ready) {
                result.completeExceptionally(new IllegalStateException("设备未就绪：" + lastConnectionIssue));
                return;
            }
            if (pending != null) {
                result.completeExceptionally(new IllegalStateException("前一请求尚未完成，命令 0x" + Integer.toHexString(pendingCommand)));
                return;
            }
            if (data.length + 5 > mtu - 3) {
                result.completeExceptionally(new IllegalStateException("MTU 不足：" + mtu));
                return;
            }
            Log.i(TAG, String.format(java.util.Locale.ROOT, "TX request cmd=0x%02X response=0x%02X length=%d mtu=%d", command, responseCommand, expectedLength, mtu));
            pending = result; pendingCommand = command; pendingResponseCommand = responseCommand; pendingLength = expectedLength;
            mainHandler.postDelayed(responseTimeout, 5000);
            queueFrame(command, data);
        });
        return result;
    }
    private final java.util.ArrayDeque<byte[]> writes = new java.util.ArrayDeque<>();
    private final com.example.platform.sj01.Sj01FrameParser parser = new com.example.platform.sj01.Sj01FrameParser();
    private static final UUID SERVICE = UUID.fromString("00001815-0000-1000-8000-00805f9b34fb");
    private static final UUID BUSINESS = UUID.fromString("f0debc9a-7856-3412-f0de-bc9a78563412");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private final Runnable connectionTimeout = () -> failConnection("SJ01 连接或握手超时");
    private void failConnection(String reason) {
        lastConnectionIssue = reason;
        Log.e(TAG, reason);
        close();
        Toast.makeText(context, reason, Toast.LENGTH_LONG).show();
        if (listener != null) listener.onConnected(false);
    }
    private void queueFrame(int command, byte[] data) {
        writes.add(com.example.platform.sj01.Sj01Protocol.INSTANCE.encode(command, data));
        writeNext();
    }
    private void writeNext() {
        if (!notificationsSubscribed || writing || writes.isEmpty() || gatt == null || business == null) return;
        business.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        business.setValue(writes.remove()); writing = true;
        if (!gatt.writeCharacteristic(business)) failConnection("SJ01 写入被拒绝");
    }
    private void receive(byte[] bytes) {
        for (com.example.platform.sj01.Sj01Frame frame : parser.feed(bytes, android.os.SystemClock.elapsedRealtime())) {
            int command = frame.getCommand();
            byte[] data = frame.getData();
            int length = data.length;
            Log.i(TAG, String.format(java.util.Locale.ROOT, "RX cmd=0x%02X length=%d pending=0x%02X expectedLength=%d", command, length, pendingCommand, pendingLength));
            if ((command == 0x10 && length == 11) || (command == 0x12 && length == 12)) {
                try {
                    statusFlow.setValue(com.example.platform.sj01.Sj01Status.Companion.decode(
                            command == 0x10 ? data : java.util.Arrays.copyOfRange(data, 1, 12)));
                } catch (IllegalArgumentException error) {
                    Log.w(TAG, "SJ01 状态解析失败: " + java.util.Arrays.toString(data), error);
                    continue;
                }
            }
            if (command == 0x05 && length == 5) {
                queueFrame(0x0A, data);
                queueFrame(0x10, new byte[0]);
            } else if (command == 0x10 && length == 11 && !ready) {
                ready = true; mainHandler.removeCallbacks(connectionTimeout);
                if (listener != null) listener.onConnected(true);
            }
            if (pending != null && pendingCommand == 0x0F && command == 0x0F && length == 1) {
                java.util.concurrent.CompletableFuture<byte[]> result = pending;
                pending = null; pendingCommand = -1;
                mainHandler.removeCallbacks(responseTimeout);
                result.completeExceptionally(new IllegalStateException("设备校时被拒绝，结果码 " + (data[0] & 255)));
            } else if (pending != null && command == pendingResponseCommand &&
                    (pendingLength < 0 || length == pendingLength)) {
                java.util.concurrent.CompletableFuture<byte[]> result = pending;
                pending = null; pendingCommand = -1;
                mainHandler.removeCallbacks(responseTimeout);
                result.complete(data);
            }
        }
    }
    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        private void dispatch(BluetoothGatt connection, Runnable action) {
            mainHandler.post(() -> { if (connection == gatt) action.run(); });
        }
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
            dispatch(g, () -> {
                if (status == 0 && state == BluetoothProfile.STATE_CONNECTED) {
                    connectedAtMs = android.os.SystemClock.elapsedRealtime();
                    if (!g.discoverServices()) failConnection("SJ01 服务发现失败");
                } else if (status != 0 || state == BluetoothProfile.STATE_DISCONNECTED) {
                    long duration = connectedAtMs == 0 ? 0 : android.os.SystemClock.elapsedRealtime() - connectedAtMs;
                    lastConnectionIssue = "BLE 连接断开，GATT status=" + status + ", state=" + state + ", 已连接 " + duration / 1000 + " 秒";
                    Log.w(TAG, lastConnectionIssue);
                    close(); if (listener != null) listener.onDisconnected();
                }
            });
        }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            dispatch(g, () -> {
                business = g.getService(SERVICE) == null ? null : g.getService(SERVICE).getCharacteristic(BUSINESS);
                if (status != 0 || business == null) { failConnection("设备缺少 SJ01 业务服务"); return; }
                if (!g.requestMtu(185)) failConnection("SJ01 MTU 协商请求失败");
            });
        }
        @Override public void onMtuChanged(BluetoothGatt g, int value, int status) {
            dispatch(g, () -> {
                mtu = status == BluetoothGatt.GATT_SUCCESS ? value : 23;
                BluetoothGattDescriptor descriptor = business.getDescriptor(CCCD);
                if (descriptor == null || !g.setCharacteristicNotification(business, true)) {
                    failConnection("SJ01 通知不可用"); return;
                }
                descriptor.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                if (!g.writeDescriptor(descriptor)) failConnection("SJ01 通知订阅失败");
            });
        }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            dispatch(g, () -> {
                if (!CCCD.equals(d.getUuid()) || !BUSINESS.equals(d.getCharacteristic().getUuid())) return;
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    failConnection("SJ01 通知订阅失败 " + status);
                    return;
                }
                notificationsSubscribed = true;
                Log.i(TAG, "SJ01 通知订阅完成，开始发送排队报文");
                writeNext();
            });
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            dispatch(g, () -> {
                if (status != 0) { failConnection("SJ01 写入失败 " + status); return; }
                writing = false; writeNext();
            });
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            byte[] value = c.getValue();
            if (BUSINESS.equals(c.getUuid()) && value != null) {
                byte[] copy = value.clone(); dispatch(g, () -> receive(copy));
            }
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            if (BUSINESS.equals(c.getUuid())) {
                byte[] copy = value.clone(); dispatch(g, () -> receive(copy));
            }
        }
    };
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private BluetoothLeScanner scanner;
    private final Runnable scanTimeout = this::stopSearch;
    private final java.util.Set<String> advertised = new java.util.HashSet<>();
    private ScanCallback scanCallback;
    private BroadcastReceiver discoveryReceiver;
    private boolean ownsDiscovery;
    private final java.util.Set<String> systemFound = new java.util.HashSet<>();
    private final Runnable discoveryFallback = () -> {
        if (scanCallback == null) return;
        if (!advertised.isEmpty()) { stopSearch(); return; }
        startSystemDiscovery();
    };

    private void startSystemDiscovery() {
        if (discoveryReceiver != null) return;
        mainHandler.removeCallbacks(discoveryFallback);
        tvStatus.setText("正在通过系统搜索 SJ01，无需配对");
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent intent) {
                if (discoveryReceiver != this) return;
                String action = intent.getAction();
                if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                    ownsDiscovery = false;
                    stopSearch();
                    return;
                }
                if (!BluetoothDevice.ACTION_FOUND.equals(action) &&
                        !BluetoothDevice.ACTION_NAME_CHANGED.equals(action)) return;
                BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (device == null) return;
                String address = device.getAddress();
                if (BluetoothDevice.ACTION_FOUND.equals(action)) systemFound.add(address);
                if (!systemFound.contains(address)) return;
                addCandidate(device, intent.getStringExtra(BluetoothDevice.EXTRA_NAME), false);
                if (sjNames.containsKey(address)) {
                    deviceAdapter.notifyDataSetChanged();
                    tvStatus.setText("系统已发现 SJ01，点击设备连接");
                }
            }
        };
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_FOUND);
        filter.addAction(BluetoothDevice.ACTION_NAME_CHANGED);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        try {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED);
            discoveryReceiver = receiver;
            if (!bluetoothAdapter.isDiscovering()) {
                ownsDiscovery = bluetoothAdapter.startDiscovery();
                if (!ownsDiscovery) throw new IllegalStateException("startDiscovery failed");
            }
            mainHandler.postDelayed(scanTimeout, 15000);
        } catch (RuntimeException error) {
            Log.w(TAG, "SJ01 discovery failed", error);
            stopSearch();
            tvStatus.setText("系统搜索未启动，请退出系统蓝牙搜索页后重试");
        }
    }
    private final java.util.Map<String,String> sjNames = new java.util.HashMap<>();

    static boolean matchesSj01(String name) {
        return name != null && name.trim().regionMatches(true, 0, "SJ01", 0, 4);
    }

    private void addCandidate(BluetoothDevice device, String broadcastName, boolean live) {
        String address = device.getAddress();
        String name = matchesSj01(broadcastName) ? broadcastName : sjNames.get(address);
        if (name == null) {
            try { name = device.getName(); }
            catch (SecurityException e) { Log.w(TAG, "SJ01 name permission", e); return; }
        }
        if (!matchesSj01(name)) return;
        boolean added = sjNames.put(address, name.trim()) == null;
        boolean changed = live && advertised.add(address);
        if (added) deviceList.add(device);
        if (added || changed) deviceAdapter.notifyDataSetChanged();
        if (live && changed && listener != null) listener.onDeviceFound(device);
    }

    private ScanCallback newScanCallback() {
        return new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult result) {
                mainHandler.post(() -> {
                    if (scanCallback != this || scanner == null) return;
                    addCandidate(result.getDevice(), result.getScanRecord() == null ? null :
                            result.getScanRecord().getDeviceName(), true);
                });
            }
            @Override public void onBatchScanResults(List<ScanResult> results) {
                for (ScanResult result : results) onScanResult(0,result);
            }
            @Override public void onScanFailed(int code) {
                mainHandler.post(() -> {
                    if (scanCallback != this) return;
                    Log.w(TAG, "SJ01 BLE scan failed: " + code);
                    startSystemDiscovery();
                });
            }
        };
    }

    // 接口回调，解耦 MainActivity
    private BluetoothListener listener;

    public interface BluetoothListener {
        void onDeviceFound(BluetoothDevice device);
        void onConnected(boolean isSuccess);
        void onDisconnected();
    }

    public void setListener(BluetoothListener listener) {
        this.listener = listener;
    }

    private BluetoothClient(Context context) {
        // 使用 Application Context 防止内存泄漏
        this.context = context.getApplicationContext();
        this.bluetoothAdapter = BluetoothAdapter.getDefaultAdapter();

    }

    public static BluetoothClient getInstance(Context context) {
        if (instance == null) {
            synchronized (BluetoothClient.class) {
                if (instance == null) {
                    instance = new BluetoothClient(context);
                }
            }
        }
        return instance;
    }

    public void destroy() {
        stopSearch();
        close();
    }

    /**
     * 连接逻辑优化：增加超时处理或更健壮的错误捕获
     */
    public void connect(final String address) {
        close();
        connectionGeneration++;
        connectedAtMs = 0;
        lastConnectionIssue = "正在连接或握手";
        if (address == null || bluetoothAdapter == null) {
            failConnection("设备地址或蓝牙不可用");
            return;
        }
        mainHandler.postDelayed(connectionTimeout, 20000);
        try {
            gatt = bluetoothAdapter.getRemoteDevice(address).connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) failConnection("无法创建 SJ01 BLE 连接");
        } catch (RuntimeException error) {
            failConnection("无法连接 SJ01：" + error.getMessage());
        }
    }

    public void close() {
        connectionGeneration++;
        ready = false;
        mainHandler.removeCallbacks(responseTimeout);
        if (pending != null) {
            java.util.concurrent.CompletableFuture<byte[]> abandoned = pending;
            pending = null; pendingCommand = -1; pendingResponseCommand = -1; pendingLength = -1;
            abandoned.completeExceptionally(new IllegalStateException("连接已失效，设备状态未知"));
        }
        statusFlow.setValue(null); mtu = 23;
        mainHandler.removeCallbacks(connectionTimeout);
        ready = false; business = null; writing = false; notificationsSubscribed = false;
        writes.clear(); parser.reset();
        BluetoothGatt previous = gatt; gatt = null;
        if (previous != null) { previous.disconnect(); previous.close(); }
    }

    // ==========================================
    // UI 部分：使用 BottomSheetDialog 美化搜索界面
    // ==========================================

    private BottomSheetDialog searchDialog;
    private DeviceListAdapter deviceAdapter;
    private final List<BluetoothDevice> deviceList = new ArrayList<>();
    private ProgressBar progressBar;
    private TextView tvStatus;

    public void searchDevice(Context activityContext) {
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled()) {
            Toast.makeText(context, "请先打开蓝牙", Toast.LENGTH_SHORT).show();
            return;
        }

        // 初始化数据
        stopSearch();
        deviceList.clear();
        sjNames.clear();
        advertised.clear();
        systemFound.clear();

        // 显示美化后的对话框
        showBottomSheetDialog(activityContext);

        try {
            for (BluetoothDevice paired : bluetoothAdapter.getBondedDevices()) {
                addCandidate(paired, null, false);
            }
        } catch (SecurityException e) {
            Log.w(TAG, "Cannot read paired devices", e);
        }
        if (!deviceList.isEmpty()) tvStatus.setText("已列出配对记录，正在扫描 SJ01");
        scanCallback = newScanCallback();
        // Fall back to Android discovery if no live SJ01 advertisement arrives.
        try {
            scanner = bluetoothAdapter.getBluetoothLeScanner();
            if (scanner == null) throw new IllegalStateException("BLE 扫描器不可用");
            scanner.startScan(null, new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback);
            mainHandler.postDelayed(discoveryFallback, 5000);
        } catch (RuntimeException error) {
            Log.e(TAG, "SJ01 BLE scan failed", error);
            startSystemDiscovery();
        }
    }

    private void stopSearch() {
        mainHandler.removeCallbacks(scanTimeout);
        mainHandler.removeCallbacks(discoveryFallback);
        if (discoveryReceiver != null) {
            context.unregisterReceiver(discoveryReceiver);
            discoveryReceiver = null;
        }
        if (ownsDiscovery) {
            ownsDiscovery = false;
            try { bluetoothAdapter.cancelDiscovery(); }
            catch (RuntimeException e) { Log.w(TAG, "Cannot cancel discovery", e); }
        }
        if (scanner != null) {
            try { scanner.stopScan(scanCallback); }
            catch (RuntimeException error) { Log.w(TAG, "Unable to stop BLE scan", error); }
            scanner = null;
        }
        scanCallback = null;
        if (bluetoothAdapter == null) return;
        if (progressBar != null) progressBar.setVisibility(View.INVISIBLE);
        if (tvStatus != null) {
            tvStatus.setText(deviceList.isEmpty() ? "未发现 SJ01" : advertised.isEmpty() && java.util.Collections.disjoint(systemFound,sjNames.keySet()) ? "仅有配对记录，未收到 SJ01 广播" : "搜索完成");
        }
    }

    private void showBottomSheetDialog(Context activityContext) {
        // 使用 BottomSheetDialog 替代 AlertDialog
        searchDialog = new BottomSheetDialog(activityContext, R.style.BottomSheetDialogTheme);
        View view = LayoutInflater.from(activityContext).inflate(R.layout.dialog_bluetooth_scan, null);

        ListView listView = view.findViewById(R.id.lv_devices);
        progressBar = view.findViewById(R.id.progress_scanning);
        tvStatus = view.findViewById(R.id.tv_scan_status);
        View btnCancel = view.findViewById(R.id.btn_close);

        deviceAdapter = new DeviceListAdapter(activityContext, deviceList);
        listView.setAdapter(deviceAdapter);

        listView.setOnItemClickListener((parent, view1, position, id) -> {
            BluetoothDevice device = deviceList.get(position);
            stopSearch();
            searchDialog.dismiss();
            connect(device.getAddress());
        });

        btnCancel.setOnClickListener(v -> {
            stopSearch();
            searchDialog.dismiss();
        });

        searchDialog.setContentView(view);
        searchDialog.setOnDismissListener(dialog -> stopSearch());
        searchDialog.show();
    }

    // ==========================================
    // 自定义 Adapter (美化列表项)
    // ==========================================
    private class DeviceListAdapter extends BaseAdapter {
        private final Context ctx;
        private final List<BluetoothDevice> list;

        public DeviceListAdapter(Context ctx, List<BluetoothDevice> list) {
            this.ctx = ctx;
            this.list = list;
        }

        @Override
        public int getCount() { return list.size(); }
        @Override
        public Object getItem(int position) { return list.get(position); }
        @Override
        public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ViewHolder holder;
            if (convertView == null) {
                convertView = LayoutInflater.from(ctx).inflate(R.layout.item_bluetooth_device, parent, false);
                holder = new ViewHolder();
                holder.name = convertView.findViewById(R.id.tv_device_name);
                holder.address = convertView.findViewById(R.id.tv_device_address);
                convertView.setTag(holder);
            } else {
                holder = (ViewHolder) convertView.getTag();
            }

            BluetoothDevice device = list.get(position);
            holder.name.setText(sjNames.get(device.getAddress()));
            holder.address.setText(device.getAddress() + (advertised.contains(device.getAddress()) ? " · 已收到广播" : systemFound.contains(device.getAddress()) ? " · 系统发现" : " · 系统已配对，在线状态未知"));
            return convertView;
        }

        class ViewHolder {
            TextView name, address;
        }
    }
}
