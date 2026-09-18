package com.example.platform.bluetooth;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@SuppressLint("MissingPermission")
public class BluetoothClient {
    private static final String TAG = "BluetoothClient";
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private volatile static BluetoothClient instance;
    private final Context context; // 持有 ApplicationContext
    private final BluetoothAdapter bluetoothAdapter;
    private BluetoothSocket bluetoothSocket;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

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
        registerReceiver();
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

    // 注册广播
    private void registerReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothDevice.ACTION_FOUND);
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        context.registerReceiver(bluetoothReceiver, filter);
    }

    // 注销广播（建议在 App 退出时调用，或者做成弱引用）
    public void destroy() {
        try {
            context.unregisterReceiver(bluetoothReceiver);
            close();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /**
     * 连接逻辑优化：增加超时处理或更健壮的错误捕获
     */
    public void connect(final String address) {
        Log.i(TAG, "开始连接: " + address);
        new Thread(() -> {
            if (bluetoothAdapter.isDiscovering()) {
                bluetoothAdapter.cancelDiscovery();
            }
            BluetoothDevice device = bluetoothAdapter.getRemoteDevice(address);
            try {
                bluetoothSocket = device.createRfcommSocketToServiceRecord(SPP_UUID);
                bluetoothSocket.connect();

                // UI 线程回调
                mainHandler.post(() -> {
                    Toast.makeText(context, "刺激器连接成功", Toast.LENGTH_SHORT).show();
                    if (listener != null)
                        listener.onConnected(true);
                });

            } catch (IOException e) {
                Log.e(TAG, "连接失败", e);
                close();
                mainHandler.post(() -> {
                    Toast.makeText(context, "刺激器连接失败", Toast.LENGTH_SHORT).show();
                    if (listener != null)
                        listener.onConnected(false);
                });
            }
        }).start();
    }

    public void writeData(byte[] data) {
        if (bluetoothSocket == null || !bluetoothSocket.isConnected()) return;
        try {
            OutputStream output = bluetoothSocket.getOutputStream();
            output.write(data);
            output.flush();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public void close() {
        try {
            if (bluetoothSocket != null) {
                bluetoothSocket.close();
                bluetoothSocket = null;
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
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
        if (!bluetoothAdapter.isEnabled()) {
            Toast.makeText(context, "请先打开蓝牙", Toast.LENGTH_SHORT).show();
            return;
        }

        // 初始化数据
        deviceList.clear();
        if (bluetoothAdapter.isDiscovering()) {
            bluetoothAdapter.cancelDiscovery();
        }
        bluetoothAdapter.startDiscovery();

        // 显示美化后的对话框
        showBottomSheetDialog(activityContext);

        // 10秒后停止搜索
        mainHandler.postDelayed(this::stopSearch, 10000);
    }

    private void stopSearch() {
        if (bluetoothAdapter.isDiscovering()) {
            bluetoothAdapter.cancelDiscovery();
        }
        if (progressBar != null) progressBar.setVisibility(View.INVISIBLE);
        if (tvStatus != null) {
            tvStatus.setText(deviceList.isEmpty() ? "未找到设备" : "搜索完成");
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

    // 内部广播接收器
    private final BroadcastReceiver bluetoothReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (device != null && device.getName() != null) {
                    // 去重逻辑
                    boolean exists = false;
                    for (BluetoothDevice d : deviceList) {
                        if (d.getAddress().equals(device.getAddress())) {
                            exists = true;
                            break;
                        }
                    }
                    if (!exists) {
                        deviceList.add(device);
                        if (deviceAdapter != null) deviceAdapter.notifyDataSetChanged();
                    }

                    // 回调给 Activity（如果需要自动处理特定设备）
                    if (listener != null) listener.onDeviceFound(device);
                }
            } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
                if (listener != null)
                    listener.onDisconnected();
            }
        }
    };

    // ==========================================
    // 自定义 Adapter (美化列表项)
    // ==========================================
    private static class DeviceListAdapter extends BaseAdapter {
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
            holder.name.setText(device.getName());
            holder.address.setText(device.getAddress());
            return convertView;
        }

        static class ViewHolder {
            TextView name, address;
        }
    }
}
